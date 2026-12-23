package it.touchinformatica.xmleditor.service;

import it.touchinformatica.xmleditor.util.I18n;
import it.touchinformatica.xmleditor.util.SecureXmlParsing;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.*;
import java.net.URI;
import java.nio.file.*;
import java.util.*;

/** Snapshot di sola lettura. I riferimenti sono archi, non copie ricorsive dei tipi. */
public final class SchemaExplorer {
    private static final String XSD = XMLConstants.W3C_XML_SCHEMA_NS_URI;
    private record Symbol(String namespace, String kind, String name) {}
    private record Source(Path path, String inheritedNamespace) {}

    public static final class Entry {
        private final String label;
        private final String details;
        private final List<Entry> children = new ArrayList<>();
        private final Map<String, Symbol> references = new LinkedHashMap<>();

        private Entry(String label, String details) {
            this.label = label;
            this.details = details;
        }
        public List<Entry> children() { return Collections.unmodifiableList(children); }
        public String details() { return details; }
        @Override public String toString() { return label; }
    }

    private final Map<Source, Entry> files = new LinkedHashMap<>();
    private final Map<Symbol, Entry> declarations = new HashMap<>();
    private final Map<Entry, Source> dependencies = new IdentityHashMap<>();
    private final Set<String> unavailable = new LinkedHashSet<>();
    private int count;
    private int remaining = 2 * XmlService.MAX_DOM_CHARS;

    public List<Entry> roots() { return List.copyOf(files.values()); }
    public Set<String> unavailable() { return Collections.unmodifiableSet(unavailable); }

    public Map<String, Entry> links(Entry entry) {
        Map<String, Entry> result = new LinkedHashMap<>();
        Entry schema = files.get(dependencies.get(entry));
        if (schema != null) result.put(schema.label, schema);
        entry.references.forEach((name, symbol) -> {
            Entry target = declarations.get(symbol);
            if (target != null) result.put(name, target);
        });
        return result;
    }

    /** Se presente, il testo corrente ha precedenza sul file salvato. */
    public SchemaExplorer(Path main, String buffer) throws Exception {
        var factory = DocumentBuilderFactory.newNSInstance();
        SecureXmlParsing.harden(factory);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        DocumentBuilder parser = factory.newDocumentBuilder();
        parser.setErrorHandler(new org.xml.sax.helpers.DefaultHandler());
        Path path = main.toRealPath();
        if (!Files.isRegularFile(path)) throw new IOException(I18n.t("explorer.invalid"));
        var queue = new ArrayDeque<Source>();
        var first = new Source(path, "");
        queue.add(first);
        Set<Source> seen = new HashSet<>();
        while (!queue.isEmpty()) {
            Source source = queue.remove();
            if (!seen.add(source)) continue;
            if (seen.size() > 50) throw limit();
            Element root;
            try {
                if (source.equals(first) && buffer != null) {
                    if (buffer.length() > XmlService.MAX_DOM_CHARS) throw limit();
                    remaining -= buffer.length();
                    root = parser.parse(new InputSource(new StringReader(buffer))).getDocumentElement();
                } else {
                    int max = Math.min(remaining, XmlService.MAX_DOM_CHARS);
                    try (var in = Files.newInputStream(source.path())) {
                        byte[] bytes = in.readNBytes(max + 1);
                        if (bytes.length > max) throw limit();
                        remaining -= bytes.length;
                        root = parser.parse(new ByteArrayInputStream(bytes)).getDocumentElement();
                    }
                }
                if (!XSD.equals(root.getNamespaceURI()) || !"schema".equals(root.getLocalName()))
                    throw new IOException(I18n.t("explorer.invalid"));
            } catch (IOException | org.xml.sax.SAXException ex) {
                if (source.equals(first)) throw ex;
                unavailable.add(source.path().getFileName() + ": " + ex.getMessage());
                continue;
            }
            String ns = root.getAttribute("targetNamespace");
            if (ns.isEmpty()) ns = source.inheritedNamespace();
            if (ns.length() > 2048) throw limit();
            Entry file = build(root, ns, source.path(), 0);
            files.put(source, file);
            int index = 0;
            for (Node node = root.getFirstChild(); node != null; node = node.getNextSibling()) {
                if (!(node instanceof Element e) || !XSD.equals(e.getNamespaceURI())) continue;
                Entry child = file.children.get(index++);
                String kind = e.getLocalName();
                String name = e.getAttribute("name");
                if (!name.isEmpty()) declarations.putIfAbsent(new Symbol(ns, category(kind), name), child);
                if (!Set.of("include", "import", "redefine").contains(kind)) continue;
                String location = e.getAttribute("schemaLocation").strip();
                if (location.isEmpty()) continue;
                try {
                    URI uri = URI.create(location.replace(" ", "%20"));
                    if (uri.isAbsolute() || uri.getRawAuthority() != null || uri.getPath().startsWith("/")
                            || uri.getPath().contains("\\"))
                        throw new IOException();
                    Path candidate = source.path().resolveSibling(uri.getPath()).normalize();
                    if (!candidate.startsWith(path.getParent())) throw new IOException();
                    Path local = candidate.toRealPath();
                    if (!local.startsWith(path.getParent()) || !Files.isRegularFile(local)) throw new IOException();
                    Source target = local.equals(path) ? first : new Source(local, kind.equals("import") ? "" : ns);
                    dependencies.put(child, target);
                    queue.add(target);
                } catch (IOException | IllegalArgumentException ex) {
                    unavailable.add(location);
                }
            }
        }
    }

