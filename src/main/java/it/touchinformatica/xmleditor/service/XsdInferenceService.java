package it.touchinformatica.xmleditor.service;

import it.touchinformatica.xmleditor.util.SecureXmlParsing;
import org.w3c.dom.*;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.StringReader;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Inferisce uno schema XSD da un documento campione: nomi di elementi e
 * attributi, tipi scalari dedotti dai valori (interi, decimali, booleani,
 * date), ripetizioni come `maxOccurs="unbounded"` e occorrenze parziali
 * come `minOccurs="0"`. È una bozza utile da rifinire, non una specifica.
 */
public final class XsdInferenceService {

    public String infer(String xml) throws Exception {
        if (xml.length() > XmlService.MAX_DOM_CHARS) {
            throw new IllegalArgumentException(
                "Document too large for DOM schema inference (limit " + XmlService.MAX_DOM_CHARS + " chars)");
        }
        Element root = parse(xml).getDocumentElement();
        NodeInfo rootInfo = analyze(root);
        String targetNs = root.getNamespaceURI();

        StringBuilder out = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        out.append("<xs:schema xmlns:xs=\"http://www.w3.org/2001/XMLSchema\"");
        if (targetNs != null && !targetNs.isBlank()) {
            out.append(" xmlns:tns=\"").append(escapeAttr(targetNs)).append('"');
            out.append(" targetNamespace=\"").append(escapeAttr(targetNs)).append('"');
            out.append(" elementFormDefault=\"qualified\"");
        }
        out.append(">\n");
        writeElementDecl(out, localName(root), rootInfo, 1);
        out.append("</xs:schema>\n");
        return out.toString();
    }

    private NodeInfo analyze(Element element) {
        NodeInfo info = new NodeInfo();
        info.occurrences = 1;
        NamedNodeMap attrs = element.getAttributes();
        for (int i = 0; i < attrs.getLength(); i++) {
            Node attr = attrs.item(i);
            info.attributes.computeIfAbsent(attr.getNodeName(), k -> new AttrInfo())
                .values.add(attr.getNodeValue());
            info.attributeCounts.merge(attr.getNodeName(), 1, Integer::sum);
        }

        StringBuilder text = new StringBuilder();
        Map<String, Integer> countsInThisParent = new LinkedHashMap<>();
        for (int i = 0; i < element.getChildNodes().getLength(); i++) {
            Node child = element.getChildNodes().item(i);
            if (child instanceof Element childElement) {
                info.mixed = true;
                String name = childElement.getNodeName();
                countsInThisParent.merge(name, 1, Integer::sum);
                NodeInfo childInfo = info.children.computeIfAbsent(
                    name, k -> new NodeInfo(localName(childElement)));
                NodeInfo analyzed = analyze(childElement);
                childInfo.merge(analyzed);
            } else if (child.getNodeType() == Node.TEXT_NODE
                    || child.getNodeType() == Node.CDATA_SECTION_NODE) {
                text.append(child.getTextContent());
            }
        }
        String trimmed = text.toString().trim();
        if (!trimmed.isBlank()) {
            info.texts.add(trimmed);
            if (!info.children.isEmpty()) info.mixed = true;
        } else if (!info.children.isEmpty()) {
            info.mixed = false;   // solo indentazione tra gli elementi figli
        }
        countsInThisParent.forEach((name, count) -> {
            info.maxPerParent.merge(name, count, Math::max);
            info.childOccurrences.merge(name, 1, Integer::sum);
        });
        if (info.children.isEmpty()) info.mixed = false;
        return info;
    }

    private void writeElementDecl(StringBuilder out, String name, NodeInfo info, int depth) {
        String indent = "    ".repeat(depth);
        out.append(indent).append("<xs:element name=\"").append(escapeAttr(name)).append('"');
        if (info.children.isEmpty()) {
            out.append(" type=\"").append(inferType(info.texts)).append("\"/>\n");
            return;
        }
        out.append(">\n");
        String contentIndent = "    ".repeat(depth + 1);
        out.append(contentIndent).append("<xs:complexType");
        if (info.mixed) out.append(" mixed=\"true\"");
        out.append(">\n");
        String particleIndent = "    ".repeat(depth + 2);
        out.append(particleIndent).append("<xs:sequence>\n");
        info.children.forEach((childName, childInfo) -> {
            String childIndent = "    ".repeat(depth + 3);
            out.append(childIndent).append("<xs:element name=\"")
                .append(escapeAttr(childInfo.displayName)).append('"');
            int presentIn = info.childOccurrences.getOrDefault(childName, 0);
            if (presentIn < info.occurrences) out.append(" minOccurs=\"0\"");
            if (info.maxPerParent.getOrDefault(childName, 1) > 1) {
                out.append(" maxOccurs=\"unbounded\"");
            }
            if (childInfo.children.isEmpty()) {
                out.append(" type=\"").append(inferType(childInfo.texts)).append("\"/>\n");
            } else {
                out.append(">\n");
                writeComplexContent(out, childInfo, depth + 3);
                out.append(childIndent).append("</xs:element>\n");
            }
        });
        out.append(particleIndent).append("</xs:sequence>\n");
        writeAttributes(out, info, depth + 2);
        out.append(contentIndent).append("</xs:complexType>\n");
        out.append(indent).append("</xs:element>\n");
    }

