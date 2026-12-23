package it.touchinformatica.xmleditor.service;

import it.touchinformatica.xmleditor.util.SecureXmlParsing;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Suggerimenti di completamento ricavati da uno schema XSD: elementi figli
 * attesi, attributi dell’elemento corrente e valori enumerati, con la
 * documentazione (`xs:documentation`) quando presente. Import/include
 * locali vengono seguiti ricorsivamente; il modello è in cache per impronta
 * dei file (dimensione + mtime), come la cache degli schemi di validazione.
 */
public final class SchemaCompletionService {

    public record Suggestion(String text, String detail) {}

    private record CachedModel(SchemaModel model, Map<Path, String> stamps) {}

    private static final Map<Path, CachedModel> CACHE = new ConcurrentHashMap<>();

    public synchronized List<Suggestion> childElementSuggestions(
            Path schema, String parentElement, String partial) throws Exception {
        SchemaModel model = loadModel(schema);
        List<String> names = parentElement == null || parentElement.isBlank()
            ? new ArrayList<>(model.globalElements.keySet())
            : model.childElementNames(parentElement);
        return filter(names, partial).stream()
            .map(name -> new Suggestion(name, model.documentationForElement(model.findElementDecl(name))))
            .toList();
    }

    public synchronized List<Suggestion> attributeSuggestions(
            Path schema, String element, String partial) throws Exception {
        SchemaModel model = loadModel(schema);
        return model.attributesOf(element).stream()
            .filter(attr -> matches(attr.name(), partial))
            .map(attr -> new Suggestion(attr.name(), attrDetail(attr)))
            .toList();
    }

    public synchronized List<Suggestion> attributeValueSuggestions(
            Path schema, String element, String attribute, String partial) throws Exception {
        if (attribute == null) return List.of();
        SchemaModel model = loadModel(schema);
        return model.attributesOf(element).stream()
            .filter(attr -> attr.name().equals(attribute))
            .findFirst()
            .map(attr -> filter(attr.enumValues(), partial).stream()
                .map(value -> new Suggestion(value, attr.type()))
                .toList())
            .orElse(List.of());
    }

    /** Suggerimenti per un tag di chiusura: dal più interno al più esterno. */
    public static List<Suggestion> closingSuggestions(List<String> ancestors, String partial) {
        if (ancestors == null) return List.of();
        List<String> reversed = new ArrayList<>(ancestors);
        Collections.reverse(reversed);
        return filter(reversed, partial).stream()
            .map(name -> new Suggestion(name, ""))
            .toList();
    }

    private static List<String> filter(List<String> names, String partial) {
        if (partial == null || partial.isEmpty()) return new ArrayList<>(names);
        String needle = partial.contains(":")
            ? partial.substring(partial.indexOf(':') + 1) : partial;
        return names.stream()
            .filter(name -> name.regionMatches(true, 0, needle, 0, needle.length()))
            .toList();
    }

    private static boolean matches(String name, String partial) {
        return partial == null || partial.isEmpty()
            || name.regionMatches(true, 0, partial, 0, partial.length());
    }

    private static String attrDetail(SchemaModel.AttributeInfo attr) {
        StringBuilder sb = new StringBuilder(attr.type());
        if (!attr.documentation().isBlank()) {
            if (sb.length() > 0) sb.append(" — ");
            sb.append(attr.documentation());
        }
        return sb.toString();
    }

    // ──────────────────────────────────────────────
    // Modello
    // ──────────────────────────────────────────────

