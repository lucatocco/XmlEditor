package it.touchinformatica.xmleditor.service;

import it.touchinformatica.xmleditor.util.SecureXmlParsing;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;

import javax.xml.parsers.DocumentBuilderFactory;
import java.awt.Color;
import java.io.*;
import java.math.BigDecimal;
import java.nio.file.*;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Copia di cortesia A4. Gli importi sono quelli dichiarati, senza ricalcoli fiscali. */
public final class InvoicePdf {
    private static final Color INK = new Color(23, 45, 70);
    private static final Color TEAL = new Color(0, 105, 103);
    private static final Color LIGHT = new Color(235, 244, 245);
    private static final Color MUTED = new Color(72, 94, 112);
    private static final int BOTTOM = 775;
    private final PDDocument pdf;
    private final PDType0Font font;
    private PDPageContentStream canvas;
    private String title, reference;
    private int y;

    private InvoicePdf(PDDocument pdf) throws IOException {
        this.pdf = pdf;
        try (var in = PDDocument.class.getResourceAsStream("/org/apache/pdfbox/resources/ttf/LiberationSans-Regular.ttf")) {
            if (in == null) throw new IOException("Missing Liberation Sans");
            font = PDType0Font.load(pdf, in);
        }
    }

    public static byte[] render(String xml) throws IOException {
        if (xml.length() > XmlService.MAX_DOM_CHARS) throw new IOException("XML > 5 MB");
        return render(new InputSource(new StringReader(xml)));
    }

    public static byte[] render(Path path) throws IOException {
        try (var stream = InvoiceService.openXml(path)) {
            byte[] data = stream.readNBytes(XmlService.MAX_DOM_CHARS + 1);
            if (data.length > XmlService.MAX_DOM_CHARS) throw new IOException("XML > 5 MB");
            return render(new InputSource(new ByteArrayInputStream(data)));
        }
    }

    private static byte[] render(InputSource input) throws IOException {
        Element root;
        try {
            var factory = DocumentBuilderFactory.newNSInstance();
            SecureXmlParsing.harden(factory);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            root = factory.newDocumentBuilder().parse(input).getDocumentElement();
        } catch (Exception ex) {
            throw new IOException(ex.getMessage(), ex);
        }
        String version = root.getAttribute("versione");
        if (SchemaCatalog.invoiceSchema(root.getNamespaceURI(), root.getLocalName(), version) == null)
            throw new IOException("FatturaPA: FPR12 / FPA12 / FSM10");
        var bodies = children(root, "FatturaElettronicaBody");
        Element header = child(root, "FatturaElettronicaHeader");
        if (header == null || bodies.isEmpty()) throw new IOException("FatturaPA: Header / Body");
        try (var pdf = new PDDocument()) {
            var layout = new InvoicePdf(pdf);
            try {
                for (Element body : bodies) layout.invoice(header, body, version);
            } finally {
                if (layout.canvas != null) layout.canvas.close();
            }
            var bytes = new ByteArrayOutputStream();
            pdf.save(bytes);
            return bytes.toByteArray();
        }
    }

