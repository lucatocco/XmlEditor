package it.touchinformatica.xmleditor.service;

import it.touchinformatica.xmleditor.util.SecureXmlParsing;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.StringReader;
import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Pattern;

/** I valori vengono dal DOM; gli intervalli nel sorgente evitano di riserializzare
 * il documento, alterando dichiarazione, spazi, commenti e riferimenti XML. */
public final class XmlTable {
    public record Group(String path, int size) {
        @Override public String toString() { return path + "  (" + size + ")"; }
    }

    public record Row(int number, Map<String, Cell> cells) {
        public String value(String column) {
            Cell cell = cells.get(column);
            return cell == null ? "" : cell.value();
        }

        public boolean matches(String column, String lowerCaseFilter) {
            if (lowerCaseFilter.isEmpty()) return true;
            if (column != null) return value(column).toLowerCase(Locale.ROOT).contains(lowerCaseFilter);
            return cells.values().stream().anyMatch(c -> c.value().toLowerCase(Locale.ROOT).contains(lowerCaseFilter));
        }
    }

    public record Sheet(List<String> columns, List<Row> rows) {}

    private final String xml;
    private final Map<String, List<Element>> elements = new LinkedHashMap<>();
    private final Map<Node, Cell> cells = new IdentityHashMap<>();
    private final TreeMap<Integer, Cell> changes = new TreeMap<>();
    private int cursor;
    private int count;

    public XmlTable(String xml) throws Exception {
        if (xml.length() > XmlService.MAX_DOM_CHARS) throw new IllegalArgumentException("XML > 5 MB");
        this.xml = xml;
        var factory = DocumentBuilderFactory.newNSInstance();
        SecureXmlParsing.harden(factory);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        var parser = factory.newDocumentBuilder();
        parser.setErrorHandler(new org.xml.sax.helpers.DefaultHandler());
        var root = parser.parse(new InputSource(new StringReader(xml))).getDocumentElement();
        index(root, "", 0);
    }

    public List<Group> groups() {
        // A parità di priorità conserva l'ordine del documento.
        return elements.entrySet().stream()
            .filter(e -> e.getValue().size() > 1 || !cells.containsKey(e.getValue().getFirst())
                || e.getValue().getFirst().getParentNode().getNodeType() == Node.DOCUMENT_NODE)
            .map(e -> new Group(e.getKey(), e.getValue().size()))
            .sorted(Comparator.comparingInt(g -> g.size() > 1 ? 0 : 1)).toList();
    }

    public Sheet sheet(Group group) {
        var columns = new LinkedHashSet<String>();
        var rows = new ArrayList<Row>();
        for (var element : elements.get(group.path())) {
            var fields = new LinkedHashMap<String, Cell>();
            flatten(element, "", fields);
            columns.addAll(fields.keySet());
            if (columns.size() > 256) throw new IllegalArgumentException("XML: > 256 " + group.path());
            rows.add(new Row(rows.size() + 1, Collections.unmodifiableMap(fields)));
        }
        return new Sheet(List.copyOf(columns), List.copyOf(rows));
    }

    private void flatten(Element element, String prefix, Map<String, Cell> fields) {
        var attrs = element.getAttributes();
        for (int i = 0; i < attrs.getLength(); i++) {
            Node attr = attrs.item(i);
            if (cells.containsKey(attr)) fields.put(prefix + "@" + attr.getNodeName(), cells.get(attr));
        }
        if (cells.containsKey(element)) {
            fields.put(prefix.isEmpty() ? "#text" : prefix.substring(0, prefix.length() - 1), cells.get(element));
        } else {
            var counts = new HashMap<String, Integer>();
            for (Node node = element.getFirstChild(); node != null; node = node.getNextSibling()) {
                if (!(node instanceof Element child)) continue;
                String name = child.getTagName();
                int ordinal = counts.merge(name, 1, Integer::sum);
                flatten(child, prefix + name + (ordinal == 1 ? "" : "[" + ordinal + "]") + "/", fields);
                if (fields.size() > 256) throw new IllegalArgumentException("XML: > 256 " + element.getTagName());
            }
        }
    }

    private int nextTag() {
        while (true) {
            int i = xml.indexOf('<', cursor);
            if (i < 0) throw new IllegalArgumentException("XML: " + cursor);
            if (xml.startsWith("<!--", i)) cursor = xml.indexOf("-->", i + 4) + 3;
            else if (xml.startsWith("<![CDATA[", i)) cursor = xml.indexOf("]]>", i + 9) + 3;
            else if (xml.startsWith("<?", i)) cursor = xml.indexOf("?>", i + 2) + 2;
            else return i;
        }
    }

    private static final Pattern ATTRIBUTE = Pattern.compile("\\s+([^\\s=/>]+)\\s*=\\s*(['\"])");