    private synchronized SchemaModel loadModel(Path schema) throws Exception {
        Path start = schema.toAbsolutePath().normalize();
        CachedModel cached = CACHE.get(start);
        if (cached != null && stampsCurrent(cached.stamps())) return cached.model();

        SchemaModel model = new SchemaModel();
        Deque<Path> queue = new ArrayDeque<>();
        queue.add(start);
        Set<Path> visited = new LinkedHashSet<>();
        while (!queue.isEmpty()) {
            Path file = queue.removeFirst();
            if (!visited.add(file)) continue;
            Document doc = parseSchema(file);
            model.absorb(doc.getDocumentElement());
            for (String location : schemaLocations(doc.getDocumentElement())) {
                Path resolved = resolveLocation(file, location);
                if (resolved != null && Files.isRegularFile(resolved)) queue.addLast(resolved);
            }
        }
        model.finishIndexing();

        Map<Path, String> stamps = new LinkedHashMap<>();
        for (Path file : visited) stamps.put(file, fileStamp(file));
        CACHE.put(start, new CachedModel(model, Map.copyOf(stamps)));
        return model;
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
        try (InputStream in = Files.newInputStream(xsd)) {
            InputSource source = new InputSource(in);
            source.setSystemId(xsd.toUri().toString());
            return builder.parse(source);
        }
    }

    private static List<String> schemaLocations(Element schemaRoot) {
        List<String> locations = new ArrayList<>();
        for (Element child : childElements(schemaRoot)) {
            String l = local(child);
            if (l.equals("import") || l.equals("include") || l.equals("redefine")) {
                String loc = attr(child, "schemaLocation");
                if (loc != null && !loc.isBlank()) locations.add(loc.trim());
            }
        }
        return locations;
    }

