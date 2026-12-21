package it.touchinformatica.xmleditor.service;

import it.touchinformatica.xmleditor.util.SecureXmlParsing;
import org.w3c.dom.*;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Genera un documento XML di esempio, minimale ma valido, a partire da
 * uno schema XSD: richiede gli elementi obbligatori, sceglie la prima
 * alternativa delle `choice`, ripete i bounded una volta e valorizza
 * gli attributi dichiarati. Tipi ricorsivi vengono interrotti in profondità.
 */
public final class XsdSampleGenerator {

    public String generate(Path xsd) throws Exception {
        if (Files.size(xsd) > XmlService.MAX_DOM_CHARS) {
            throw new IOException("Schema too large for DOM sample generation (limit "
                + XmlService.MAX_DOM_CHARS + " bytes)");
        }
        Document schemaDoc = parseSchema(xsd);
        return new Generator(schemaDoc).generate();
    }

    private static Document parseSchema(Path xsd) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        SecureXmlParsing.harden(factory);
        DocumentBuilder builder = factory.newDocumentBuilder();
        builder.setErrorHandler(new org.xml.sax.ErrorHandler() {
            @Override public void warning(org.xml.sax.SAXParseException e) { }
            @Override public void error(org.xml.sax.SAXParseException e) throws SAXException { throw e; }
            @Override public void fatalError(org.xml.sax.SAXParseException e) throws SAXException { throw e; }
        });
        try (var in = Files.newInputStream(xsd)) {
            return builder.parse(in);
        }
    }

    private static final class Generator {
        private final Element schema;
        private final Map<String, Element> globalElements = new LinkedHashMap<>();
        private final Map<String, Element> complexTypes = new LinkedHashMap<>();
        private final Map<String, Element> simpleTypes = new LinkedHashMap<>();
        private final Map<String, Element> groups = new LinkedHashMap<>();
        private final Map<String, Element> attributeGroups = new LinkedHashMap<>();
        private final Map<String, Element> globalAttributes = new LinkedHashMap<>();
        private final String targetNamespace;
        private final boolean qualified;
        private int idCounter;

        Generator(Document schemaDoc) {
            this.schema = schemaDoc.getDocumentElement();
            String ns = attr(schema, "targetNamespace");
            this.targetNamespace = ns == null || ns.isBlank() ? null : ns;
            this.qualified = "qualified".equals(attr(schema, "elementFormDefault"));
            for (Element child : childElements(schema)) {
                String name = attr(child, "name");
                if (name == null) continue;
                switch (local(child)) {
                    case "element" -> globalElements.putIfAbsent(name, child);
                    case "complexType" -> complexTypes.putIfAbsent(name, child);
                    case "simpleType" -> simpleTypes.putIfAbsent(name, child);
                    case "group" -> groups.putIfAbsent(name, child);
                    case "attributeGroup" -> attributeGroups.putIfAbsent(name, child);
                    case "attribute" -> globalAttributes.putIfAbsent(name, child);
                    default -> { }
                }
            }
        }

        String generate() throws IOException {
            if (globalElements.isEmpty()) throw new IOException("No global element in schema");
            Element rootDecl = globalElements.values().iterator().next();
            String rootName = attr(rootDecl, "name");
            StringBuilder out = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
            writeElement(out, rootDecl, rootName, 0, false, new HashSet<>());
            return out.append('\n').toString();
        }

        private void writeElement(StringBuilder out, Element decl, String tag, int depth,
                                  boolean resetNs, Set<String> visiting) {
            Element resolved = resolveElement(decl);
            String attrs = buildAttributes(resolved, visiting);
            out.append('<').append(tag);
            if (depth == 0 && targetNamespace != null) {
                out.append(" xmlns=\"").append(escapeAttr(targetNamespace)).append('"');
            } else if (resetNs) {
                out.append(" xmlns=\"\"");
            }
            out.append(attrs).append('>');

            StringBuilder content = new StringBuilder();
            Element inlineComplex = directChild(resolved, "complexType");
            String type = attr(resolved, "type");
            if (inlineComplex != null) {
                writeComplexBody(inlineComplex, content, depth, visiting);
            } else if (type != null) {
                String typeLocal = localPart(type);
                Element namedComplex = complexTypes.get(typeLocal);
                if (namedComplex != null) {
                    if (visiting.add("type:" + typeLocal)) {
                        writeComplexBody(namedComplex, content, depth, visiting);
                        visiting.remove("type:" + typeLocal);
                    }
                } else {
                    content.append(escapeText(sampleForType(typeLocal, null, visiting)));
                }
            }
            out.append(content);
            out.append("</").append(tag).append('>');
        }

        private boolean writeComplexBody(Element complexType, StringBuilder out, int depth, Set<String> visiting) {
            Element complexContent = directChild(complexType, "complexContent");
            if (complexContent != null) {
                Element extension = directChild(complexContent, "extension");
                Element restriction = directChild(complexContent, "restriction");
                Element chosen = extension != null ? extension : restriction;
                if (chosen != null) {
                    boolean wrote = false;
                    String base = localPart(attr(chosen, "base"));
                    Element baseType = base == null ? null : complexTypes.get(base);
                    if (baseType != null && visiting.add("type:" + base)) {
                        wrote = writeComplexBody(baseType, out, depth, visiting);
                        visiting.remove("type:" + base);
                    }
                    Element particle = firstParticle(chosen);
                    if (particle != null) wrote |= writeParticle(particle, out, depth, visiting);
                    return wrote;
                }
            }
            Element simpleContent = directChild(complexType, "simpleContent");
            if (simpleContent != null) {
                Element extension = directChild(simpleContent, "extension");
                if (extension != null) {
                    String base = localPart(attr(extension, "base"));
                    out.append(escapeText(sampleForType(base, null, visiting)));
                    return false;
                }
            }
            Element particle = firstParticle(complexType);
            return particle != null && writeParticle(particle, out, depth, visiting);
        }

        private boolean writeParticle(Element particle, StringBuilder out, int depth, Set<String> visiting) {
            return switch (local(particle)) {
                case "sequence", "all" -> writeSequence(particle, out, depth, visiting);
                case "choice" -> writeChoice(particle, out, depth, visiting);
                case "group" -> writeGroupRef(particle, out, depth, visiting);
                case "element" -> writeElementParticle(particle, out, depth, visiting);
                default -> false;
            };
        }

        private boolean writeSequence(Element sequence, StringBuilder out, int depth, Set<String> visiting) {
            boolean wrote = false;
            boolean childReset = depth == 0 && targetNamespace != null && !qualified;
            for (Element child : childElements(sequence)) {
                String l = local(child);
                if (l.equals("element") || l.equals("group") || l.equals("sequence")
                        || l.equals("all") || l.equals("choice")) {
                    if (l.equals("element")) {
                        int repeats = repeats(child);
                        if (repeats > 0 && writeElementParticle(child, out, depth, visiting, childReset)) wrote = true;
                    } else {
                        StringBuilder tmp = new StringBuilder();
                        boolean w = writeParticle(child, tmp, depth, visiting);
                        if (w) {
                            out.append(tmp);
                            wrote = true;
                        }
                    }
                }
            }
            return wrote;
        }

        private boolean writeChoice(Element choice, StringBuilder out, int depth, Set<String> visiting) {
            for (Element child : childElements(choice)) {
                String l = local(child);
                if (l.equals("element") || l.equals("group") || l.equals("sequence")
                        || l.equals("all") || l.equals("choice")) {
                    StringBuilder tmp = new StringBuilder();
                    boolean reset = depth == 0 && targetNamespace != null && !qualified;
                    boolean w = l.equals("element")
                        ? writeElementParticle(child, tmp, depth, visiting, reset)
                        : writeParticle(child, tmp, depth, visiting);
                    if (w) {
                        out.append(tmp);
                        return true;
                    }
                }
            }
            return false;
        }

        private boolean writeGroupRef(Element groupRef, StringBuilder out, int depth, Set<String> visiting) {
            String ref = localPart(attr(groupRef, "ref"));
            Element group = ref == null ? null : groups.get(ref);
            if (group == null || !visiting.add("group:" + ref)) return false;
            Element particle = firstParticle(group);
            boolean wrote = particle != null && writeParticle(particle, out, depth, visiting);
            visiting.remove("group:" + ref);
            return wrote;
        }

        private boolean writeElementParticle(Element particle, StringBuilder out, int depth, Set<String> visiting) {
            return writeElementParticle(particle, out, depth, visiting,
                depth == 0 && targetNamespace != null && !qualified);
        }

        private boolean writeElementParticle(Element particle, StringBuilder out, int depth,
                                             Set<String> visiting, boolean resetNs) {
            int repeats = repeats(particle);
            if (repeats == 0) return false;
            String tag = tagNameOf(particle);
            boolean wrote = false;
            for (int i = 0; i < repeats; i++) {
                out.append('\n').append("    ".repeat(depth + 1));
                writeElement(out, particle, tag, depth + 1, resetNs, visiting);
                wrote = true;
            }
            return wrote;
        }

        private int repeats(Element particle) {
            int min = parseInt(attr(particle, "minOccurs"), 1);
            String maxRaw = attr(particle, "maxOccurs");
            int max = "unbounded".equals(maxRaw) ? Integer.MAX_VALUE : parseInt(maxRaw, min);
            if (max == 0) return 0;
            return Math.min(3, Math.max(1, min));
        }

        private String tagNameOf(Element decl) {
            String ref = attr(decl, "ref");
            if (ref != null) return localPart(ref);
            String name = attr(decl, "name");
            if (name != null) return name;
            String type = attr(decl, "type");
            return type != null ? localPart(type) : "element";
        }

        private Element resolveElement(Element decl) {
            String ref = attr(decl, "ref");
            if (ref != null) {
                Element global = globalElements.get(localPart(ref));
                return global != null ? global : decl;
            }
            return decl;
        }

        private String buildAttributes(Element decl, Set<String> visiting) {
            StringBuilder sb = new StringBuilder();
            Element complex = directChild(decl, "complexType");
            if (complex == null) {
                String type = localPart(attr(decl, "type"));
                complex = type == null ? null : complexTypes.get(type);
            }
            if (complex != null) appendAttributes(complex, sb, visiting);
            return sb.toString();
        }

        private void appendAttributes(Element complexType, StringBuilder sb, Set<String> visiting) {
            Element content = directChild(complexType, "complexContent");
            Element extension = content == null ? null : directChild(content, "extension");
            if (extension != null) {
                String base = localPart(attr(extension, "base"));
                Element baseType = base == null ? null : complexTypes.get(base);
                if (baseType != null && visiting.add("type:" + base)) {
                    appendAttributes(baseType, sb, visiting);
                    visiting.remove("type:" + base);
                }
            }
            for (Element child : childElements(complexType)) {
                if (local(child).equals("attribute")) {
                    appendAttribute(child, sb, visiting);
                } else if (local(child).equals("attributeGroup")) {
                    String ref = localPart(attr(child, "ref"));
                    Element group = ref == null ? null : attributeGroups.get(ref);
                    if (group != null && visiting.add("attrGroup:" + ref)) {
                        for (Element ga : childElements(group)) {
                            if (local(ga).equals("attribute")) appendAttribute(ga, sb, visiting);
                        }
                        visiting.remove("attrGroup:" + ref);
                    }
                }
            }
            if (extension != null) {
                for (Element child : childElements(extension)) {
                    if (local(child).equals("attribute")) appendAttribute(child, sb, visiting);
                }
            }
        }

        private void appendAttribute(Element attrDecl, StringBuilder sb, Set<String> visiting) {
            if ("prohibited".equals(attr(attrDecl, "use"))) return;
            Element decl = resolveAttribute(attrDecl);
            String name = attr(decl, "name");
            if (name == null) name = localPart(attr(attrDecl, "ref"));
            if (name == null) return;
            String value = attributeValue(decl, visiting);
            sb.append(' ').append(name).append("=\"").append(escapeAttr(value)).append('"');
        }

        private Element resolveAttribute(Element decl) {
            String ref = attr(decl, "ref");
            if (ref != null) {
                Element global = globalAttributes.get(localPart(ref));
                return global != null ? global : decl;
            }
            return decl;
        }

        private String attributeValue(Element decl, Set<String> visiting) {
            Element inlineSimple = directChild(decl, "simpleType");
            if (inlineSimple != null) return sampleSimple(inlineSimple, visiting);
            String type = localPart(attr(decl, "type"));
            if (type != null && simpleTypes.containsKey(type)) {
                return sampleSimple(simpleTypes.get(type), visiting);
            }
            String value = sampleBuiltin(type);
            Element fixed = directChild(decl, "fixed");
            String fixedVal = fixed != null ? fixed.getTextContent().trim()
                : attr(decl, "fixed");
            return fixedVal != null && !fixedVal.isBlank() ? fixedVal : value;
        }

        private String sampleForType(String typeLocal, Element ignored, Set<String> visiting) {
            if (typeLocal == null) return "text";
            Element simple = simpleTypes.get(typeLocal);
            if (simple != null) return sampleSimple(simple, visiting);
            return sampleBuiltin(typeLocal);
        }

        private String sampleSimple(Element simpleDecl, Set<String> visiting) {
            for (Element node : descendants(simpleDecl)) {
                if (local(node).equals("enumeration")) {
                    String v = attr(node, "value");
                    if (v != null) return v;
                }
            }
            Element list = firstDescendant(simpleDecl, "list");
            if (list != null) {
                String item = localPart(attr(list, "itemType"));
                return sampleForType(item, null, visiting);
            }
            Element union = firstDescendant(simpleDecl, "union");
            if (union != null) {
                String members = attr(union, "memberTypes");
                if (members != null && !members.isBlank()) {
                    return sampleForType(members.trim().split("\\s+")[0], null, visiting);
                }
            }
            Element restriction = firstDescendant(simpleDecl, "restriction");
            if (restriction != null) {
                String base = localPart(attr(restriction, "base"));
                if (base != null && simpleTypes.containsKey(base) && visiting.add("simple:" + base)) {
                    String v = sampleSimple(simpleTypes.get(base), visiting);
                    visiting.remove("simple:" + base);
                    return v;
                }
                return sampleBuiltin(base);
            }
            return "text";
        }

        private String sampleBuiltin(String type) {
            if (type == null) return "text";
            String fixed = attr(schema, "fixed");
            return switch (type) {
                case "string", "normalizedString", "token", "language", "Name", "NCName", "IDREFS" -> "text";
                case "boolean" -> "true";
                case "decimal", "integer", "long", "int", "short", "byte",
                     "unsignedLong", "unsignedInt", "unsignedShort", "unsignedByte",
                     "nonNegativeInteger", "positiveInteger", "nonPositiveInteger", "negativeInteger" -> "0";
                case "float", "double" -> "0.0";
                case "date" -> "2020-01-01";
                case "dateTime" -> "2020-01-01T00:00:00";
                case "time" -> "00:00:00";
                case "duration" -> "P1D";
                case "gYear" -> "2020";
                case "gYearMonth" -> "2020-01";
                case "monthDay" -> "--01-01";
                case "day" -> "---01";
                case "month" -> "--01";
                case "anyURI" -> "https://example.org/";
                case "QName" -> "example";
                case "hexBinary" -> "00";
                case "ID" -> "id" + (++idCounter);
                default -> "text";
            };
        }

        private Element firstParticle(Element parent) {
            for (Element child : childElements(parent)) {
                String l = local(child);
                if (l.equals("sequence") || l.equals("all") || l.equals("choice") || l.equals("group")) {
                    return child;
                }
            }
            return null;
        }
    }

    // ── Helpers DOM ──

    private static String local(Element e) {
        return e.getLocalName() != null ? e.getLocalName() : e.getTagName();
    }

    private static String attr(Element e, String name) {
        if (e == null) return null;
        String v = e.getAttribute(name);
        return v == null || v.isEmpty() ? null : v;
    }

    private static String localPart(String qname) {
        if (qname == null) return null;
        int colon = qname.indexOf(':');
        return colon >= 0 ? qname.substring(colon + 1) : qname;
    }

    private static List<Element> childElements(Node parent) {
        List<Element> list = new ArrayList<>();
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element el) list.add(el);
        }
        return list;
    }

    private static Element directChild(Element parent, String localName) {
        for (Element child : childElements(parent)) {
            if (local(child).equals(localName)) return child;
        }
        return null;
    }

    private static Element firstDescendant(Node node, String localName) {
        for (Element d : descendants(node)) {
            if (local(d).equals(localName)) return d;
        }
        return null;
    }

    private static List<Element> descendants(Node node) {
        List<Element> out = new ArrayList<>();
        collect(node, out);
        return out;
    }

    private static void collect(Node node, List<Element> out) {
        NodeList children = node.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            if (child instanceof Element el) {
                out.add(el);
                collect(el, out);
            }
        }
    }

    private static int parseInt(String raw, int fallback) {
        try {
            return raw == null ? fallback : Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static String escapeText(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static String escapeAttr(String s) {
        return escapeText(s).replace("\"", "&quot;");
    }
}