    private static IOException limit() { return new IOException(I18n.t("explorer.limit")); }

    private static String category(String kind) {
        return switch (kind) {
            case "complexType", "simpleType" -> "type";
            default -> kind;
        };
    }

    private Entry build(Element e, String ns, Path file, int depth) throws IOException {
        if (++count > 30000 || depth > 128) throw limit();
        String kind = e.getLocalName();
        String label = depth == 0 ? file.getFileName().toString() : kind;
        for (String attr : List.of("name", "ref", "value", "schemaLocation", "base"))
            if (e.hasAttribute(attr)) label += "  " + e.getAttribute(attr);
        if (e.hasAttribute("type")) label += " : " + e.getAttribute("type");
        if (e.hasAttribute("minOccurs") || e.hasAttribute("maxOccurs"))
            label += "  [" + (e.hasAttribute("minOccurs") ? e.getAttribute("minOccurs") : "1")
                + ".." + (e.hasAttribute("maxOccurs") ? e.getAttribute("maxOccurs") : "1") + "]";
        StringBuilder text = new StringBuilder(file.getFileName().toString()).append("\n").append(ns)
            .append("\n\nxs:").append(kind).append('\n');
        var attrs = e.getAttributes();
        for (int i = 0; i < attrs.getLength(); i++) {
            Node a = attrs.item(i);
            text.append(a.getNodeName()).append(" = ").append(a.getNodeValue()).append('\n');
        }
        if (kind.equals("documentation")) text.append('\n').append(e.getTextContent().strip());
        Entry entry = new Entry(label, text.toString());
        if (kind.equals("documentation") || kind.equals("appinfo")) return entry;
        for (String attr : List.of("ref", "type", "base", "itemType", "memberTypes", "substitutionGroup")) {
            if (!e.hasAttribute(attr)) continue;
            for (String qname : e.getAttribute(attr).strip().split("\\s+")) {
                int colon = qname.indexOf(':');
                String uri = e.lookupNamespaceURI(colon < 0 ? null : qname.substring(0, colon));
                if (uri == null && colon >= 0) continue;
                if (uri == null) uri = e.getOwnerDocument().getDocumentElement().hasAttribute("targetNamespace") ? "" : ns;
                String targetKind = attr.equals("ref") ? kind : attr.equals("substitutionGroup") ? "element" : "type";
                entry.references.put(attr + " → " + qname, new Symbol(uri, targetKind, qname.substring(colon + 1)));
            }
        }
        for (Node n = e.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element child && XSD.equals(child.getNamespaceURI()))
                entry.children.add(build(child, ns, file, depth + 1));
        }
        return entry;
    }
}
