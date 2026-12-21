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
 * Conversioni tra XML e i formati più usati per integrare sistemi:
 * JSON (attributi con `@`, testo con `#text`, ripetizioni come array),
 * XML da JSON con la stessa convenzione, e CSV con una riga per figlio
 * della radice e colonne per percorso degli elementi foglia.
 */
public final class XmlConversionService {

    // ──────────────────────────────────────────────
    // XML -> JSON
    // ──────────────────────────────────────────────

    public String xmlToJson(String xml) throws Exception {
        Element root = parse(xml).getDocumentElement();
        StringBuilder out = new StringBuilder();
        writeJsonValue(elementToValue(root), out, 0);
        return out.append('\n').toString();
    }

    private Object elementToValue(Element element) {
        List<Element> children = childElements(element);
        String text = directText(element);
        if (children.isEmpty() && !hasAttributes(element)) {
            return text;
        }
        Map<String, Object> map = new LinkedHashMap<>();
        NamedNodeMap attrs = element.getAttributes();
        for (int i = 0; i < attrs.getLength(); i++) {
            Node attr = attrs.item(i);
            map.put("@" + attr.getNodeName(), attr.getNodeValue());
        }
        Map<String, List<Object>> grouped = new LinkedHashMap<>();
        for (Element child : children) {
            grouped.computeIfAbsent(child.getNodeName(), k -> new ArrayList<>())
                .add(elementToValue(child));
        }
        grouped.forEach((name, values) ->
            map.put(name, values.size() == 1 ? values.get(0) : values));
        if (!text.isBlank()) map.put("#text", text);
        return map;
    }

    private void writeJsonValue(Object value, StringBuilder out, int depth) {
        if (value instanceof Map<?, ?> map) {
            if (map.isEmpty()) { out.append("{}"); return; }
            out.append("{\n");
            int i = 0;
            for (Map.Entry<?, ?> e : map.entrySet()) {
                out.append("  ".repeat(depth + 1)).append(jsonString(String.valueOf(e.getKey()))).append(": ");
                writeJsonValue(e.getValue(), out, depth + 1);
                if (++i < map.size()) out.append(',');
                out.append('\n');
            }
            out.append("  ".repeat(depth)).append('}');
        } else if (value instanceof List<?> list) {
            if (list.isEmpty()) { out.append("[]"); return; }
            out.append("[\n");
            for (int i = 0; i < list.size(); i++) {
                out.append("  ".repeat(depth + 1));
                writeJsonValue(list.get(i), out, depth + 1);
                if (i < list.size() - 1) out.append(',');
                out.append('\n');
            }
            out.append("  ".repeat(depth)).append(']');
        } else {
            out.append(jsonString(String.valueOf(value)));
        }
    }

