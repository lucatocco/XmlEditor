package it.touchinformatica.xmleditor.service;

import it.touchinformatica.xmleditor.util.SecureXmlParsing;
import org.w3c.dom.*;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

import javax.xml.XMLConstants;
import javax.xml.namespace.NamespaceContext;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathExpressionException;
import javax.xml.xpath.XPathFactory;
import java.io.StringReader;
import java.util.*;

/**
 * Valutazione XPath su un documento in memoria, con i prefissi dichiarati
 * nel documento stesso raccolti automaticamente nel `NamespaceContext`.
 */
public final class XPathService {

    /** Un risultato: percorso del nodo e valore testuale (accorciato). */
    public record Result(String path, String value) {}

    public List<Result> evaluate(String xml, String expression) throws Exception {
        if (xml.length() > XmlService.MAX_DOM_CHARS) {
            throw new IllegalArgumentException(
                "Document too large for DOM XPath evaluation (limit " + XmlService.MAX_DOM_CHARS + " chars)");
        }
        Document doc = parse(xml);

        XPathFactory factory = XPathFactory.newInstance();
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        XPath xpath = factory.newXPath();
        xpath.setNamespaceContext(new DocumentNamespaceContext(doc));

        try {
            Object evaluated = xpath.evaluate(expression, doc, XPathConstants.NODESET);
            List<Result> results = nodeResults((NodeList) evaluated);
            if (!results.isEmpty()) return results;
        } catch (XPathExpressionException e) {
            // Forse è un’espressione scalare: si riprova come stringa e, se non
            // produce nulla, si rilancia l’errore originale più informativo.
            try {
                String scalar = xpath.evaluate(expression, doc);
                if (scalar != null && !scalar.isBlank()) {
                    return List.of(new Result(expression, scalar.trim()));
                }
            } catch (XPathExpressionException ignored) {
                // si rilancia sotto
            }
            throw e;
        }

        // NodeSet vuoto: potrebbe essere uno scalare (es. count(...)).
        String scalar = xpath.evaluate(expression, doc);
        return scalar == null || scalar.isBlank()
            ? List.of()
            : List.of(new Result(expression, scalar.trim()));
    }

    private List<Result> nodeResults(NodeList nodes) {
        List<Result> results = new ArrayList<>();
        for (int i = 0; i < nodes.getLength(); i++) {
            Node node = nodes.item(i);
            String path;
            String value;
            if (node instanceof Attr attr) {
                Element owner = attr.getOwnerElement();
                path = buildPath(owner) + "/@" + attr.getName();
                value = attr.getValue();
            } else if (node instanceof Text text) {
                Node parent = text.getParentNode();
                path = (parent instanceof Element el ? buildPath(el) : "/") + "/text()";
                value = text.getTextContent();
            } else if (node instanceof Element el) {
                path = buildPath(el);
                value = el.getTextContent();
            } else {
                path = "/";
                value = node.getTextContent();
            }
            results.add(new Result(path, abbreviate(value == null ? "" : value.replaceAll("\\s+", " ").trim())));
        }
        return results;
    }

    /** Percorso stile XPath di un elemento, con indice solo se il nome si ripete tra fratelli. */
    static String buildPath(Element element) {
        Deque<String> segments = new ArrayDeque<>();
        Node current = element;
        while (current instanceof Element el) {
            String name = el.getNodeName();
            int index = 1;
            int sameName = 0;
            Node sibling = el.getParentNode() != null ? el.getParentNode().getFirstChild() : null;
            while (sibling != null) {
                if (sibling instanceof Element sib && sib.getNodeName().equals(name)) {
                    sameName++;
                    if (sib == el) index = sameName;
                }
                sibling = sibling.getNextSibling();
            }
            segments.addFirst("/" + name + (sameName > 1 ? "[" + index + "]" : ""));
            current = el.getParentNode();
        }
        return segments.isEmpty() ? "/" : String.join("", segments);
    }

    private static Document parse(String xml) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        SecureXmlParsing.harden(factory);
        DocumentBuilder builder = factory.newDocumentBuilder();
        builder.setErrorHandler(new org.xml.sax.ErrorHandler() {
            @Override public void warning(org.xml.sax.SAXParseException e) { }
            @Override public void error(org.xml.sax.SAXParseException e) throws SAXException { throw e; }
            @Override public void fatalError(org.xml.sax.SAXParseException e) throws SAXException { throw e; }
        });
        return builder.parse(new InputSource(new StringReader(xml)));
    }

    private static String abbreviate(String text) {
        return text.length() <= 160 ? text : text.substring(0, 157) + "…";
    }

    /** Prefissi raccolti dalle dichiarazioni `xmlns` presenti nel documento. */
    private static final class DocumentNamespaceContext implements NamespaceContext {
        private final Map<String, String> prefixes = new LinkedHashMap<>();

        DocumentNamespaceContext(Document doc) {
            collect(doc.getDocumentElement());
        }

        private void collect(Node node) {
            if (node instanceof Element element) {
                NamedNodeMap attrs = element.getAttributes();
                for (int i = 0; i < attrs.getLength(); i++) {
                    Node attr = attrs.item(i);
                    String name = attr.getNodeName();
                    if (name.equals("xmlns")) {
                        prefixes.putIfAbsent("", attr.getNodeValue());
                    } else if (name.startsWith("xmlns:")) {
                        prefixes.putIfAbsent(name.substring("xmlns:".length()), attr.getNodeValue());
                    }
                }
            }
            NodeList children = node.getChildNodes();
            if (children != null) {
                for (int i = 0; i < children.getLength(); i++) collect(children.item(i));
            }
        }

        @Override public String getNamespaceURI(String prefix) {
            if (prefix == null) throw new IllegalArgumentException("prefix null");
            return prefixes.getOrDefault(prefix, XMLConstants.NULL_NS_URI);
        }

        @Override public String getPrefix(String namespaceURI) {
            for (Map.Entry<String, String> e : prefixes.entrySet()) {
                if (e.getValue().equals(namespaceURI)) return e.getKey();
            }
            return null;
        }

        @Override public Iterator<String> getPrefixes(String namespaceURI) {
            String prefix = getPrefix(namespaceURI);
            return prefix == null ? Collections.emptyIterator() : List.of(prefix).iterator();
        }
    }
}
