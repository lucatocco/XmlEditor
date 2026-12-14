package it.touchinformatica.xmleditor.service;

import it.touchinformatica.xmleditor.util.SecureXmlParsing;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import javax.xml.transform.*;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import javax.xml.transform.stream.StreamSource;
import javax.xml.validation.Schema;
import javax.xml.validation.SchemaFactory;
import javax.xml.validation.Validator;
import java.io.*;
import java.net.URI;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Servizio per operazioni XML: pretty print e validazione XSD.
 * Usa solo librerie JDK standard — nessuna dipendenza esterna.
 *
 * <p><b>Nota sull'encoding</b>: tutti i parser leggono il testo da un
 * {@link StringReader}, mai da byte. In questo modo la dichiarazione
 * {@code <?xml encoding="…"?>} viene ignorata e i caratteri accentati di un
 * documento non-UTF-8 (es. ISO-8859-1) non vengono re-interpretati male.</p>
 */
public class XmlService {

    // ──────────────────────────────────────────────
    // PRETTY PRINT
    // ──────────────────────────────────────────────

    /**
     * Formatta il testo XML con indentazione a 4 spazi, dichiarando UTF-8.
     *
     * @param xmlText testo XML grezzo
     * @return testo formattato
     * @throws Exception in caso di XML malformato
     */
    public String prettyPrint(String xmlText) throws Exception {
        return prettyPrint(xmlText, StandardCharsets.UTF_8);
    }

    /**
     * Formatta il testo XML con indentazione a 4 spazi.
     *
     * @param xmlText testo XML grezzo
     * @param charset encoding con cui il file verrà salvato: viene dichiarato
     *                nel prologo, così la dichiarazione resta coerente col file
     * @return testo formattato
     * @throws Exception in caso di XML malformato
     */
    /** Oltre questa dimensione il pretty print è in streaming: niente DOM in memoria. */
    static final int STREAMING_PRETTY_THRESHOLD = 5_000_000;

    public String prettyPrint(String xmlText, Charset charset) throws Exception {
        if (xmlText.length() > STREAMING_PRETTY_THRESHOLD) {
            return prettyPrintStreaming(xmlText, charset);
        }

        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        // DOCTYPE interno ammesso, entità e DTD esterni bloccati (XXE)
        SecureXmlParsing.harden(factory);

        DocumentBuilder builder = factory.newDocumentBuilder();
        // Senza handler il parser stampa l'errore su stderr prima ancora che
        // il chiamante possa gestirlo: qui l'eccezione basta e avanza.
        builder.setErrorHandler(new org.xml.sax.ErrorHandler() {
            @Override public void warning(SAXParseException e) { }
            @Override public void error(SAXParseException e) throws SAXException { throw e; }
            @Override public void fatalError(SAXParseException e) throws SAXException { throw e; }
        });
        Document doc = builder.parse(new InputSource(new StringReader(xmlText)));
        doc.normalize();

        // L'indentazione la ricostruiamo noi nel DOM invece di lasciarla al
        // Transformer: quella del JDK si somma a quella già presente (righe vuote
        // che crescono a ogni pretty print) e spezza il contenuto misto.
        reindent(doc.getDocumentElement(), 0);

        TransformerFactory tf = TransformerFactory.newInstance();
        Transformer transformer = tf.newTransformer();
        transformer.setOutputProperty(OutputKeys.ENCODING, charset.name());
        transformer.setOutputProperty(OutputKeys.INDENT, "no");
        transformer.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes");

        StringWriter sw = new StringWriter();
        transformer.transform(new DOMSource(doc), new StreamResult(sw));

        // Dichiarazione scritta a mano: quella del Transformer riporterebbe
        // l'encoding dichiarato nel file di partenza, non quello di salvataggio.
        return xmlDeclaration(doc, charset) + "\n" + sw.toString().strip() + "\n";
    }

    private static final class StreamFrame {
        final String qname;
        final String startTag;      // "<nome attr=..." senza la '>' finale
        final int depth;
        final boolean preserve;     // xml:space="preserve" su questo elemento o un antenato
        boolean mixed;
        boolean hasLines;           // figli elemento/commento/PI già scritti su righe proprie
        boolean startWritten;

        StreamFrame(String qname, String startTag, int depth, boolean preserve) {
            this.qname = qname;
            this.startTag = startTag;
            this.depth = depth;
            this.preserve = preserve;
        }
    }