    private void writeComplexContent(StringBuilder out, NodeInfo info, int elementDepth) {
        String contentIndent = "    ".repeat(elementDepth + 1);
        out.append(contentIndent).append("<xs:complexType");
        if (info.mixed) out.append(" mixed=\"true\"");
        out.append(">\n");
        String particleIndent = "    ".repeat(elementDepth + 2);
        out.append(particleIndent).append("<xs:sequence>\n");
        info.children.forEach((childName, childInfo) -> {
            String childIndent = "    ".repeat(elementDepth + 3);
            out.append(childIndent).append("<xs:element name=\"")
                .append(escapeAttr(childInfo.displayName)).append('"');
            int presentIn = info.childOccurrences.getOrDefault(childName, 0);
            if (presentIn < info.occurrences) out.append(" minOccurs=\"0\"");
            if (info.maxPerParent.getOrDefault(childName, 1) > 1) {
                out.append(" maxOccurs=\"unbounded\"");
            }
            if (childInfo.children.isEmpty()) {
                out.append(" type=\"").append(inferType(childInfo.texts)).append("\"/>\n");
            } else {
                out.append(">\n");
                writeComplexContent(out, childInfo, elementDepth + 3);
                out.append(childIndent).append("</xs:element>\n");
            }
        });
        out.append(particleIndent).append("</xs:sequence>\n");
        writeAttributes(out, info, elementDepth + 2);
        out.append(contentIndent).append("</xs:complexType>\n");
    }

    private void writeAttributes(StringBuilder out, NodeInfo info, int depth) {
        info.attributes.forEach((attrName, attrInfo) -> {
            out.append("    ".repeat(depth)).append("<xs:attribute name=\"")
                .append(escapeAttr(attrName)).append("\" type=\"")
                .append(inferType(attrInfo.values)).append('"');
            int present = info.attributeCounts.getOrDefault(attrName, 0);
            if (present < info.occurrences) out.append(" use=\"optional\"");
            out.append("/>\n");
        });
    }

    private String inferType(List<String> values) {
        List<String> present = values.stream().filter(v -> v != null && !v.isBlank()).toList();
        if (present.isEmpty()) return "xs:string";
        if (present.stream().allMatch(v -> Pattern.matches("-?\\d+", v.trim()))) return "xs:integer";
        if (present.stream().allMatch(v -> Pattern.matches("-?\\d+(\\.\\d+)?", v.trim()))) return "xs:decimal";
        if (present.stream().allMatch(v -> v.trim().equals("true") || v.trim().equals("false"))) return "xs:boolean";
        if (present.stream().allMatch(v -> Pattern.matches("\\d{4}-\\d{2}-\\d{2}", v.trim()))) return "xs:date";
        if (present.stream().allMatch(v -> Pattern.matches("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}.*", v.trim()))) return "xs:dateTime";
        return "xs:string";
    }

    private static String localName(Element e) {
        return e.getLocalName() != null ? e.getLocalName() : e.getTagName();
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

    private static String escapeAttr(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace("\"", "&quot;");
    }

    private static final class AttrInfo {
        final List<String> values = new ArrayList<>();
    }

    private static final class NodeInfo {
        String displayName;
        int occurrences;
        boolean mixed;
        final List<String> texts = new ArrayList<>();
        final Map<String, NodeInfo> children = new LinkedHashMap<>();
        final Map<String, Integer> childOccurrences = new LinkedHashMap<>();
        final Map<String, Integer> maxPerParent = new LinkedHashMap<>();
        final Map<String, AttrInfo> attributes = new LinkedHashMap<>();
        final Map<String, Integer> attributeCounts = new LinkedHashMap<>();

        NodeInfo() { }

        NodeInfo(String displayName) {
            this.displayName = displayName;
        }

        void merge(NodeInfo other) {
            this.occurrences += other.occurrences;
            this.texts.addAll(other.texts);
            this.mixed |= other.mixed;
            other.attributes.forEach((name, info) -> {
                AttrInfo mine = this.attributes.computeIfAbsent(name, k -> new AttrInfo());
                mine.values.addAll(info.values);
            });
            this.attributeCounts.putAll(other.attributeCounts);
            // Nota: un attributo presente in più occorrenze dello stesso elemento
            // viene contato una sola volta per occorrenza nel merge qui sopra.
            other.children.forEach((name, child) -> {
                NodeInfo mine = this.children.computeIfAbsent(name, k -> new NodeInfo(child.displayName));
                mine.merge(child);
            });
            other.childOccurrences.forEach((name, count) ->
                this.childOccurrences.merge(name, count, Integer::sum));
            other.maxPerParent.forEach((name, count) ->
                this.maxPerParent.merge(name, count, Math::max));
        }
    }
}