    public static void save(byte[] pdf, Path path) throws IOException {
        Path temp = Files.createTempFile(path.toAbsolutePath().getParent(), ".invoice-", ".tmp");
        try {
            Files.write(temp, pdf);
            Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temp); }
    }

    private static List<Element> children(Element parent, String tag) {
        var result = new ArrayList<Element>();
        if (parent != null) {
            for (var n = parent.getFirstChild(); n != null; n = n.getNextSibling())
                if (n instanceof Element e && tag.equals(e.getLocalName())) result.add(e);
        }
        return result;
    }

    private static Element child(Element parent, String tag) {
        return children(parent, tag).stream().findFirst().orElse(null);
    }

    private static String value(Element e, String tag) {
        Element node = child(e, tag);
        return node == null ? "" : node.getTextContent().strip().replaceAll("\\s+", " ");
    }

    private static String join(String... parts) {
        return Stream.of(parts).filter(s -> !s.isBlank()).collect(Collectors.joining(" "));
    }

    private static String date(String text) {
        try { return LocalDate.parse(text).format(DateTimeFormatter.ofPattern("dd/MM/yyyy")); }
        catch (java.time.DateTimeException ignored) { return text; }
    }

    private static String amount(Element e, String tag) {
        String raw = value(e, tag);
        if (!raw.matches("[+-]?\\d+(\\.\\d+)?") || raw.length() > 40) return raw;
        var number = new BigDecimal(raw).stripTrailingZeros();
        return number.setScale(Math.max(2, number.scale())).toPlainString().replace('.', ',');
    }

    private static List<String> party(Element party) {
        Element data = child(party, "DatiAnagrafici");
        Element identity = data == null ? child(party, "AltriDatiIdentificativi") : child(data, "Anagrafica");
        if (identity == null) identity = party;
        if (data == null) data = child(party, "IdentificativiFiscali");
        if (data == null) data = party;
        Element vat = child(data, "IdFiscaleIVA");
        Element address = child(party, "Sede");
        if (address == null) address = child(identity, "Sede");
        String cf = value(data, "CodiceFiscale");
        return List.of(join(value(identity, "Denominazione"), value(identity, "Nome"), value(identity, "Cognome")),
            join(value(address, "Indirizzo"), value(address, "NumeroCivico")),
            join(value(address, "CAP"), value(address, "Comune"), value(address, "Provincia"), value(address, "Nazione")),
            vat == null ? "" : "P. IVA " + value(vat, "IdPaese") + value(vat, "IdCodice"),
            cf.isBlank() ? "" : "C.F. " + cf);
    }

    private void invoice(Element header, Element body, String version) throws IOException {
        Element general = child(body, "DatiGenerali");
        Element doc = child(general, "DatiGeneraliDocumento");
        if (doc == null) throw new IOException("FatturaPA: DatiGeneraliDocumento");
        String type = value(doc, "TipoDocumento");
        title = switch (type) {
            case "TD04", "TD08" -> "Nota di credito";
            case "TD05", "TD09" -> "Nota di debito";
            case "TD07" -> "Fattura semplificata";
            case "TD01", "TD24", "TD25" -> "Fattura";
            default -> "Documento";
        };
        String currency = value(doc, "Divisa");
        reference = type + "   /   " + version + "   /   " + currency;
        if (reference.length() > 32 || !reference.matches("[A-Za-z0-9 /]+"))
            throw new IOException("FatturaPA: TipoDocumento / Divisa");
        page();
        row(new int[]{335, 180}, 14, false, "N. " + value(doc, "Numero"), date(value(doc, "Data")));
        row(new int[]{258, 257}, 9, true, "CEDENTE / PRESTATORE", "CESSIONARIO / COMMITTENTE");
        var from = party(child(header, "CedentePrestatore"));
        var to = party(child(header, "CessionarioCommittente"));
        for (int i = 0; i < from.size(); i++)
            if (!from.get(i).isBlank() || !to.get(i).isBlank())
                row(new int[]{258, 257}, i == 0 ? 11 : 9, false, from.get(i), to.get(i));
        for (Element reason : children(doc, "Causale"))
            row(new int[]{515}, 9, false, reason.getTextContent());
        for (String tag : List.of("DatiOrdineAcquisto", "DatiContratto", "DatiConvenzione")) {
            for (Element ref : children(general, tag)) {
                String label = switch (tag) {
                    case "DatiOrdineAcquisto" -> "Ordine";
                    case "DatiContratto" -> "Contratto";
                    default -> "Convenzione";
                };
                String cup = value(ref, "CodiceCUP"), cig = value(ref, "CodiceCIG");
                row(new int[]{515}, 9, false, join(label, value(ref, "IdDocumento"), date(value(ref, "Data")),
                    cup.isBlank() ? "" : "CUP " + cup, cig.isBlank() ? "" : "CIG " + cig));
            }
        }
        var goods = children(body, "DatiBeniServizi");
        if ("FSM10".equals(version)) {
            int[] widths = {277, 74, 80, 84};
            row(widths, 9, true, "DESCRIZIONE", "IVA %", "IMPOSTA", "IMPORTO");
            for (var g : goods) {
                Element tax = child(g, "DatiIVA");
                row(widths, 10, false, value(g, "Descrizione"), join(amount(tax, "Aliquota"), value(g, "Natura")),
                    amount(tax, "Imposta"), amount(g, "Importo"));
            }
        } else {
            int[] widths = {30, 190, 65, 87, 60, 83};
            row(widths, 9, true, "N.", "DESCRIZIONE", "Q.TÀ", "UNITARIO", "IVA %", "TOTALE");
            for (Element g : goods) {
                for (Element line : children(g, "DettaglioLinee"))
                    row(widths, 10, false, value(line, "NumeroLinea"), value(line, "Descrizione"),
                        join(value(line, "Quantita").replace('.', ','), value(line, "UnitaMisura")), amount(line, "PrezzoUnitario"),
                        join(amount(line, "AliquotaIVA"), value(line, "Natura")), amount(line, "PrezzoTotale"));
                int[] taxes = {305, 110, 100};
                row(taxes, 9, true, "RIEPILOGO IVA", "IMPONIBILE", "IMPOSTA");
                for (Element tax : children(g, "DatiRiepilogo"))
                    row(taxes, 10, false, join(amount(tax, "AliquotaIVA") + "%", value(tax, "Natura"),
                        value(tax, "RiferimentoNormativo")), amount(tax, "ImponibileImporto"), amount(tax, "Imposta"));
            }
        }
        for (Element r : children(doc, "DatiRitenuta"))
            row(new int[]{360, 155}, 10, false, "Ritenuta " + value(r, "TipoRitenuta"), amount(r, "ImportoRitenuta"));
        String total = amount(doc, "ImportoTotaleDocumento");
        if (!total.isBlank()) row(new int[]{335, 180}, 13, true, "TOTALE DOCUMENTO", join(currency, total));
        for (Element payment : children(body, "DatiPagamento")) {
            int[] widths = {100, 105, 212, 98};
            row(widths, 9, true, "PAGAMENTO", "SCADENZA", "IBAN", "IMPORTO");
            for (Element item : children(payment, "DettaglioPagamento"))
                row(widths, 10, false, value(item, "ModalitaPagamento"), date(value(item, "DataScadenzaPagamento")),
                    value(item, "IBAN"), amount(item, "ImportoPagamento"));
        }
    }

    private void page() throws IOException {
        if (pdf.getNumberOfPages() >= 500) throw new IOException("PDF > 500 pages");
        if (canvas != null) canvas.close();
        PDPage page = new PDPage(PDRectangle.A4);
        pdf.addPage(page);
        canvas = new PDPageContentStream(pdf, page);
        block(40, 35, 515, 4, TEAL);
        text(40, 72, 24, INK, title);
        text(349, 69, 10, TEAL, reference);
        block(40, 790, 515, 1, LIGHT);
        text(40, 807, 9, MUTED, "Copia di cortesia   /   Documento originale in formato elettronico");
        text(506, 807, 9, MUTED, "Pag. " + pdf.getNumberOfPages());
        y = 87;
    }

    private void block(int x, int top, int width, int height, Color color) throws IOException {
        canvas.setNonStrokingColor(color);
        canvas.addRect(x, PDRectangle.A4.getHeight() - top - height, width, height);
        canvas.fill();
    }

    private void text(int x, int top, int size, Color color, String text) throws IOException {
        canvas.beginText();
        canvas.setFont(font, size);
        canvas.setNonStrokingColor(color);
        canvas.newLineAtOffset(x, PDRectangle.A4.getHeight() - top);
        canvas.showText(text);
        canvas.endText();
    }

    private List<String> wrap(String raw, int width, int size) throws IOException {
        if (raw.length() > 16384) throw new IOException("PDF: field too long");
        var lines = new ArrayList<String>();
        var line = new StringBuilder();
        float used = 0;
        for (int cp : raw.strip().replaceAll("\\s+", " ").codePoints().toArray()) {
            String s = Character.toString(cp);
            float w;
            try { w = font.getStringWidth(s); }
            catch (IllegalArgumentException ex) { s = "?"; w = font.getStringWidth(s); }
            w *= size / 1000f;
            if (used + w > width - 12) {
                int split = line.lastIndexOf(" ");
                if (split < 1 || cp == ' ') split = line.length();
                lines.add(line.substring(0, split));
                line = new StringBuilder(line.substring(split).stripLeading());
                used = font.getStringWidth(line.toString()) * size / 1000f;
            }
            if (cp == ' ' && line.isEmpty()) continue;
            line.append(s);
            used += w;
        }
        lines.add(line.toString());
        return lines;
    }

    private int[] tableWidths;
    private String[] tableHead;

    private void continuePage(int[] widths) throws IOException {
        page();
        if (widths == tableWidths) row(widths, 9, true, tableHead);
    }

    private void row(int[] widths, int size, boolean heading, String... values) throws IOException {
        var cells = new ArrayList<List<String>>();
        int lines = 1;
        for (int i = 0; i < values.length; i++) {
            var cell = wrap(values[i], widths[i], size);
            cells.add(cell);
            lines = Math.max(lines, cell.size());
        }
        int step = size + 4;
        if (heading) {
            tableWidths = widths;
            tableHead = values;
            y += 10;
        }
        int required = lines * step + 8 + (heading ? 24 : 0);
        if (y + Math.min(required, BOTTOM - 87) > BOTTOM) {
            if (heading) page();
            else continuePage(widths);
        }
        for (int n = 0; n < lines; n++) {
            if (y + step + 8 > BOTTOM) {
                if (heading) page();
                else continuePage(widths);
            }
            if (heading) block(40, y, 515, step + 8, TEAL);
            int x = 46;
            for (int i = 0; i < cells.size(); i++) {
                var cell = cells.get(i);
                if (n < cell.size()) text(x, y + size + 4, size, heading ? Color.WHITE : INK, cell.get(n));
                x += widths[i];
            }
            y += step;
        }
        y += 8;
        if (!heading) block(40, y - 1, 515, 1, LIGHT);
    }
}