    /**
     * Pretty print in streaming per i documenti grandi: un solo passaggio
     * StAX, nessuna costruzione del DOM. Il tag di apertura viene tenuto
     * “in sospeso” finché l’evento successivo non dice se è vuoto
     * (auto-chiusura), se contiene solo figli elemento (indentazione) o
     * contenuto misto/CDATA/`xml:space` (testoverbatim, come nel DOM).
     *
     * @throws SAXParseException se il documento non è ben formato (stesso
     *         contratto di {@link #prettyPrint(String, Charset)}, così
     *         {@link #format} può ricadere sul formatter tollerante)
     */
    private String prettyPrintStreaming(String xmlText, Charset charset) throws Exception {
        XMLInputFactory factory = XMLInputFactory.newInstance();
        factory.setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, true);
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, true);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        factory.setProperty(XMLInputFactory.IS_REPLACING_ENTITY_REFERENCES, false);
        factory.setProperty(XMLInputFactory.IS_COALESCING, false);
        try {
            factory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        } catch (IllegalArgumentException ignored) {
            // Provider senza controllo accessi esterni: le entità restano comunque disattivate sopra.
        }

        int initialCapacity = (int) Math.min(Integer.MAX_VALUE - 8L,
            xmlText.length() + xmlText.length() / 8L + 4096);
        StringBuilder out = new StringBuilder(initialCapacity);
        String version = "1.0";
        boolean standalone = false;
        java.util.Deque<StreamFrame> stack = new java.util.ArrayDeque<>();

        XMLStreamReader reader = factory.createXMLStreamReader(new StringReader(xmlText));
        try {
            while (reader.hasNext()) {
                int event = reader.next();
                switch (event) {
                    case XMLStreamConstants.START_DOCUMENT -> {
                        version = reader.getVersion() != null ? reader.getVersion() : "1.0";
                        standalone = reader.isStandalone();
                    }
                    case XMLStreamConstants.START_ELEMENT -> {
                        StreamFrame parent = stack.peek();
                        if (parent != null && !parent.startWritten) {
                            writeStartTag(out, stack, parent, false);
                        }
                        boolean preserve = (parent != null && parent.preserve)
                            || "preserve".equals(reader.getAttributeValue("http://www.w3.org/XML/1998/namespace", "space"));
                        String qname = qName(reader);
                        StreamFrame frame = new StreamFrame(qname, startTagText(reader, qname),
                            stack.size(), preserve);
                        if (parent != null) parent.hasLines = true;
                        stack.push(frame);
                    }
                    case XMLStreamConstants.END_ELEMENT -> {
                        StreamFrame top = stack.peek();
                        if (top == null) break;
                        if (!top.startWritten) {
                            writeStartTag(out, stack, top, true);
                        } else if (!top.mixed && !top.preserve && top.hasLines) {
                            out.append('\n').append(INDENT_UNIT.repeat(top.depth));
                            out.append("</").append(top.qname).append('>');
                        } else {
                            out.append("</").append(top.qname).append('>');
                        }
                        stack.pop();
                    }
                    case XMLStreamConstants.CHARACTERS, XMLStreamConstants.SPACE -> {
                        String text = reader.getText();
                        StreamFrame top = stack.peek();
                        if (top == null) break;
                        boolean nonBlank = !text.isBlank();
                        if (!nonBlank && !top.mixed && !top.preserve) break;   // solo indentazione vecchia
                        if (!top.startWritten) writeStartTag(out, stack, top, false);
                        if (nonBlank) top.mixed = true;
                        out.append(escapeText(text));
                    }
                    case XMLStreamConstants.CDATA -> {
                        StreamFrame top = stack.peek();
                        if (top == null) break;
                        if (!top.startWritten) writeStartTag(out, stack, top, false);
                        top.mixed = true;
                        out.append("<![CDATA[").append(reader.getText()).append("]]>");
                    }
                    case XMLStreamConstants.ENTITY_REFERENCE -> {
                        StreamFrame top = stack.peek();
                        if (top == null) break;
                        if (!top.startWritten) writeStartTag(out, stack, top, false);
                        top.mixed = true;
                        out.append('&').append(reader.getLocalName()).append(';');
                    }
                    case XMLStreamConstants.COMMENT -> {
                        String markup = "<!--" + reader.getText() + "-->";
                        writeMarkupChild(out, stack, markup);
                    }
                    case XMLStreamConstants.PROCESSING_INSTRUCTION -> {
                        String data = reader.getText();
                        String markup = "<?" + reader.getPITarget()
                            + (data == null || data.isBlank() ? "" : " " + data) + "?>";
                        writeMarkupChild(out, stack, markup);
                    }
                    case XMLStreamConstants.DTD -> {
                        String doctype = reader.getText();
                        if (doctype != null && !doctype.isBlank()) {
                            // Fuori dalla radice: prima del documento, su una riga propria.
                            if (!out.isEmpty()) out.append('\n');
                            out.append("<!DOCTYPE ").append(doctype.strip()).append('>');
                        }
                    }
                    default -> { }
                }
            }
        } catch (XMLStreamException e) {
            var location = e.getLocation();
            int line = location != null ? location.getLineNumber() : 0;
            int col = location != null ? location.getColumnNumber() : 0;
            throw new SAXParseException(String.valueOf(e.getMessage()), null, null,
                Math.max(0, line), Math.max(0, col), e);
        } finally {
            try { reader.close(); } catch (XMLStreamException ignored) { }
        }

        String declaration = "<?xml version=\"" + version + "\" encoding=\"" + charset.name() + "\""
            + (standalone ? " standalone=\"yes\"" : "") + "?>";
        return declaration + "\n" + out.toString().strip() + "\n";
    }

    private void writeStartTag(StringBuilder out, java.util.Deque<StreamFrame> stack,
                               StreamFrame frame, boolean selfClosing) {
        // Il separatore si decide dal genitore (secondo in cima allo stack),
        // il cui stato misto/preserve è noto a questo punto.
        StreamFrame parent = parentOf(stack, frame);
        if (parent != null) {
            if (!parent.startWritten) writeStartTag(out, stack, parent, false);
            if (!parent.mixed && !parent.preserve) {
                out.append('\n').append(INDENT_UNIT.repeat(frame.depth));
            }
            parent.hasLines = true;
        }
        out.append(frame.startTag).append(selfClosing ? "/>" : ">");
        frame.startWritten = true;
    }

    private static StreamFrame parentOf(java.util.Deque<StreamFrame> stack, StreamFrame frame) {
        var it = stack.iterator();
        while (it.hasNext()) {
            StreamFrame current = it.next();
            if (current == frame) return it.hasNext() ? it.next() : null;
        }
        return null;
    }

    private void writeMarkupChild(StringBuilder out, java.util.Deque<StreamFrame> stack, String markup) {
        StreamFrame top = stack.peek();
        if (top == null) {
            if (!out.isEmpty()) out.append('\n');
            out.append(markup);
            return;
        }
        if (!top.startWritten) writeStartTag(out, stack, top, false);
        if (!top.mixed && !top.preserve) {
            out.append('\n').append(INDENT_UNIT.repeat(top.depth + 1));
            top.hasLines = true;
        }
        out.append(markup);
    }

    private static String qName(XMLStreamReader reader) {
        String prefix = reader.getPrefix();
        String local = reader.getLocalName();
        return prefix == null || prefix.isEmpty() ? local : prefix + ":" + local;
    }

    private static String startTagText(XMLStreamReader reader, String qname) {
        StringBuilder sb = new StringBuilder("<").append(qname);
        for (int i = 0; i < reader.getNamespaceCount(); i++) {
            String prefix = reader.getNamespacePrefix(i);
            String uri = reader.getNamespaceURI(i);
            sb.append(' ');
            if (prefix == null || prefix.isEmpty()) sb.append("xmlns");
            else sb.append("xmlns:").append(prefix);
            sb.append("=\"").append(escapeAttribute(uri)).append('"');
        }
        for (int i = 0; i < reader.getAttributeCount(); i++) {
            String prefix = reader.getAttributePrefix(i);
            String local = reader.getAttributeLocalName(i);
            String name = prefix == null || prefix.isEmpty() ? local : prefix + ":" + local;
            sb.append(' ').append(name).append("=\"")
                .append(escapeAttribute(reader.getAttributeValue(i))).append('"');
        }
        return sb.toString();
    }

    private static String escapeText(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String escapeAttribute(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '"' -> sb.append("&quot;");
                case '\n' -> sb.append("&#10;");
                case '\r' -> sb.append("&#13;");
                case '\t' -> sb.append("&#9;");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }

    /**
     * Esito di {@link #format}: il testo formattato e, se il documento non è ben
     * formato, il primo errore, con riga e colonna riferite al testo formattato.
     */
    public record FormatResult(String text, SAXParseException error) {
        public boolean wellFormed() {
            return error == null;
        }
    }

    /**
     * Formatta il documento anche quando non è ben formato.
     *
     * <p>Se il parser lo accetta il risultato è quello di {@link #prettyPrint(String, Charset)}.
     * Altrimenti lo formatta {@link LenientXmlFormatter}, cambiando solo gli spazi
     * tra i tag, e il risultato riporta l'errore: chi deve correggerlo lo trova più
     * facilmente in un documento indentato che in una riga sola.</p>
     *
     * @param xmlText testo XML grezzo
     * @param charset encoding con cui il file verrà salvato
     * @throws Exception per problemi che non dipendono dal documento
     */
    public FormatResult format(String xmlText, Charset charset) throws Exception {
        try {
            return new FormatResult(prettyPrint(xmlText, charset), null);
        } catch (SAXParseException malformed) {
            String text = LenientXmlFormatter.format(xmlText);
            try {
                // A volte bastava sistemare gli spazi: righe vuote prima della
                // dichiarazione XML, per esempio
                return new FormatResult(prettyPrint(text, charset), null);
            } catch (SAXParseException stillMalformed) {
                // Questo errore, a differenza del primo, ha la posizione nel testo nuovo
                return new FormatResult(text, stillMalformed);
            }
        }
    }

    /**
     * Comprime il documento su una riga rimuovendo i nodi di solo spazio tra
     * gli elementi, senza toccare contenuto misto, CDATA e `xml:space="preserve"`.
     */
    public String minify(String xmlText, Charset charset) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        SecureXmlParsing.harden(factory);

        DocumentBuilder builder = factory.newDocumentBuilder();
        builder.setErrorHandler(new org.xml.sax.ErrorHandler() {
            @Override public void warning(SAXParseException e) { }
            @Override public void error(SAXParseException e) throws SAXException { throw e; }
            @Override public void fatalError(SAXParseException e) throws SAXException { throw e; }
        });
        Document doc = builder.parse(new InputSource(new StringReader(xmlText)));
        doc.normalize();
        removeBlankText(doc.getDocumentElement());

        TransformerFactory tf = TransformerFactory.newInstance();
        Transformer transformer = tf.newTransformer();
        transformer.setOutputProperty(OutputKeys.ENCODING, charset.name());
        transformer.setOutputProperty(OutputKeys.INDENT, "no");
        transformer.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes");

        StringWriter sw = new StringWriter();
        transformer.transform(new DOMSource(doc), new StreamResult(sw));
        return xmlDeclaration(doc, charset) + sw.toString().strip();
    }

    private static void removeBlankText(Node element) {
        if (element == null || element.getNodeType() != Node.ELEMENT_NODE) return;
        if ("preserve".equals(((Element) element).getAttribute("xml:space"))) return;

        List<Node> children = new ArrayList<>();
        NodeList nodeList = element.getChildNodes();
        for (int i = 0; i < nodeList.getLength(); i++) children.add(nodeList.item(i));
        for (Node child : children) {
            if (child.getNodeType() == Node.TEXT_NODE && !child.getTextContent().isBlank()) {
                return;   // contenuto misto: intatto
            }
        }
        for (Node child : children) {
            if (child.getNodeType() == Node.TEXT_NODE && child.getTextContent().isBlank()) {
                element.removeChild(child);
            } else if (child.getNodeType() == Node.ELEMENT_NODE) {
                removeBlankText(child);
            }
        }
    }

    /** Prologo coerente con l'encoding con cui il file verrà effettivamente scritto. */
    private static String xmlDeclaration(Document doc, Charset charset) {
        String version = doc.getXmlVersion() != null ? doc.getXmlVersion() : "1.0";
        return "<?xml version=\"" + version + "\" encoding=\"" + charset.name() + "\""
             + (doc.getXmlStandalone() ? " standalone=\"yes\"" : "")
             + "?>";
    }

    static final String INDENT_UNIT = "    ";

    /**
     * Riscrive l'indentazione del sottoalbero: elimina i nodi di testo di soli
     * spazi (l'indentazione vecchia) e ne inserisce di nuovi, uno per livello.
     *
     * <p>Restano intatti, perché lì ogni spazio è significativo:</p>
     * <ul>
     *   <li>gli elementi a contenuto misto (testo + tag, es. {@code <p>ciao <b>x</b></p>})</li>
     *   <li>i sottoalberi marcati {@code xml:space="preserve"}</li>
     *   <li>le sezioni CDATA, che non sono nodi TEXT_NODE</li>
     * </ul>
     *
     * @param element elemento da re-indentare
     * @param depth   profondità corrente, 0 per l'elemento radice
     */
    private static void reindent(Node element, int depth) {
        if (element == null || element.getNodeType() != Node.ELEMENT_NODE) return;
        if ("preserve".equals(((Element) element).getAttribute("xml:space"))) return;

        List<Node> children = new ArrayList<>();
        NodeList nodeList = element.getChildNodes();
        for (int i = 0; i < nodeList.getLength(); i++) children.add(nodeList.item(i));

        for (Node child : children) {
            if (child.getNodeType() == Node.TEXT_NODE && !child.getTextContent().isBlank()) {
                return;   // contenuto misto: lasciato esattamente com'è
            }
        }

        List<Node> kept = new ArrayList<>();
        for (Node child : children) {
            if (child.getNodeType() == Node.TEXT_NODE && child.getTextContent().isBlank()) {
                element.removeChild(child);
            } else {
                kept.add(child);
            }
        }
        if (kept.isEmpty()) return;

        Document doc = element.getOwnerDocument();
        String childIndent = "\n" + INDENT_UNIT.repeat(depth + 1);
        for (Node child : kept) {
            element.insertBefore(doc.createTextNode(childIndent), child);
            reindent(child, depth + 1);
        }
        element.appendChild(doc.createTextNode("\n" + INDENT_UNIT.repeat(depth)));
    }

    // ──────────────────────────────────────────────
    // VALIDAZIONE XSD
    // ──────────────────────────────────────────────

    /**
     * Risultato della validazione XSD.
     */
    public record ValidationResult(boolean valid, List<ValidationError> errors) {
        public static ValidationResult ok() {
            return new ValidationResult(true, List.of());
        }

        /**
         * Indica se a non funzionare è lo schema stesso: in quel caso il documento
         * non è stato validato e gli errori riguardano i file XSD, non il documento.
         */
        public boolean schemaBroken() {
            return errors.stream().anyMatch(ValidationError::inSchema);
        }
    }

    /** Gravità di un problema di validazione. */
    public enum Severity { WARNING, ERROR, FATAL }

    /**
     * Singolo problema di validazione con riga e colonna.
     *
     * @param line       riga, oppure 0 se non nota
     * @param column     colonna, oppure 0 se non nota
     * @param schemaFile nome del file XSD in cui si trova il problema (lo schema
     *                   scelto o uno da esso importato), oppure null se il problema
     *                   è nel documento: riga e colonna si riferiscono a quel file
     */
    public record ValidationError(int line, int column, String message,
                                  Severity severity, String schemaFile) {

        public boolean fatal() {
            return severity == Severity.FATAL;
        }

        public boolean inSchema() {
            return schemaFile != null;
        }
    }

    /**
     * Valida il testo XML contro lo schema XSD fornito.
     *
     * <p>Prima si compila lo schema raccogliendone tutti i problemi, compresi gli
     * avvisi: un {@code xs:import} di un file che non c'è è solo un avviso, ma è
     * la causa dei «tipo non risolto» che seguono e senza di esso quegli errori
     * sono incomprensibili. Se lo schema ha errori il documento non viene
     * validato: il risultato contro uno schema incompleto non avrebbe senso.</p>
     *
     * @param xmlText   testo XML da validare
     * @param xsdPath   path del file .xsd
     * @return ValidationResult con lista errori
     */
    public ValidationResult validate(String xmlText, Path xsdPath) {
        String xsdName = xsdPath.getFileName() != null
            ? xsdPath.getFileName().toString() : xsdPath.toString();

        // 1. Compilazione dello schema
        List<ValidationError> schemaProblems = new ArrayList<>();
        Schema schema;
        try {
            SchemaFactory schemaFactory = SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI);
            // Solo import locali: un documento o uno schema non devono poter
            // leggere file arbitrari (XXE) né scaricare schemi dalla rete.
            schemaFactory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            schemaFactory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            schemaFactory.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "file");
            try {
                schemaFactory.setProperty(SecureXmlParsing.JAXP_MAX_ELEMENT_DEPTH,
                    SecureXmlParsing.MAX_ELEMENT_DEPTH);
            } catch (SAXException ignored) {
                // Provider senza questa proprietà: resta il default JDK.
            }
            schemaFactory.setErrorHandler(new ErrorHandler() {
                @Override
                public void warning(SAXParseException e) {
                    schemaProblems.add(schemaProblem(e, Severity.WARNING, xsdName));
                }
                @Override
                public void error(SAXParseException e) {
                    // Per il documento ogni errore dello schema è bloccante
                    schemaProblems.add(schemaProblem(e, Severity.FATAL, xsdName));
                }
                @Override
                public void fatalError(SAXParseException e) throws SAXException {
                    schemaProblems.add(schemaProblem(e, Severity.FATAL, xsdName));
                    throw e;
                }
            });
            schema = schemaFactory.newSchema(xsdPath.toFile());
        } catch (SAXException e) {
            // Di norma è l'errore appena registrato dall'handler
            if (schemaProblems.stream().noneMatch(ValidationError::fatal)) {
                schemaProblems.add(new ValidationError(0, 0, e.getMessage(), Severity.FATAL, xsdName));
            }
            return new ValidationResult(false, schemaProblems);
        }
        if (schemaProblems.stream().anyMatch(ValidationError::fatal)) {
            return new ValidationResult(false, schemaProblems);
        }

        // 2. Validazione del documento: raccoglie tutti gli errori senza fermarsi al primo
        List<ValidationError> errors = new ArrayList<>();
        try {
            Validator validator = schema.newValidator();
            // Stessa restrizione per il documento: niente DTD esterni, import
            // solo da file locali (eventuali schemi associati dal documento).
            validator.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            validator.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "file");
            try {
                validator.setProperty(SecureXmlParsing.JAXP_MAX_ELEMENT_DEPTH,
                    SecureXmlParsing.MAX_ELEMENT_DEPTH);
            } catch (SAXException ignored) {
                // Provider senza questa proprietà: resta il default JDK.
            }
            validator.setErrorHandler(new ErrorHandler() {
                @Override
                public void warning(SAXParseException e) {
                    errors.add(documentProblem(e, Severity.WARNING));
                }
                @Override
                public void error(SAXParseException e) {
                    errors.add(documentProblem(e, Severity.ERROR));
                }
                @Override
                public void fatalError(SAXParseException e) {
                    errors.add(documentProblem(e, Severity.FATAL));
                }
            });

            validator.validate(new StreamSource(new StringReader(xmlText)));

        } catch (SAXException | IOException e) {
            // Un errore fatale (documento non ben formato) è già stato registrato
            // dall'handler: il parser poi si interrompe comunque con un'eccezione
            if (errors.stream().noneMatch(ValidationError::fatal)) {
                errors.add(new ValidationError(0, 0, e.getMessage(), Severity.FATAL, null));
            }
        }

        // I soli avvisi non rendono il documento non valido: restano nel
        // risultato perché il chiamante possa mostrarli.
        boolean invalid = errors.stream().anyMatch(e -> e.severity() != Severity.WARNING);
        return invalid
            ? new ValidationResult(false, errors)
            : new ValidationResult(true, errors);
    }

    private static ValidationError documentProblem(SAXParseException e, Severity severity) {
        return new ValidationError(Math.max(0, e.getLineNumber()), Math.max(0, e.getColumnNumber()),
            e.getMessage(), severity, null);
    }

    private static ValidationError schemaProblem(SAXParseException e, Severity severity, String mainSchema) {
        return new ValidationError(Math.max(0, e.getLineNumber()), Math.max(0, e.getColumnNumber()),
            e.getMessage(), severity, schemaFileName(e.getSystemId(), mainSchema));
    }

    /**
     * Nome del file XSD a cui si riferisce un problema: può essere lo schema
     * scelto o uno importato, e conta saperlo per andare a correggerlo.
     */
    private static String schemaFileName(String systemId, String fallback) {
        if (systemId == null || systemId.isBlank()) return fallback;
        try {
            String path = URI.create(systemId).getPath();   // decodifica %20 & co.
            if (path != null) {
                String name = path.substring(path.lastIndexOf('/') + 1);
                if (!name.isEmpty()) return name;
            }
        } catch (IllegalArgumentException e) {
            // systemId non è un URI valido: si mostra così com'è
        }
        return systemId;
    }
}
