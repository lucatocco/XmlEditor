package it.touchinformatica.xmleditor.service;

import org.dhatim.fastexcel.Workbook;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.List;
import java.util.Locale;

/** Esporta la vista in ordine visivo. In XLSX anche codici e formule sono stringhe. */
public final class TableExport {
    private TableExport() {}

    public static void save(Path file, List<String> columns, List<XmlTable.Row> rows) throws IOException {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        Path tmp = Files.createTempFile(file.toAbsolutePath().getParent(), ".xml-grid-", ".tmp");
        try {
            if (name.endsWith(".xlsx")) excel(tmp, columns, rows);
            else if (name.endsWith(".csv")) csv(tmp, columns, rows);
            else throw new IOException("*.xlsx / *.csv");
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(tmp); }
    }

    private static void excel(Path file, List<String> columns, List<XmlTable.Row> rows) throws IOException {
        try (var out = Files.newOutputStream(file); var book = new Workbook(out, "XmlEditor", "1.0")) {
            var sheet = book.newWorksheet("XML");
            sheet.freezePane(0, 1);
            for (int c = 0; c < columns.size(); c++) {
                sheet.width(c, Math.clamp(columns.get(c).length() + 6, 18, 55));
                sheet.inlineString(0, c, columns.get(c));
            }
            sheet.range(0, 0, 0, columns.size() - 1).style().bold().fontColor("FFFFFF").fillColor("006967").set();
            sheet.setAutoFilter(0, 0, rows.size(), columns.size() - 1);
            int r = 0;
            for (var row : rows) {
                r++;
                for (int c = 0; c < columns.size(); c++) {
                    String text = row.value(columns.get(c));
                    if (text.length() > 32767) throw new IOException("Excel: " + columns.get(c) + " > 32767");
                    if (!text.isEmpty()) sheet.inlineString(r, c, text);
                }
                if (r % 1000 == 0) sheet.flush();
            }
        }
    }

    private static void csv(Path file, List<String> columns, List<XmlTable.Row> rows) throws IOException {
        try (var out = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            out.write('\ufeff');
            for (int i = -1; i < rows.size(); i++) {
                for (int j = 0; j < columns.size(); j++) {
                    if (j != 0) out.write(';');
                    String col = columns.get(j);
                    String value = i == -1 ? col : rows.get(i).value(col);
                    String trimmed = value.stripLeading();
                    out.write('"');
                    if (i >= 0 && !trimmed.isEmpty() && "=+-@".indexOf(trimmed.charAt(0)) >= 0
                            && !trimmed.matches("[+-]\\d+([.,]\\d+)?")) out.write('\'');
                    out.write(value.replace("\"", "\"\""));
                    out.write('"');
                }
                out.write("\r\n");
            }
        }
    }
}
