package it.touchinformatica.xmleditor.service;

import it.touchinformatica.xmleditor.util.SecureXmlParsing;
import org.w3c.dom.*;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.StringReader;
import java.util.*;

/**
 * Confronto strutturale tra due documenti XML.
 *
 * <p>Gli elementi sono abbinati per nome qualificato e posizione tra i
 * fratelli con lo stesso nome; vengono riportati tag cambiati, attributi
 * aggiunti/rimossi/valori diversi, testi diversi, elementi aggiunti o rimossi.
 * La sola indentazione e l’ordine degli attributi non producono differenze.</p>
 */
public final class XmlDiffService {

    public enum Kind { ADDED, REMOVED, TAG_CHANGED, TEXT_CHANGED, ATTRIBUTE_CHANGED }

    /**
     * Una differenza: percorso XPath-ish, dettaglio testuale, nome tag per la
     * navigazione e valori sinistro/destro (null dal lato assente).
     */
    public record DiffEntry(Kind kind, String path, String detail, String tag,
                            String leftValue, String rightValue) {
        public DiffEntry(Kind kind, String path, String detail, String tag) {
            this(kind, path, detail, tag, null, null);
        }
    }

    public List<DiffEntry> compare(String leftXml, String rightXml) throws Exception {
        if (leftXml.length() > XmlService.MAX_DOM_CHARS
                || rightXml.length() > XmlService.MAX_DOM_CHARS) {
            throw new IllegalArgumentException(
                "Document too large for DOM diff (limit " + XmlService.MAX_DOM_CHARS + " chars)");
        }
        Element left = parse(leftXml).getDocumentElement();
        Element right = parse(rightXml).getDocumentElement();
        List<DiffEntry> out = new ArrayList<>();
        compareElements(left, right, "/" + displayName(left), out);
        return List.copyOf(out);
    }

    private void compareElements(Element left, Element right, String path, List<DiffEntry> out) {
        if (!qName(left).equals(qName(right))) {
            out.add(new DiffEntry(Kind.TAG_CHANGED, path,
                displayName(left) + " -> " + displayName(right), displayName(left),
                displayName(left), displayName(right)));
            return;
        }

        Map<String, String> leftAttrs = attributes(left);
        Map<String, String> rightAttrs = attributes(right);
        Set<String> attrNames = new LinkedHashSet<>();
        attrNames.addAll(leftAttrs.keySet());
        attrNames.addAll(rightAttrs.keySet());
        for (String name : attrNames) {
            String lv = leftAttrs.get(name);
            String rv = rightAttrs.get(name);
            if (!Objects.equals(lv, rv)) {
                out.add(new DiffEntry(Kind.ATTRIBUTE_CHANGED, path + "/@" + name,
                    "@" + name + ": " + show(lv) + " -> " + show(rv), displayName(left), lv, rv));
            }
        }

        String leftText = directText(left);
        String rightText = directText(right);
        if (!leftText.equals(rightText)) {
            out.add(new DiffEntry(Kind.TEXT_CHANGED, path,
                "\"" + abbreviate(leftText) + "\" -> \"" + abbreviate(rightText) + "\"",
                displayName(left), leftText, rightText));
        }

        List<Element> leftChildren = childElements(left);
        List<Element> rightChildren = childElements(right);
        Map<String, List<Element>> leftGroups = group(leftChildren);
        Map<String, List<Element>> rightGroups = group(rightChildren);
        Set<String> keys = new LinkedHashSet<>();
        keys.addAll(leftGroups.keySet());
        keys.addAll(rightGroups.keySet());

        for (String key : keys) {
            List<Element> lg = leftGroups.getOrDefault(key, List.of());
            List<Element> rg = rightGroups.getOrDefault(key, List.of());
            int max = Math.max(lg.size(), rg.size());
            for (int i = 0; i < max; i++) {
                Element le = i < lg.size() ? lg.get(i) : null;
                Element re = i < rg.size() ? rg.get(i) : null;
                String segment = "/" + displayName(le != null ? le : re)
                    + (max > 1 ? "[" + (i + 1) + "]" : "");
                String childPath = path + segment;
                if (le == null) {
                    out.add(new DiffEntry(Kind.ADDED, childPath,
                        "+ " + displayName(re), displayName(re), null, summarize(re)));
                } else if (re == null) {
                    out.add(new DiffEntry(Kind.REMOVED, childPath,
                        "- " + displayName(le), displayName(le), summarize(le), null));
                } else {
                    compareElements(le, re, childPath, out);
                }
            }
        }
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

    private static String qName(Element e) {
        String ns = e.getNamespaceURI() == null ? "" : e.getNamespaceURI();
        String local = e.getLocalName() != null ? e.getLocalName() : e.getTagName();
        return ns + "|" + local;
    }

    private static String displayName(Element e) {
        if (e.getNodeName() != null && !e.getNodeName().isEmpty()) return e.getNodeName();
        return e.getLocalName() != null ? e.getLocalName() : e.getTagName();
    }

    private static Map<String, String> attributes(Element e) {
        Map<String, String> map = new LinkedHashMap<>();
        NamedNodeMap attrs = e.getAttributes();
        for (int i = 0; i < attrs.getLength(); i++) {
            Node attr = attrs.item(i);
            map.put(attr.getNodeName(), attr.getNodeValue());
        }
        return map;
    }

    private static List<Element> childElements(Element e) {
        List<Element> list = new ArrayList<>();
        NodeList children = e.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element child) list.add(child);
        }
        return list;
    }

    private static Map<String, List<Element>> group(List<Element> elements) {
        Map<String, List<Element>> groups = new LinkedHashMap<>();
        for (Element e : elements) {
            groups.computeIfAbsent(qName(e), k -> new ArrayList<>()).add(e);
        }
        return groups;
    }

    private static String directText(Element e) {
        StringBuilder sb = new StringBuilder();
        NodeList children = e.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            if (child.getNodeType() == Node.TEXT_NODE || child.getNodeType() == Node.CDATA_SECTION_NODE) {
                sb.append(child.getTextContent());
            }
        }
        return sb.toString().replaceAll("\\s+", " ").trim();
    }

    /** Sintesi di un elemento aggiunto/rimosso per la colonna destra/sinistra del diff. */
    private static String summarize(Element e) {
        String text = directText(e);
        String attrs = attributes(e).entrySet().stream()
            .limit(3)
            .map(en -> en.getKey() + "=\"" + en.getValue() + "\"")
            .reduce((a, b) -> a + " " + b).orElse("");
        StringBuilder sb = new StringBuilder(displayName(e));
        if (!attrs.isEmpty()) sb.append(' ').append(attrs);
        if (!text.isEmpty()) sb.append(" = ").append(text);
        return sb.toString();
    }

    private static String show(String value) {
        return value == null ? "(missing)" : "\"" + abbreviate(value) + "\"";
    }

    private static String abbreviate(String text) {
        return text.length() <= 80 ? text : text.substring(0, 77) + "…";
    }
}