    private static String jsonString(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                default -> {
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
                }
            }
        }
        return sb.append('"').toString();
    }

    // ──────────────────────────────────────────────
    // JSON -> XML
    // ──────────────────────────────────────────────

    public String jsonToXml(String json) {
        Object value = new JsonParser(json).parse();
        String rootTag = "root";
        Object rootValue = value;
        if (value instanceof Map<?, ?> map && map.size() == 1) {
            Map.Entry<?, ?> only = map.entrySet().iterator().next();
            rootTag = validName(String.valueOf(only.getKey()));
            rootValue = only.getValue();
        }
        StringBuilder out = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        writeXmlElement(rootTag, rootValue, out, 0);
        return out.append('\n').toString();
    }

    private void writeXmlElement(String tag, Object value, StringBuilder out, int depth) {
        String indent = "  ".repeat(depth);
        if (value instanceof List<?> list && depth > 0) {
            // Gli array a livello di elemento sono già ripetuti dal chiamante.
            throw new IllegalArgumentException("Unexpected nested array at " + tag);
        }
        StringBuilder attrs = new StringBuilder();
        String text = "";
        List<Map.Entry<String, Object>> children = new ArrayList<>();
        if (value instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> e : map.entrySet()) {
                String key = String.valueOf(e.getKey());
                if (key.startsWith("@")) {
                    attrs.append(' ').append(validName(key.substring(1)))
                        .append("=\"").append(escapeAttr(scalarString(e.getValue()))).append('"');
                } else if (key.equals("#text")) {
                    text = scalarString(e.getValue());
                } else {
                    children.add(Map.entry(validName(key), e.getValue()));
                }
            }
        } else {
            text = scalarString(value);
        }

        if (children.isEmpty()) {
            out.append(indent).append('<').append(tag).append(attrs);
            if (text.isEmpty()) out.append("/>\n");
            else out.append('>').append(escapeText(text)).append("</").append(tag).append(">\n");
            return;
        }

        out.append(indent).append('<').append(tag).append(attrs).append(">\n");
        if (!text.isBlank()) {
            out.append("  ".repeat(depth + 1)).append(escapeText(text.trim())).append('\n');
        }
        for (Map.Entry<String, Object> child : children) {
            if (child.getValue() instanceof List<?> list) {
                for (Object item : list) writeXmlElement(child.getKey(), item, out, depth + 1);
            } else {
                writeXmlElement(child.getKey(), child.getValue(), out, depth + 1);
            }
        }
        out.append(indent).append("</").append(tag).append(">\n");
    }

    private static String scalarString(Object value) {
        if (value == null) return "";
        if (value instanceof JsonNumber number) return number.raw();
        return String.valueOf(value);
    }

    private record JsonNumber(String raw) {}

    /** Parser JSON minimo e rigoroso (oggetti, array, stringhe, numeri, booleani, null). */
    private static final class JsonParser {
        private final String s;
        private int i;

        JsonParser(String s) { this.s = s == null ? "" : s; }

        Object parse() {
            Object value = value();
            ws();
            if (i != s.length()) throw new IllegalArgumentException("Trailing characters at position " + i);
            return value;
        }

        private void ws() {
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
        }

        private Object value() {
            ws();
            if (i >= s.length()) throw new IllegalArgumentException("Unexpected end of JSON");
            char c = s.charAt(i);
            return switch (c) {
                case '{' -> object();
                case '[' -> array();
                case '"' -> string();
                case 't' -> { expect("true"); yield Boolean.TRUE; }
                case 'f' -> { expect("false"); yield Boolean.FALSE; }
                case 'n' -> { expect("null"); yield null; }
                default -> number();
            };
        }

        private Map<String, Object> object() {
            Map<String, Object> map = new LinkedHashMap<>();
            i++; // {
            ws();
            if (i < s.length() && s.charAt(i) == '}') { i++; return map; }
            while (true) {
                ws();
                String key = string();
                ws();
                if (i >= s.length() || s.charAt(i) != ':') throw new IllegalArgumentException("Expected ':' at " + i);
                i++;
                map.put(key, value());
                ws();
                if (i >= s.length()) throw new IllegalArgumentException("Unterminated object");
                char c = s.charAt(i++);
                if (c == '}') return map;
                if (c != ',') throw new IllegalArgumentException("Expected ',' or '}' at " + (i - 1));
            }
        }

        private List<Object> array() {
            List<Object> list = new ArrayList<>();
            i++; // [
            ws();
            if (i < s.length() && s.charAt(i) == ']') { i++; return list; }
            while (true) {
                list.add(value());
                ws();
                if (i >= s.length()) throw new IllegalArgumentException("Unterminated array");
                char c = s.charAt(i++);
                if (c == ']') return list;
                if (c != ',') throw new IllegalArgumentException("Expected ',' or ']' at " + (i - 1));
            }
        }

        private String string() {
            if (i >= s.length() || s.charAt(i) != '"') throw new IllegalArgumentException("Expected string at " + i);
            i++;
            StringBuilder sb = new StringBuilder();
            while (i < s.length()) {
                char c = s.charAt(i++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    if (i >= s.length()) break;
                    char e = s.charAt(i++);
                    switch (e) {
                        case '"' -> sb.append('"');
                        case '\\' -> sb.append('\\');
                        case '/' -> sb.append('/');
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            if (i + 4 > s.length()) throw new IllegalArgumentException("Bad \\u escape");
                            sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                            i += 4;
                        }
                        default -> throw new IllegalArgumentException("Bad escape at " + (i - 1));
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("Unterminated string");
        }

        private JsonNumber number() {
            int start = i;
            if (i < s.length() && s.charAt(i) == '-') i++;
            while (i < s.length() && "0123456789.eE+-".indexOf(s.charAt(i)) >= 0) i++;
            if (start == i) throw new IllegalArgumentException("Invalid JSON value at " + start);
            return new JsonNumber(s.substring(start, i));
        }

        private void expect(String literal) {
            if (!s.startsWith(literal, i)) throw new IllegalArgumentException("Expected " + literal + " at " + i);
            i += literal.length();
        }
    }

    // ──────────────────────────────────────────────
    // XML -> CSV
    // ──────────────────────────────────────────────

    public String xmlToCsv(String xml) throws Exception {
        Element root = parse(xml).getDocumentElement();
        List<Element> rows = childElements(root);
        if (rows.isEmpty()) rows = List.of(root);

        List<Map<String, String>> rowValues = new ArrayList<>();
        LinkedHashSet<String> columns = new LinkedHashSet<>();
        for (Element row : rows) {
            Map<String, String> values = new LinkedHashMap<>();
            collectCsv(row, row.getNodeName(), values, columns);
            rowValues.add(values);
        }

        StringBuilder out = new StringBuilder();
        appendCsvRow(out, new ArrayList<>(columns));
        for (Map<String, String> values : rowValues) {
            List<String> cells = new ArrayList<>();
            for (String column : columns) cells.add(values.getOrDefault(column, ""));
            appendCsvRow(out, cells);
        }
        return out.toString();
    }

    // ──────────────────────────────────────────────
    // CSV -> XML
    // ──────────────────────────────────────────────

    public String csvToXml(String csv) {
        return csvToXml(csv, "root", "row");
    }

    public String csvToXml(String csv, String rootTag, String rowTag) {
        String root = validName(rootTag);
        String row = validName(rowTag);
        List<List<String>> records = parseCsv(csv).stream()
            .filter(r -> !(r.size() == 1 && r.get(0).isBlank()))
            .toList();
        if (records.isEmpty()) throw new IllegalArgumentException("Empty CSV");

        List<String> header = sanitizeHeaders(records.get(0));
        StringBuilder out = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        out.append('<').append(root).append(">\n");
        for (int r = 1; r < records.size(); r++) {
            List<String> record = records.get(r);
            out.append("  <").append(row).append(">\n");
            for (int c = 0; c < header.size(); c++) {
                String value = c < record.size() ? record.get(c) : "";
                appendXmlLeaf(out, header.get(c), value, 2);
            }
            for (int c = header.size(); c < record.size(); c++) {
                appendXmlLeaf(out, "column_" + (c + 1), record.get(c), 2);
            }
            out.append("  </").append(row).append(">\n");
        }
        out.append("</").append(root).append(">\n");
        return out.toString();
    }

    private static void appendXmlLeaf(StringBuilder out, String tag, String value, int depth) {
        String indent = "  ".repeat(depth);
        if (value == null || value.isEmpty()) {
            out.append(indent).append('<').append(tag).append("/>\n");
        } else {
            out.append(indent).append('<').append(tag).append('>')
                .append(escapeText(value))
                .append("</").append(tag).append(">\n");
        }
    }

    private static List<String> sanitizeHeaders(List<String> rawHeader) {
        List<String> names = new ArrayList<>();
        Set<String> used = new LinkedHashSet<>();
        for (int i = 0; i < rawHeader.size(); i++) {
            String base = rawHeader.get(i) == null ? "" : rawHeader.get(i).trim()
                .replaceAll("[^A-Za-z0-9_.\\-]", "_");
            if (base.isEmpty()) base = "column_" + (i + 1);
            char first = base.charAt(0);
            if (!(Character.isLetter(first) || first == '_')) base = "column_" + base;
            String candidate = base;
            int suffix = 2;
            while (!used.add(candidate)) {
                candidate = base + "_" + suffix++;
            }
            names.add(candidate);
        }
        return names;
    }

    /** Parser CSV: virgolette con `""` escapato, virgole e a-capo dentro i campi quotati. */
    private static List<List<String>> parseCsv(String csv) {
        if (csv == null) throw new IllegalArgumentException("Empty CSV");
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean inQuotes = false;
        boolean atFieldStart = true;
        boolean rowStarted = false;
        int n = csv.length();

        for (int i = 0; i < n; i++) {
            char c = csv.charAt(i);
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < n && csv.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        inQuotes = false;
                    }
                } else {
                    field.append(c);
                }
                continue;
            }
            if (c == '"' && atFieldStart) {
                inQuotes = true;
                atFieldStart = false;
                rowStarted = true;
            } else if (c == ',') {
                row.add(field.toString());
                field.setLength(0);
                atFieldStart = true;
                rowStarted = true;
            } else if (c == '\r' || c == '\n') {
                if (c == '\r' && i + 1 < n && csv.charAt(i + 1) == '\n') i++;
                row.add(field.toString());
                field.setLength(0);
                rows.add(row);
                row = new ArrayList<>();
                atFieldStart = true;
                rowStarted = false;
            } else {
                field.append(c);
                atFieldStart = false;
                rowStarted = true;
            }
        }
        if (inQuotes) throw new IllegalArgumentException("Unterminated quoted CSV field");
        if (rowStarted || !row.isEmpty() || field.length() > 0) {
            row.add(field.toString());
            rows.add(row);
        }
        return rows;
    }

    private void collectCsv(Element element, String path, Map<String, String> values, Set<String> columns) {
        NamedNodeMap attrs = element.getAttributes();
        for (int i = 0; i < attrs.getLength(); i++) {
            Node attr = attrs.item(i);
            String column = path + "@" + attr.getNodeName();
            values.put(column, attr.getNodeValue());
            columns.add(column);
        }
        List<Element> children = childElements(element);
        if (children.isEmpty()) {
            values.put(path, directText(element));
            columns.add(path);
            return;
        }
        String text = directText(element);
        if (!text.isBlank()) {
            String column = path + "#text";
            values.put(column, text);
            columns.add(column);
        }
        for (Element child : children) {
            collectCsv(child, path + "/" + child.getNodeName(), values, columns);
        }
    }

    private static void appendCsvRow(StringBuilder out, List<String> cells) {
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) out.append(',');
            out.append(csvCell(cells.get(i) == null ? "" : cells.get(i)));
        }
        out.append('\n');
    }

    private static String csvCell(String cell) {
        if (cell.contains(",") || cell.contains("\"") || cell.contains("\n") || cell.contains("\r")) {
            return '"' + cell.replace("\"", "\"\"") + '"';
        }
        return cell;
    }

    // ──────────────────────────────────────────────
    // Helpers
    // ──────────────────────────────────────────────

    private static Document parse(String xml) throws Exception {
        if (xml.length() > XmlService.MAX_DOM_CHARS) {
            throw new IllegalArgumentException(
                "Document too large for DOM conversion (limit " + XmlService.MAX_DOM_CHARS + " chars)");
        }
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

    private static List<Element> childElements(Element e) {
        List<Element> list = new ArrayList<>();
        NodeList children = e.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element child) list.add(child);
        }
        return list;
    }

    private static boolean hasAttributes(Element e) {
        return e.getAttributes().getLength() > 0;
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
        return sb.toString().trim();
    }

    private static String validName(String name) {
        if (name == null || !name.matches("[A-Za-z_][A-Za-z0-9_.:-]*")) {
            throw new IllegalArgumentException("Invalid XML name: " + name);
        }
        return name;
    }

    private static String escapeText(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static String escapeAttr(String s) {
        return escapeText(s).replace("\"", "&quot;");
    }
}