    private static Path resolveLocation(Path current, String location) {
        try {
            URI uri = URI.create(location);
            if (uri.getScheme() != null && !"file".equalsIgnoreCase(uri.getScheme())) return null;
            Path resolved = uri.getScheme() == null
                ? current.getParent().resolve(location)
                : Path.of(uri);
            return resolved.toAbsolutePath().normalize();
        } catch (Exception e) {
            return null;
        }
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

    private static String documentationOf(Element decl) {
        if (decl == null) return "";
        for (Element child : childElements(decl)) {
            if (!local(child).equals("annotation")) continue;
            for (Element grandChild : childElements(child)) {
                if (local(grandChild).equals("documentation")) {
                    String text = grandChild.getTextContent().replaceAll("\\s+", " ").trim();
                    if (!text.isEmpty()) {
                        return text.length() <= 160 ? text : text.substring(0, 157) + "…";
                    }
                }
            }
        }
        // Anche discendente (es. documentazione dentro un complexType inline).
        for (Element descendant : descendants(decl)) {
            if (local(descendant).equals("documentation")) {
                String text = descendant.getTextContent().replaceAll("\\s+", " ").trim();
                if (!text.isBlank()) {
                    return text.length() <= 160 ? text : text.substring(0, 157) + "…";
                }
            }
        }
        return "";
    }

    private static final class SchemaModel {
        final Map<String, Element> globalElements = new LinkedHashMap<>();
        final Map<String, Element> complexTypes = new LinkedHashMap<>();
        final Map<String, Element> simpleTypes = new LinkedHashMap<>();
        final Map<String, Element> groups = new LinkedHashMap<>();
        final Map<String, Element> attributeGroups = new LinkedHashMap<>();
        final Map<String, Element> globalAttributes = new LinkedHashMap<>();
        final List<Element> allElementDecls = new ArrayList<>();

        record AttributeInfo(String name, String type, String documentation,
                             List<String> enumValues) {}

        void absorb(Element schemaRoot) {
            for (Element child : childElements(schemaRoot)) {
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

        void finishIndexing() {
            for (Element complex : complexTypes.values()) {
                collectElementDeclsFromComplex(complex, new HashSet<>(), new HashSet<>(), allElementDecls);
            }
            for (Element global : globalElements.values()) {
                Element complex = complexTypeOf(global);
                if (complex != null) {
                    collectElementDeclsFromComplex(complex, new HashSet<>(), new HashSet<>(), allElementDecls);
                }
            }
        }

        Element findElementDecl(String elementLocalName) {
            if (elementLocalName == null) return null;
            Element global = globalElements.get(elementLocalName);
            if (global != null) return global;
            String local = localPart(elementLocalName);
            global = globalElements.get(local);
            if (global != null) return global;
            for (Element decl : allElementDecls) {
                if (local.equals(tagNameOf(decl))) return decl;
            }
            return null;
        }

        String documentationForElement(Element decl) {
            if (decl == null) return "";
            String doc = documentationOf(decl);
            if (!doc.isBlank()) return doc;
            Element complex = complexTypeOf(decl);
            if (complex != null) {
                doc = documentationOf(complex);
                if (!doc.isBlank()) return doc;
            }
            String type = localPart(attr(decl, "type"));
            Element simple = type == null ? null : simpleTypes.get(type);
            return simple == null ? "" : documentationOf(simple);
        }

        List<String> childElementNames(String parentElement) {
            Element decl = findElementDecl(parentElement);
            if (decl == null) return List.of();
            Element complex = complexTypeOf(decl);
            if (complex == null) return List.of();
            List<Element> decls = new ArrayList<>();
            collectElementDeclsFromComplex(complex, new HashSet<>(), new HashSet<>(), decls);
            LinkedHashSet<String> names = new LinkedHashSet<>();
            for (Element child : decls) {
                String name = tagNameOf(child);
                if (name != null && !name.isBlank()) names.add(name);
            }
            return new ArrayList<>(names);
        }

        List<AttributeInfo> attributesOf(String elementLocalName) {
            Element decl = findElementDecl(elementLocalName);
            if (decl == null) return List.of();
            Element complex = complexTypeOf(decl);
            if (complex == null) return List.of();
            List<AttributeInfo> out = new ArrayList<>();
            LinkedHashSet<String> seen = new LinkedHashSet<>();
            collectAttributes(complex, new HashSet<>(), new HashSet<>(), out, seen);
            return out;
        }

        private Element complexTypeOf(Element elementDecl) {
            Element inline = directChild(elementDecl, "complexType");
            if (inline != null) return inline;
            String type = localPart(attr(elementDecl, "type"));
            return type == null ? null : complexTypes.get(type);
        }

        private void collectElementDeclsFromComplex(Element complex, Set<String> visitedTypes,
                                                    Set<String> visitedGroups, List<Element> out) {
            if (complex == null) return;
            Element chosen = contentModelElement(complex);
            if (chosen != null) {
                String base = localPart(attr(chosen, "base"));
                if (base != null && complexTypes.containsKey(base) && visitedTypes.add(base)) {
                    collectElementDeclsFromComplex(complexTypes.get(base), visitedTypes, visitedGroups, out);
                }
                Element particle = firstParticle(chosen);
                if (particle != null) collectElementDecls(particle, visitedGroups, out);
                return;
            }
            Element particle = firstParticle(complex);
            if (particle != null) collectElementDecls(particle, visitedGroups, out);
        }

        private void collectElementDecls(Element particle, Set<String> visitedGroups, List<Element> out) {
            String l = local(particle);
            if (l.equals("element")) {
                if (!out.contains(particle)) out.add(particle);
            } else if (l.equals("sequence") || l.equals("all") || l.equals("choice")) {
                for (Element child : childElements(particle)) {
                    String cl = local(child);
                    if (cl.equals("element") || cl.equals("group") || cl.equals("sequence")
                            || cl.equals("all") || cl.equals("choice")) {
                        collectElementDecls(child, visitedGroups, out);
                    }
                }
            } else if (l.equals("group")) {
                String ref = localPart(attr(particle, "ref"));
                Element group = ref == null ? null : groups.get(ref);
                if (group != null && visitedGroups.add(ref)) {
                    Element inner = firstParticle(group);
                    if (inner != null) collectElementDecls(inner, visitedGroups, out);
                }
            }
        }

        private void collectAttributes(Element complex, Set<String> visitedTypes,
                                       Set<String> visitedGroups, List<AttributeInfo> out,
                                       Set<String> seen) {
            Element chosen = contentModelElement(complex);
            if (chosen != null) {
                String base = localPart(attr(chosen, "base"));
                if (base != null && complexTypes.containsKey(base) && visitedTypes.add(base)) {
                    collectAttributes(complexTypes.get(base), visitedTypes, visitedGroups, out, seen);
                }
                collectAttributesFromContainer(chosen, visitedGroups, out, seen);
                return;
            }
            collectAttributesFromContainer(complex, visitedGroups, out, seen);
        }

        private void collectAttributesFromContainer(Element container, Set<String> visitedGroups,
                                                    List<AttributeInfo> out, Set<String> seen) {
            for (Element child : childElements(container)) {
                String l = local(child);
                if (l.equals("attribute")) {
                    addAttribute(child, out, seen);
                } else if (l.equals("attributeGroup")) {
                    String ref = localPart(attr(child, "ref"));
                    Element group = ref == null ? null : attributeGroups.get(ref);
                    if (group != null && visitedGroups.add(ref)) {
                        for (Element ga : childElements(group)) {
                            if (local(ga).equals("attribute")) addAttribute(ga, out, seen);
                        }
                    }
                }
            }
        }

        private void addAttribute(Element attrDecl, List<AttributeInfo> out, Set<String> seen) {
            if ("prohibited".equals(attr(attrDecl, "use"))) return;
            Element decl = resolveAttribute(attrDecl);
            String name = attr(decl, "name");
            if (name == null) name = localPart(attr(attrDecl, "ref"));
            if (name == null || !seen.add(name)) return;
            String type = localPart(attr(decl, "type"));
            Element inlineSimple = directChild(decl, "simpleType");
            List<String> values = enumValues(decl, inlineSimple, type, new HashSet<>());
            out.add(new AttributeInfo(name,
                type == null ? "xs:string" : type,
                documentationOf(decl), values));
        }

        private Element resolveAttribute(Element decl) {
            String ref = localPart(attr(decl, "ref"));
            if (ref != null) {
                Element global = globalAttributes.get(ref);
                if (global != null) return global;
            }
            return decl;
        }

        private List<String> enumValues(Element attrDecl, Element inlineSimple, String type,
                                        Set<String> visited) {
            Element simple = inlineSimple;
            if (simple == null && type != null) simple = simpleTypes.get(type);
            if (simple == null) return List.of();
            return enumValuesOfSimple(simple, visited);
        }

        private List<String> enumValuesOfSimple(Element simple, Set<String> visited) {
            LinkedHashSet<String> values = new LinkedHashSet<>();
            for (Element d : descendants(simple)) {
                if (local(d).equals("enumeration")) {
                    String v = attr(d, "value");
                    if (v != null) values.add(v);
                }
            }
            if (!values.isEmpty()) return new ArrayList<>(values);

            Element restriction = firstDescendant(simple, "restriction");
            if (restriction != null) {
                String base = localPart(attr(restriction, "base"));
                if (base != null && simpleTypes.containsKey(base) && visited.add(base)) {
                    values.addAll(enumValuesOfSimple(simpleTypes.get(base), visited));
                }
            }
            Element union = firstDescendant(simple, "union");
            if (union != null) {
                String members = attr(union, "memberTypes");
                if (members != null) {
                    for (String member : members.trim().split("\\s+")) {
                        String localMember = localPart(member);
                        if (localMember != null && simpleTypes.containsKey(localMember)
                                && visited.add("u:" + localMember)) {
                            values.addAll(enumValuesOfSimple(simpleTypes.get(localMember), visited));
                        }
                    }
                }
            }
            return new ArrayList<>(values);
        }

        private Element contentModelElement(Element complex) {
            Element content = directChild(complex, "complexContent");
            if (content != null) {
                Element extension = directChild(content, "extension");
                if (extension != null) return extension;
                return directChild(content, "restriction");
            }
            Element simpleContent = directChild(complex, "simpleContent");
            if (simpleContent != null) {
                Element extension = directChild(simpleContent, "extension");
                if (extension != null) return extension;
                return directChild(simpleContent, "restriction");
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

    private static String tagNameOf(Element decl) {
        String ref = attr(decl, "ref");
        if (ref != null) return localPart(ref);
        String name = attr(decl, "name");
        if (name != null) return name;
        String type = attr(decl, "type");
        return type != null ? localPart(type) : null;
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

    private static Element firstParticle(Element parent) {
        for (Element child : childElements(parent)) {
            String l = local(child);
            if (l.equals("sequence") || l.equals("all") || l.equals("choice") || l.equals("group")) {
                return child;
            }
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
}
