package it.touchinformatica.xmleditor.service;

import it.touchinformatica.xmleditor.util.SecureXmlParsing;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.w3c.dom.ls.LSInput;
import org.w3c.dom.ls.LSResourceResolver;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.XMLReader;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.SAXParserFactory;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.regex.Matcher;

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
    /** Oltre questa dimensione i servizi basati su DOM rifiutano il documento. */
    public static final int MAX_DOM_CHARS = 5_000_000;

    /** Oltre questa dimensione il pretty print è in streaming: niente DOM in memoria. */
    static final int STREAMING_PRETTY_THRESHOLD = MAX_DOM_CHARS;

    public String prettyPrint(String xmlText, Charset charset) throws Exception {
        return prettyPrint(xmlText, charset, () -> false);
    }

    public String prettyPrint(String xmlText, Charset charset, BooleanSupplier cancelled)
            throws Exception {
        if (cancelled != null && cancelled.getAsBoolean()) {
            throw new OperationCancelledException();
        }
        if (xmlText.length() > STREAMING_PRETTY_THRESHOLD) {
            return prettyPrintStreaming(xmlText, charset, cancelled);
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
    /** Sink di testo per lo streaming: memoria (String) oppure file, senza altro. */
    private static final class TextOut {
        private final Appendable target;
        private boolean empty = true;
        private char lastChar;

        private TextOut(Appendable target) {
            this.target = target;
        }

        static TextOut memory(int capacity) {
            return new TextOut(new StringBuilder(capacity));
        }

        static TextOut writer(BufferedWriter writer) {
            return new TextOut(writer);
        }

        TextOut append(String s) {
            try {
                target.append(s);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            if (!s.isEmpty()) {
                empty = false;
                lastChar = s.charAt(s.length() - 1);
            }
            return this;
        }

        TextOut append(char c) {
            return append(String.valueOf(c));
        }

        TextOut append(CharSequence csq) {
            return append(csq.toString());
        }

        boolean isEmpty() {
            return empty;
        }

        boolean endsWithNewline() {
            return lastChar == '\n';
        }

        @Override public String toString() {
            return target.toString();
        }
    }

    private static XMLInputFactory newStreamingFactory() throws XMLStreamException {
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
        return factory;
    }

    private String prettyPrintStreaming(String xmlText, Charset charset) throws Exception {
        return prettyPrintStreaming(xmlText, charset, () -> false);
    }

    private String prettyPrintStreaming(String xmlText, Charset charset, BooleanSupplier cancelled)
            throws Exception {
        int initialCapacity = (int) Math.min(Integer.MAX_VALUE - 8L,
            xmlText.length() + xmlText.length() / 8L + 4096);
        TextOut out = TextOut.memory(initialCapacity);
        XMLStreamReader reader = newStreamingFactory().createXMLStreamReader(new StringReader(xmlText));
        try {
            streamPrettyPrint(reader, out, charset, cancelled);
        } finally {
            try { reader.close(); } catch (XMLStreamException ignored) { }
        }
        return out.toString();
    }

    /**
     * Pretty print da file a file in streaming: input e output restano su
     * disco, in memoria c’è solo lo stack degli elementi aperti. In caso di
     * errore o annullamento il file di output parziale viene rimosso.
     */
    public void prettyPrint(Path input, Charset inputCharset, Path output, Charset outputCharset,
                            BooleanSupplier cancelled) throws Exception {
        Objects.requireNonNull(input, "input");
        Objects.requireNonNull(output, "output");
        Path inAbs = input.toAbsolutePath().normalize();
        Path outAbs = output.toAbsolutePath().normalize();
        if (inAbs.equals(outAbs)) {
            throw new IllegalArgumentException("Input and output must be different files");
        }
        if (outAbs.getParent() != null) Files.createDirectories(outAbs.getParent());

        XMLStreamReader reader = null;
        BufferedWriter writer = null;
        boolean completed = false;
        try {
            try {
                reader = newStreamingFactory().createXMLStreamReader(
                    Files.newBufferedReader(input, inputCharset));
                writer = Files.newBufferedWriter(output, outputCharset);
                streamPrettyPrint(reader, TextOut.writer(writer), outputCharset, cancelled);
                writer.flush();
                completed = true;
            } finally {
                if (reader != null) {
                    try { reader.close(); } catch (XMLStreamException ignored) { }
                }
                if (writer != null) {
                    try { writer.close(); } catch (IOException ignored) { }
                }
            }
        } catch (Exception e) {
            if (!completed) {
                try { Files.deleteIfExists(output); } catch (IOException ignored) { }
            }
            throw e;
        }
    }

    private void streamPrettyPrint(XMLStreamReader reader, TextOut out, Charset charset,
                                   BooleanSupplier cancelled) throws Exception {
        BooleanSupplier isCancelled = cancelled != null ? cancelled : () -> false;
        if (isCancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) {
            throw new OperationCancelledException();
        }
        java.util.Deque<StreamFrame> stack = new java.util.ArrayDeque<>();
        long eventCount = 0;

        // Lo stato iniziale del reader è START_DOCUMENT: il primo next() lo salterebbe.
        if (reader.getEventType() == XMLStreamConstants.START_DOCUMENT) {
            String version = reader.getVersion() != null ? reader.getVersion() : "1.0";
            boolean standalone = reader.isStandalone();
            out.append("<?xml version=\"").append(version)
                .append("\" encoding=\"").append(charset.name()).append('"')
                .append(standalone ? " standalone=\"yes\"" : "")
                .append("?>");
        }

        try {
            while (reader.hasNext()) {
                if ((++eventCount & 0x3FF) == 0
                        && (isCancelled.getAsBoolean() || Thread.currentThread().isInterrupted())) {
                    throw new OperationCancelledException();
                }
                int event = reader.next();
                switch (event) {
                    case XMLStreamConstants.START_DOCUMENT -> {
                        // Già gestito dallo stato iniziale qui sopra.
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
        }
        if (isCancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) {
            throw new OperationCancelledException();
        }
        out.append('\n');
    }

    private void writeStartTag(TextOut out, java.util.Deque<StreamFrame> stack,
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
        } else if (!out.isEmpty() && !out.endsWithNewline()) {
            out.append('\n');   // radice subito dopo dichiarazione/DOCTYPE/commenti prologo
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

    private void writeMarkupChild(TextOut out, java.util.Deque<StreamFrame> stack, String markup) {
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
        return format(xmlText, charset, () -> false);
    }

    public FormatResult format(String xmlText, Charset charset, BooleanSupplier cancelled)
            throws Exception {
        try {
            return new FormatResult(prettyPrint(xmlText, charset, cancelled), null);
        } catch (SAXParseException malformed) {
            String text = LenientXmlFormatter.format(xmlText);
            try {
                // A volte bastava sistemare gli spazi: righe vuote prima della
                // dichiarazione XML, per esempio
                return new FormatResult(prettyPrint(text, charset, cancelled), null);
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

    /**
     * Riordina gli attributi di ogni elemento per nome, senza toccare il resto
     * del documento (testo, indentazione, commenti). Passaggio StAX: niente DOM.
     */
    public String sortAttributes(String xmlText, Charset charset) throws Exception {
        return sortAttributes(xmlText, charset, () -> false);
    }

    public String sortAttributes(String xmlText, Charset charset, BooleanSupplier cancelled)
            throws Exception {
        BooleanSupplier isCancelled = cancelled != null ? cancelled : () -> false;
        if (isCancelled.getAsBoolean()) throw new OperationCancelledException();

        int initialCapacity = (int) Math.min(Integer.MAX_VALUE - 8L,
            xmlText.length() + xmlText.length() / 8L + 4096);
        TextOut out = TextOut.memory(initialCapacity);
        XMLStreamReader reader = newStreamingFactory().createXMLStreamReader(new StringReader(xmlText));
        String pendingTag = null;
        long eventCount = 0;
        try {
            while (reader.hasNext()) {
                if ((++eventCount & 0x3FF) == 0 && isCancelled.getAsBoolean()) {
                    throw new OperationCancelledException();
                }
                int event = reader.next();
                switch (event) {
                    case XMLStreamConstants.START_DOCUMENT -> {
                        String version = reader.getVersion() != null ? reader.getVersion() : "1.0";
                        out.append("<?xml version=\"").append(version)
                            .append("\" encoding=\"").append(charset.name()).append('"')
                            .append(reader.isStandalone() ? " standalone=\"yes\"" : "")
                            .append("?>");
                    }
                    case XMLStreamConstants.START_ELEMENT -> {
                        if (pendingTag != null) {
                            out.append(pendingTag).append('>');
                            pendingTag = null;
                        }
                        pendingTag = startTagTextSorted(reader, qName(reader));
                    }
                    case XMLStreamConstants.END_ELEMENT -> {
                        if (pendingTag != null) {
                            out.append(pendingTag).append("/>");
                            pendingTag = null;
                        } else {
                            out.append("</").append(qName(reader)).append('>');
                        }
                    }
                    case XMLStreamConstants.CHARACTERS, XMLStreamConstants.SPACE -> {
                        if (pendingTag != null) {
                            out.append(pendingTag).append('>');
                            pendingTag = null;
                        }
                        out.append(escapeText(reader.getText()));
                    }
                    case XMLStreamConstants.CDATA -> {
                        if (pendingTag != null) {
                            out.append(pendingTag).append('>');
                            pendingTag = null;
                        }
                        out.append("<![CDATA[").append(reader.getText()).append("]]>");
                    }
                    case XMLStreamConstants.ENTITY_REFERENCE -> {
                        if (pendingTag != null) {
                            out.append(pendingTag).append('>');
                            pendingTag = null;
                        }
                        out.append('&').append(reader.getLocalName()).append(';');
                    }
                    case XMLStreamConstants.COMMENT -> {
                        if (pendingTag != null) {
                            out.append(pendingTag).append('>');
                            pendingTag = null;
                        }
                        out.append("<!--").append(reader.getText()).append("-->");
                    }
                    case XMLStreamConstants.PROCESSING_INSTRUCTION -> {
                        if (pendingTag != null) {
                            out.append(pendingTag).append('>');
                            pendingTag = null;
                        }
                        String data = reader.getText();
                        out.append("<?").append(reader.getPITarget())
                            .append(data == null || data.isBlank() ? "" : " " + data).append("?>");
                    }
                    case XMLStreamConstants.DTD -> {
                        String doctype = reader.getText();
                        if (doctype != null && !doctype.isBlank()) {
                            if (!out.isEmpty() && !out.endsWithNewline()) out.append('\n');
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
        if (isCancelled.getAsBoolean()) throw new OperationCancelledException();
        if (!out.endsWithNewline()) out.append('\n');
        return out.toString();
    }

    private static String startTagTextSorted(XMLStreamReader reader, String qname) {
        StringBuilder sb = new StringBuilder("<").append(qname);
        for (int i = 0; i < reader.getNamespaceCount(); i++) {
            String prefix = reader.getNamespacePrefix(i);
            String uri = reader.getNamespaceURI(i);
            sb.append(' ');
            if (prefix == null || prefix.isEmpty()) sb.append("xmlns");
            else sb.append("xmlns:").append(prefix);
            sb.append("=\"").append(escapeAttribute(uri)).append('"');
        }
        record Attr(String name, String value) { }
        List<Attr> attrs = new ArrayList<>();
        for (int i = 0; i < reader.getAttributeCount(); i++) {
            String prefix = reader.getAttributePrefix(i);
            String local = reader.getAttributeLocalName(i);
            String name = prefix == null || prefix.isEmpty() ? local : prefix + ":" + local;
            attrs.add(new Attr(name, reader.getAttributeValue(i)));
        }
        attrs.sort(java.util.Comparator.comparing(Attr::name));
        for (Attr attr : attrs) {
            sb.append(' ').append(attr.name()).append("=\"")
                .append(escapeAttribute(attr.value())).append('"');
        }
        return sb.toString();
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

    public static final String INDENT_UNIT = "    ";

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

    // ── Cache degli schemi compilati ───────────────────

    private record CachedSchema(Schema schema, List<ValidationError> warnings,
                                Map<Path, String> stamps) {}

    private record CompiledSchema(Schema schema, List<ValidationError> problems,
                                  Map<Path, String> stamps) {}

    private static final Map<Path, CachedSchema> SCHEMA_CACHE = new ConcurrentHashMap<>();

    /** Svuota la cache degli schemi compilati (usato anche dai test). */
    public static void clearSchemaCache() {
        SCHEMA_CACHE.clear();
    }

    private static String fileStamp(Path path) {
        try {
            BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class);
            return attrs.size() + ":" + attrs.lastModifiedTime().toMillis();
        } catch (IOException e) {
            return "missing";
        }
    }

    private static boolean stampsCurrent(Map<Path, String> stamps) {
        for (Map.Entry<Path, String> e : stamps.entrySet()) {
            if (!fileStamp(e.getKey()).equals(e.getValue())) return false;
        }
        return true;
    }

    private static Path resolveDependency(String systemId, String baseURI) {
        if (systemId == null || systemId.isBlank()) return null;
        try {
            URI sys = URI.create(systemId);
            if (!sys.isAbsolute() && baseURI != null && !baseURI.isBlank()) {
                try {
                    sys = URI.create(baseURI).resolve(sys);
                } catch (IllegalArgumentException ignored) { }
            }
            String scheme = sys.getScheme();
            if (scheme == null || "file".equalsIgnoreCase(scheme)) {
                return Path.of(sys).toAbsolutePath().normalize();
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Registra ogni import/include risolto durante la compilazione, per invalidare la cache. */
    private static final class RecordingResolver implements LSResourceResolver {
        private final Map<Path, String> stamps;

        RecordingResolver(Map<Path, String> stamps) {
            this.stamps = stamps;
        }

        @Override
        public LSInput resolveResource(String type, String namespaceURI, String publicId,
                                       String systemId, String baseURI) {
            Path resolved = resolveDependency(systemId, baseURI);
            if (resolved != null) stamps.putIfAbsent(resolved, fileStamp(resolved));
            return null;   // lascia risolvere il provider (file locali, come prima)
        }
    }

    private CompiledSchema compileSchemaCached(Path xsdPath, String xsdName) {
        Path key = xsdPath.toAbsolutePath().normalize();
        CachedSchema cached = SCHEMA_CACHE.get(key);
        if (cached != null && stampsCurrent(cached.stamps())) {
            return new CompiledSchema(cached.schema(), cached.warnings(), cached.stamps());
        }
        CompiledSchema compiled = compileSchema(xsdPath, xsdName);
        if (compiled.schema() != null) {
            SCHEMA_CACHE.put(key, new CachedSchema(compiled.schema(),
                List.copyOf(compiled.problems()), Map.copyOf(compiled.stamps())));
        }
        return compiled;
    }

    private CompiledSchema compileSchema(Path xsdPath, String xsdName) {
        Path main = xsdPath.toAbsolutePath().normalize();
        Map<Path, String> stamps = new LinkedHashMap<>();
        stamps.put(main, fileStamp(main));

        List<ValidationError> schemaProblems = new ArrayList<>();
        Schema schema;
        try {
            SchemaFactory schemaFactory = SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI);
            // Solo import locali: un documento o uno schema non devono poter
            // leggere file arbitrari (XXE) né scaricare schemi dalla rete.
            schemaFactory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            schemaFactory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            schemaFactory.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "file");
            schemaFactory.setResourceResolver(new RecordingResolver(stamps));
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
            return new CompiledSchema(null, List.copyOf(schemaProblems), Map.copyOf(stamps));
        }
        if (schemaProblems.stream().anyMatch(ValidationError::fatal)) {
            return new CompiledSchema(null, List.copyOf(schemaProblems), Map.copyOf(stamps));
        }
        return new CompiledSchema(schema, List.copyOf(schemaProblems), Map.copyOf(stamps));
    }

    private static String xsdNameOf(Path xsdPath) {
        return xsdPath.getFileName() != null
            ? xsdPath.getFileName().toString() : xsdPath.toString();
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
    public ValidationResult validate(String xmlText, Path grammarPath) {
        return switch (grammarExtension(grammarPath)) {
            case "dtd" -> validateDtd(() -> xmlText, grammarPath);
            case "rng" -> validateRelaxNg(() -> new InputSource(new StringReader(xmlText)), grammarPath, false);
            case "rnc" -> validateRelaxNg(() -> new InputSource(new StringReader(xmlText)), grammarPath, true);
            case "sch" -> schematronUnsupported(grammarPath);
            default -> {
                CompiledSchema compiled = compileSchemaCached(grammarPath, xsdNameOf(grammarPath));
                if (compiled.schema() == null) {
                    yield new ValidationResult(false, compiled.problems());
                }
                yield validateDocument(compiled, new StreamSource(new StringReader(xmlText)));
            }
        };
    }

    /**
     * Valida un file XML letto in streaming (niente stringa completa in
     * memoria): utile per batch e documenti grandi. L’encoding è quello
     * dichiarato dal documento/BOM, letto dal parser. La grammatica può
     * essere XSD (`.xsd`), DTD (`.dtd`) o RELAX NG (`.rng`/`.rnc`).
     */
    public ValidationResult validate(Path xmlPath, Path grammarPath) {
        return switch (grammarExtension(grammarPath)) {
            case "dtd" -> validateDtd(() -> {
                try {
                    return readTextForDtd(xmlPath);
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }, grammarPath);
            case "rng", "rnc" -> validateRelaxNg(() -> {
                try {
                    InputSource source = new InputSource(Files.newInputStream(xmlPath));
                    source.setSystemId(xmlPath.toUri().toString());
                    return source;
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }, grammarPath, grammarExtension(grammarPath).equals("rnc"));
            case "sch" -> schematronUnsupported(grammarPath);
            default -> validateXsdFromPath(xmlPath, grammarPath);
        };
    }

    /** Valida contro uno schema remoto: lo scarica (con gli import) nella cache locale e poi delega. */
    public ValidationResult validate(String xmlText, URI schemaUri)
            throws OperationCancelledException {
        return validate(xmlText, schemaUri, RemoteSchemaService.defaultCacheDir());
    }

    public ValidationResult validate(String xmlText, URI schemaUri, Path cacheDir)
            throws OperationCancelledException {
        try {
            Path local = new RemoteSchemaService().resolve(schemaUri, cacheDir).mainFile();
            return validate(xmlText, local);
        } catch (OperationCancelledException e) {
            throw e;
        } catch (Exception e) {
            return remoteSchemaFailure(schemaUri, e);
        }
    }

    /** Come sopra, ma leggendo il documento XML da file in streaming. */
    public ValidationResult validate(Path xmlPath, URI schemaUri)
            throws OperationCancelledException {
        return validate(xmlPath, schemaUri, RemoteSchemaService.defaultCacheDir());
    }

    public ValidationResult validate(Path xmlPath, URI schemaUri, Path cacheDir)
            throws OperationCancelledException {
        try {
            Path local = new RemoteSchemaService().resolve(schemaUri, cacheDir).mainFile();
            return validate(xmlPath, local);
        } catch (OperationCancelledException e) {
            throw e;
        } catch (Exception e) {
            return remoteSchemaFailure(schemaUri, e);
        }
    }

    private static ValidationResult remoteSchemaFailure(URI schemaUri, Exception e) {
        String where = schemaUri.getHost() != null
            ? schemaUri.getHost() + (schemaUri.getPath() == null ? "" : schemaUri.getPath())
            : schemaUri.toString();
        return new ValidationResult(false, List.of(new ValidationError(0, 0,
            "Remote schema download failed: " + e.getMessage(), Severity.FATAL, where)));
    }

    private ValidationResult validateXsdFromPath(Path xmlPath, Path xsdPath) {
        CompiledSchema compiled = compileSchemaCached(xsdPath, xsdNameOf(xsdPath));
        if (compiled.schema() == null) {
            return new ValidationResult(false, compiled.problems());
        }
        try (InputStream in = InvoiceService.openXml(xmlPath)) {
            StreamSource source = new StreamSource(in);
            source.setSystemId(xmlPath.toUri().toString());
            return validateDocument(compiled, source);
        } catch (IOException e) {
            List<ValidationError> errors = new ArrayList<>(compiled.problems());
            errors.add(new ValidationError(0, 0, e.getMessage(), Severity.FATAL, null));
            return new ValidationResult(false, errors);
        }
    }

    private static String grammarExtension(Path grammarPath) {
        if (grammarPath == null || grammarPath.getFileName() == null) return "";
        String name = grammarPath.getFileName().toString().toLowerCase(Locale.ROOT);
        int dot = name.lastIndexOf('.');
        return dot >= 0 && dot + 1 < name.length() ? name.substring(dot + 1) : "";
    }

    private ValidationResult schematronUnsupported(Path grammarPath) {
        // Jing/Schematron richiederebbe Saxon: non lo includiamo per non
        // sostituire il TransformerFactory JDK usato dalle trasformazioni XSLT.
        return new ValidationResult(false, List.of(new ValidationError(0, 0,
            "Schematron (.sch) validation is not supported by this build",
            Severity.FATAL, xsdNameOf(grammarPath))));
    }

    /**
     * Validazione DTD con parser SAX validante. Il documento viene validato
     * contro la grammatica scelta iniettando/sostituendo la dichiarazione
     * DOCTYPE con un riferimento al solo file DTD scelto (o a include locali
     * suoi nella stessa cartella): niente DTD remoti arbitrari.
     */
    private ValidationResult validateDtd(Supplier<String> textSupplier, Path dtdPath) {
        String dtdName = xsdNameOf(dtdPath);
        Path dtdAbs = dtdPath.toAbsolutePath().normalize();
        String dtdUri = dtdAbs.toUri().toString();
        Path dtdDir = dtdAbs.getParent();
        List<ValidationError> errors = new ArrayList<>();

        ErrorHandler handler = new ErrorHandler() {
            @Override public void warning(SAXParseException e) {
                errors.add(toError(e, Severity.WARNING, dtdUri, dtdName));
            }
            @Override public void error(SAXParseException e) {
                errors.add(toError(e, Severity.ERROR, dtdUri, dtdName));
            }
            @Override public void fatalError(SAXParseException e) throws SAXException {
                errors.add(toError(e, Severity.FATAL, dtdUri, dtdName));
                throw e;
            }
        };

        try {
            SAXParserFactory factory = SAXParserFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setValidating(true);
            factory.setXIncludeAware(false);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            // Niente load-external-dtd=false: qui il subset esterno va letto (lo confina il resolver).

            XMLReader reader = factory.newSAXParser().getXMLReader();
            try {
                reader.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "file");
            } catch (SAXException ignored) { }
            reader.setContentHandler(new org.xml.sax.helpers.DefaultHandler());
            reader.setErrorHandler(handler);
            reader.setEntityResolver((publicId, systemId) -> {
                Path resolved = resolveLocalDependency(dtdDir, systemId);
                // Il systemId dichiarato viene risolto contro la base del documento
                // (spesso assente): il nome file della grammatica scelta è il match.
                boolean isChosen = resolved != null && dtdAbs.getFileName() != null
                    && (resolved.equals(dtdAbs)
                        || resolved.getFileName().toString().equals(dtdAbs.getFileName().toString()));
                if (resolved != null && dtdDir != null
                        && (isChosen
                            || (resolved.startsWith(dtdDir) && Files.isRegularFile(resolved)))) {
                    Path toOpen = isChosen ? dtdAbs : resolved;
                    InputSource resolvedSource = new InputSource(Files.newInputStream(toOpen));
                    resolvedSource.setSystemId(toOpen.toUri().toString());
                    return resolvedSource;
                }
                return new InputSource(new StringReader(""));
            });

            String injected = injectDoctype(textSupplier.get(),
                dtdName == null ? "grammar.dtd" : dtdName);
            reader.parse(new InputSource(new StringReader(injected)));
        } catch (Exception e) {
            if (errors.stream().noneMatch(ValidationError::fatal)) {
                Throwable cause = e instanceof java.io.UncheckedIOException uioe ? uioe.getCause() : e;
                errors.add(new ValidationError(0, 0,
                    String.valueOf(cause.getMessage()), Severity.FATAL, null));
            }
        }
        boolean schemaBroken = errors.stream().anyMatch(ValidationError::inSchema);
        if (schemaBroken) return new ValidationResult(false, errors);
        boolean invalid = errors.stream().anyMatch(e -> e.severity() != Severity.WARNING);
        return invalid ? new ValidationResult(false, errors) : new ValidationResult(true, errors);
    }

    /**
     * Inserisce (o sostituisce) la dichiarazione DOCTYPE con un riferimento
     * SYSTEM al DTD scelto, così il parser validante usa quella grammatica
     * anche quando il documento non dichiara alcun DOCTYPE.
     */
    static String injectDoctype(String xml, String systemId) {
        int i = 0;
        int n = xml.length();
        while (i < n) {
            int lt = xml.indexOf('<', i);
            if (lt < 0) return xml;
            if (xml.startsWith("<?", lt)) {
                int end = xml.indexOf("?>", lt + 2);
                if (end < 0) return xml;
                i = end + 2;
                continue;
            }
            if (xml.startsWith("<!--", lt)) {
                int end = xml.indexOf("-->", lt + 4);
                if (end < 0) return xml;
                i = end + 3;
                continue;
            }
            if (xml.startsWith("<!DOCTYPE", lt)) {
                int end = doctypeEnd(xml, lt);
                if (end < 0) return xml;
                String root = rootNameAfter(xml, end);
                if (root == null) return xml;
                String decl = "<!DOCTYPE " + root + " SYSTEM \"" + systemId + "\">";
                return xml.substring(0, lt) + decl + xml.substring(end);
            }
            if (xml.startsWith("<!", lt)) {
                int end = xml.indexOf('>', lt + 2);
                if (end < 0) return xml;
                i = end + 1;
                continue;
            }
            String root = rootNameAt(xml, lt);
            if (root == null) return xml;
            String decl = "<!DOCTYPE " + root + " SYSTEM \"" + systemId + "\">\n";
            return xml.substring(0, lt) + decl + xml.substring(lt);
        }
        return xml;
    }

    private static int doctypeEnd(String xml, int start) {
        int depth = 0;
        char quote = 0;
        for (int i = start; i < xml.length(); i++) {
            char c = xml.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '[') {
                depth++;
            } else if (c == ']') {
                depth = Math.max(0, depth - 1);
            } else if (c == '>' && depth == 0) {
                return i + 1;
            }
        }
        return -1;
    }

    private static String rootNameAfter(String xml, int from) {
        int lt = xml.indexOf('<', from);
        return lt < 0 ? null : rootNameAt(xml, lt);
    }

    private static String rootNameAt(String xml, int lt) {
        int i = lt + 1;
        if (i >= xml.length() || xml.charAt(i) == '/') return null;
        int start = i;
        while (i < xml.length()) {
            char c = xml.charAt(i);
            if (Character.isWhitespace(c) || c == '>' || c == '/' || c == '<') break;
            i++;
        }
        return i > start ? xml.substring(start, i) : null;
    }

    private static String readTextForDtd(Path file) throws IOException {
        Charset charset = detectCharsetForDtd(file);
        try {
            return Files.readString(file, charset);
        } catch (java.nio.charset.CharacterCodingException e) {
            return Files.readString(file, StandardCharsets.ISO_8859_1);
        }
    }

    private static Charset detectCharsetForDtd(Path file) {
        byte[] head;
        try (InputStream in = Files.newInputStream(file)) {
            head = in.readNBytes(1024);
        } catch (IOException e) {
            return StandardCharsets.UTF_8;
        }
        if (head.length >= 3
                && (head[0] & 0xFF) == 0xEF && (head[1] & 0xFF) == 0xBB && (head[2] & 0xFF) == 0xBF) {
            return StandardCharsets.UTF_8;
        }
        if (head.length >= 2 && (head[0] & 0xFF) == 0xFF && (head[1] & 0xFF) == 0xFE) {
            return StandardCharsets.UTF_16LE;
        }
        if (head.length >= 2 && (head[0] & 0xFF) == 0xFE && (head[1] & 0xFF) == 0xFF) {
            return StandardCharsets.UTF_16BE;
        }
        String declaration = new String(head, StandardCharsets.ISO_8859_1);
        Matcher m = java.util.regex.Pattern.compile(
            "<\\?xml[^>]*encoding\\s*=\\s*[\"']([^\"']+)[\"']").matcher(declaration);
        if (m.find()) {
            try {
                return Charset.forName(m.group(1).trim());
            } catch (Exception ignored) { }
        }
        return StandardCharsets.UTF_8;
    }

    private static Path resolveLocalDependency(Path baseDir, String systemId) {
        if (systemId == null || systemId.isBlank() || baseDir == null) return null;
        try {
            URI uri = URI.create(systemId);
            if (uri.getScheme() != null && !"file".equalsIgnoreCase(uri.getScheme())) return null;
            Path path = uri.getScheme() == null ? baseDir.resolve(systemId) : Path.of(uri);
            return path.toAbsolutePath().normalize();
        } catch (Exception e) {
            return null;
        }
    }

    private static ValidationError toError(SAXParseException e, Severity severity,
                                           String dtdUri, String dtdName) {
        boolean inSchema = e.getSystemId() != null && e.getSystemId().equals(dtdUri);
        return new ValidationError(Math.max(0, e.getLineNumber()),
            Math.max(0, e.getColumnNumber()), e.getMessage(), severity,
            inSchema ? dtdName : null);
    }

    /** Validazione RELAX NG via Jing (sintassi XML `.rng` o compatta `.rnc`). */
    private ValidationResult validateRelaxNg(Supplier<InputSource> sourceSupplier,
                                             Path grammarPath, boolean compact) {
        String grammarName = xsdNameOf(grammarPath);
        List<ValidationError> schemaErrors = new ArrayList<>();
        ErrorHandler schemaCollector = new ErrorHandler() {
            @Override public void warning(SAXParseException e) {
                schemaErrors.add(schemaProblem(e, Severity.WARNING, grammarName));
            }
            @Override public void error(SAXParseException e) {
                schemaErrors.add(schemaProblem(e, Severity.FATAL, grammarName));
            }
            @Override public void fatalError(SAXParseException e) throws SAXException {
                schemaErrors.add(schemaProblem(e, Severity.FATAL, grammarName));
                throw e;
            }
        };

        Object schema;
        try {
            Object propertyMap = jingPropertyMap(schemaCollector);
            InputSource schemaSource = new InputSource(Files.newInputStream(grammarPath));
            schemaSource.setSystemId(grammarPath.toUri().toString());
            schema = jingCreateSchema(schemaSource, propertyMap, compact);
        } catch (Exception e) {
            Throwable cause = unwrapJing(e);
            if (schemaErrors.stream().noneMatch(ValidationError::fatal)) {
                String message = cause.getMessage() == null || cause.getMessage().isBlank()
                    ? String.valueOf(cause) : cause.getMessage();
                schemaErrors.add(new ValidationError(0, 0, message,
                    Severity.FATAL, grammarName));
            }
            return new ValidationResult(false, schemaErrors);
        }
        if (schemaErrors.stream().anyMatch(ValidationError::fatal)) {
            return new ValidationResult(false, schemaErrors);
        }

        List<ValidationError> errors = new ArrayList<>(schemaErrors);
        ErrorHandler docCollector = new ErrorHandler() {
            @Override public void warning(SAXParseException e) {
                errors.add(documentProblem(e, Severity.WARNING));
            }
            @Override public void error(SAXParseException e) {
                errors.add(documentProblem(e, Severity.ERROR));
            }
            @Override public void fatalError(SAXParseException e) throws SAXException {
                errors.add(documentProblem(e, Severity.FATAL));
                throw e;
            }
        };

        InputStream opened = null;
        try {
            Object validator = jingCreateValidator(schema, jingPropertyMap(docCollector));

            SAXParserFactory factory = SAXParserFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);

            XMLReader reader = factory.newSAXParser().getXMLReader();
            try {
                reader.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            } catch (SAXException ignored) { }
            reader.setContentHandler(
                (org.xml.sax.ContentHandler) jingInvoke(validator, "getContentHandler"));
            reader.setDTDHandler(
                (org.xml.sax.DTDHandler) jingInvoke(validator, "getDTDHandler"));
            reader.setErrorHandler(docCollector);

            InputSource document = sourceSupplier.get();
            if (document.getByteStream() instanceof InputStream in) opened = in;
            reader.parse(document);
        } catch (Exception e) {
            if (errors.stream().noneMatch(ValidationError::fatal)) {
                Throwable cause = unwrapJing(
                    e instanceof java.io.UncheckedIOException uioe ? uioe.getCause() : e);
                errors.add(new ValidationError(0, 0,
                    String.valueOf(cause.getMessage()), Severity.FATAL, null));
            }
        } finally {
            if (opened != null) {
                try { opened.close(); } catch (IOException ignored) { }
            }
        }
        boolean invalid = errors.stream().anyMatch(e -> e.severity() != Severity.WARNING);
        return invalid ? new ValidationResult(false, errors) : new ValidationResult(true, errors);
    }

    // Jing viene usato via reflection: il suo jar non espone un nome di modulo
    // automatico valido (provider JARV mancante), quindi non può stare in
    // `requires` di module-info. A runtime è nel fat jar come le altre dipendenze.
    private static Object jingPropertyMap(ErrorHandler handler) throws Exception {
        Class<?> builderClass = Class.forName("com.thaiopensource.util.PropertyMapBuilder");
        Object builder = builderClass.getConstructor().newInstance();
        Object errorHandlerId = Class
            .forName("com.thaiopensource.validate.ValidateProperty")
            .getField("ERROR_HANDLER").get(null);
        builderClass.getMethod("put",
                Class.forName("com.thaiopensource.util.PropertyId"), Object.class)
            .invoke(builder, errorHandlerId, handler);
        return builderClass.getMethod("toPropertyMap").invoke(builder);
    }

    private static Object jingCreateSchema(InputSource source, Object propertyMap, boolean compact)
            throws Exception {
        Class<?> readerClass = Class.forName(compact
            ? "com.thaiopensource.validate.rng.CompactSchemaReader"
            : "com.thaiopensource.validate.rng.SAXSchemaReader");
        Object reader = readerClass.getMethod("getInstance").invoke(null);
        return readerClass.getMethod("createSchema", InputSource.class,
                Class.forName("com.thaiopensource.util.PropertyMap"))
            .invoke(reader, source, propertyMap);
    }

    private static Object jingCreateValidator(Object schema, Object propertyMap) throws Exception {
        return schema.getClass().getMethod("createValidator",
                Class.forName("com.thaiopensource.util.PropertyMap"))
            .invoke(schema, propertyMap);
    }

    private static Object jingInvoke(Object target, String method) throws Exception {
        try {
            return target.getClass().getMethod(method).invoke(target);
        } catch (java.lang.reflect.InvocationTargetException e) {
            Throwable cause = e.getTargetException();
            if (cause instanceof Exception ex) throw ex;
            throw new RuntimeException(cause);
        }
    }

    private static Throwable unwrapJing(Throwable throwable) {
        Throwable current = throwable;
        while (current instanceof java.lang.reflect.InvocationTargetException ite
                && ite.getTargetException() != null) {
            current = ite.getTargetException();
        }
        return current;
    }

    private ValidationResult validateDocument(CompiledSchema compiled, StreamSource source) {
        Schema schema = compiled.schema();
        // Gli eventuali avvisi di compilazione precedono gli errori del documento.
        List<ValidationError> errors = new ArrayList<>(compiled.problems());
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

            validator.validate(source);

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
