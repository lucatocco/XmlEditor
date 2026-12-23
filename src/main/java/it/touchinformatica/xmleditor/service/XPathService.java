package it.touchinformatica.xmleditor.service;

import it.touchinformatica.xmleditor.util.SecureXmlParsing;
import org.w3c.dom.*;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

import net.sf.saxon.s9api.XdmAtomicValue;
import net.sf.saxon.s9api.XdmNode;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.StringReader;
import java.util.*;

/**
 * Valutazione XPath su un documento in memoria, con i prefissi dichiarati
 * nel documento stesso raccolti automaticamente.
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

        var processor = SaxonEngine.create();
        var compiler = processor.newXPathCompiler();
        compiler.setLanguageVersion("3.1");
        new DocumentNamespaceContext(doc).prefixes.forEach(compiler::declareNamespace);
        var selector = compiler.compile(expression).load();
        selector.setContextItem(processor.newDocumentBuilder().wrap(doc));
        List<Result> results = new ArrayList<>();
        Map<Element, Integer> indices = new IdentityHashMap<>();
        long length = 0;
        for (var item : selector) {
            if (results.size() >= 100_000) throw new IllegalArgumentException("XPath: > 100000");
            String path;
            String value;
            if (!(item instanceof XdmNode xdm) || !(xdm.getExternalNode() instanceof Node node)) {
                path = expression;
                value = item instanceof XdmAtomicValue || item instanceof XdmNode
                    ? item.getStringValue() : item.toString();
            } else {
                path = switch (node) {
                    case Attr attr -> buildPath(attr.getOwnerElement(), indices) + "/@" + attr.getName();
                    case Text text -> (text.getParentNode() instanceof Element el ? buildPath(el, indices) : "") + "/text()";
                    case Element el -> buildPath(el, indices);
                    default -> "/";
                };
                value = abbreviate(xdm.getStringValue().replaceAll("\\s+", " ").trim());
            }
            length += path.length() + value.length();
            if (length > 2L * XmlService.MAX_DOM_CHARS) throw new IllegalArgumentException("XPath: > 10000000");
            results.add(new Result(path, value));
        }
        return results;
    }

    /** Percorso stile XPath di un elemento, con indice solo se il nome si ripete tra fratelli. */
    private static String buildPath(Element element, Map<Element, Integer> indices) {
        Deque<String> segments = new ArrayDeque<>();
        Node current = element;
        while (current instanceof Element el) {
            String name = el.getNodeName();
            if (!indices.containsKey(el)) {
                // Una scansione per famiglia, anche per selezioni con migliaia di fratelli.
                Map<String, Element> first = new HashMap<>();
                Map<String, Integer> counts = new HashMap<>();
                for (Node n = el.getParentNode().getFirstChild(); n != null; n = n.getNextSibling()) {
                    if (!(n instanceof Element sibling)) continue;
                    String tag = sibling.getNodeName();
                    int ordinal = counts.merge(tag, 1, Integer::sum);
                    if (ordinal == 1) first.put(tag, sibling);
                    if (ordinal == 2) indices.put(first.get(tag), 1);
                    indices.put(sibling, ordinal == 1 ? 0 : ordinal);
                }
            }
            int index = indices.get(el);
            segments.addFirst("/" + name + (index > 0 ? "[" + index + "]" : ""));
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
    private static final class DocumentNamespaceContext {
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
                    if (name.equals("xmlns") && element.getParentNode() instanceof Document) {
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

    }
}