    private void index(Element e, String parent, int depth) {
        count += 1 + e.getAttributes().getLength();
        if (depth > 128 || count > 150_000) throw new IllegalArgumentException("XML: depth > 128 / nodes > 150000");
        String name = e.getTagName();
        String path = parent + "/" + name;
        if (path.length() > 2048) throw new IllegalArgumentException("XML: path > 2048");
        elements.computeIfAbsent(path, k -> new ArrayList<>()).add(e);
        int start = nextTag();
        if (!xml.startsWith("<" + name, start)) throw new IllegalArgumentException("XML: " + start);
        cursor = start + name.length() + 1;
        var matcher = ATTRIBUTE.matcher(xml);
        while (matcher.region(cursor, xml.length()).lookingAt()) {
            char quote = matcher.group(2).charAt(0);
            int end = xml.indexOf(quote, matcher.end());
            Node attr = e.getAttributeNode(matcher.group(1));
            if (!XMLConstants.XMLNS_ATTRIBUTE_NS_URI.equals(attr.getNamespaceURI())) {
                Kind kind = quote == '"' ? Kind.DOUBLE_QUOTED : Kind.SINGLE_QUOTED;
                cells.put(attr, new Cell(matcher.end(), end, attr.getNodeValue(), kind, null));
            }
            cursor = end + 1;
        }
        cursor = xml.indexOf('>', cursor) + 1;
        if (xml.charAt(cursor - 2) == '/') {
            cells.put(e, new Cell(cursor - 2, cursor, "", Kind.EMPTY_TAG, name));
            return;
        }
        int content = cursor;
        boolean leaf = true;
        for (Node node = e.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element child) {
                leaf = false;
                index(child, path, depth + 1);
            }
        }
        int close = nextTag();
        if (!xml.startsWith("</" + name, close)) throw new IllegalArgumentException("XML: " + close);
        if (leaf) {
            String raw = xml.substring(content, close);
            boolean cdata = raw.startsWith("<![CDATA[") && raw.indexOf("]]>") == raw.length() - 3;
            Kind kind = cdata ? Kind.CDATA : raw.contains("<") ? Kind.MARKUP : Kind.TEXT;
            cells.put(e, new Cell(content, close, e.getTextContent(), kind, null));
        }
        cursor = xml.indexOf('>', close) + 1;
    }

    private enum Kind { SINGLE_QUOTED, DOUBLE_QUOTED, EMPTY_TAG, CDATA, MARKUP, TEXT }

    public final class Cell {
        private final int start, end;
        private final String original, name;
        private final Kind kind;
        private String value;

        private Cell(int start, int end, String original, Kind kind, String name) {
            this.start = start;
            this.end = end;
            this.original = this.value = original;
            this.kind = kind;
            this.name = name;
        }

        public String value() { return value; }
        public boolean editable() { return kind != Kind.MARKUP && value.length() <= 32767; }
        public boolean changed() { return !original.equals(value); }

        public void set(String next) {
            if (!editable()) throw new IllegalStateException("Read-only");
            if (next.length() > 32767 || next.codePoints().anyMatch(c ->
                    (c < 32 && c != 9 && c != 10 && c != 13) || (c >= 0xd800 && c <= 0xdfff)
                        || c == 0xfffe || c == 0xffff)) throw new IllegalArgumentException("XML: invalid value / > 32767");
            value = next;
            if (changed()) changes.put(start, this);
            else changes.remove(start);
        }

        private String encoded() {
            if (kind == Kind.CDATA) return "<![CDATA[" + value.replace("]]>", "]]]]><![CDATA[>") + "]]>";
            String s = value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\r", "&#13;");
            if (kind == Kind.EMPTY_TAG) return ">" + s + "</" + name + ">";
            if (kind == Kind.TEXT) return s;
            s = s.replace("\n", "&#10;").replace("\t", "&#9;");
            return kind == Kind.DOUBLE_QUOTED ? s.replace("\"", "&quot;") : s.replace("'", "&apos;");
        }
    }

    public int changeCount() { return changes.size(); }

    public String apply() {
        if (changes.isEmpty()) return xml;
        StringBuilder out = new StringBuilder(xml.length());
        int pos = 0;
        for (Cell cell : changes.values()) {
            out.append(xml, pos, cell.start).append(cell.encoded());
            pos = cell.end;
            if (out.length() > XmlService.MAX_DOM_CHARS) throw new IllegalArgumentException("XML > 5 MB");
        }
        out.append(xml, pos, xml.length());
        if (out.length() > XmlService.MAX_DOM_CHARS) throw new IllegalArgumentException("XML > 5 MB");
        return out.toString();
    }

    private static final Pattern NUMBER = Pattern.compile("[+-]?\\d+(?:[.,]\\d+)?");
    public static int compare(String a, String b) {
        boolean x = a.length() <= 64 && NUMBER.matcher(a).matches();
        boolean y = b.length() <= 64 && NUMBER.matcher(b).matches();
        if (x != y) return x ? -1 : 1;
        if (x) return new BigDecimal(a.replace(',', '.')).compareTo(new BigDecimal(b.replace(',', '.')));
        return a.compareToIgnoreCase(b);
    }
}
