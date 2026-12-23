package it.touchinformatica.xmleditor.service;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.printing.PDFPrintable;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.awt.print.PageFormat;
import java.awt.print.Printable;
import java.io.IOException;
import static org.junit.jupiter.api.Assertions.*;

class InvoicePdfTest {
    private static final String XML = """
        <p:FatturaElettronica versione="FPR12"
          xmlns:p="http://ivaservizi.agenziaentrate.gov.it/docs/xsd/fatture/v1.2">
          <FatturaElettronicaHeader>
            <CedentePrestatore><DatiAnagrafici><Anagrafica>
              <Denominazione>Società Èlite</Denominazione>
            </Anagrafica></DatiAnagrafici></CedentePrestatore>
          </FatturaElettronicaHeader>
          %s
        </p:FatturaElettronica>
        """;
    private static final String BODY = """
        <FatturaElettronicaBody>
          <DatiGenerali><DatiGeneraliDocumento>
            <TipoDocumento>TD04</TipoDocumento><Numero>%s</Numero>
            <Data>2026-12-01</Data><Divisa>EUR</Divisa>
            <ImportoTotaleDocumento>12.30</ImportoTotaleDocumento>
          </DatiGeneraliDocumento></DatiGenerali>
          <DatiBeniServizi>%s</DatiBeniServizi>
        </FatturaElettronicaBody>
        """;
    private static final String LINE = """
        <DettaglioLinee><Descrizione>Servizio</Descrizione>
        <PrezzoUnitario>0.123456</PrezzoUnitario></DettaglioLinee>
        """;

    @Test void rendersAndPrintsSamePage() throws Exception {
        try (var pdf = Loader.loadPDF(InvoicePdf.render(XML.formatted(BODY.formatted("A1", LINE))))) {
            var text = new PDFTextStripper().getText(pdf);
            assertTrue(text.contains("Nota di credito"));
            assertTrue(text.contains("Società Èlite"));
            assertTrue(text.contains("0,123456"));
            assertTrue(text.contains("EUR 12,30"));
            assertTrue(new PDFRenderer(pdf).renderImage(0).getHeight() > 800);
            var graphics = new BufferedImage(620, 850, BufferedImage.TYPE_INT_RGB).createGraphics();
            try {
                var printable = new PDFPrintable(pdf);
                assertEquals(Printable.PAGE_EXISTS, printable.print(graphics, new PageFormat(), 0));
                assertEquals(Printable.NO_SUCH_PAGE, printable.print(graphics, new PageFormat(), 1));
            } finally { graphics.dispose(); }
        }
    }

    @Test void paginatesLinesAndKeepsBodiesSeparate() throws Exception {
        String bodies = BODY.formatted("A100", LINE.repeat(95)) + BODY.formatted("B200", LINE);
        try (var pdf = Loader.loadPDF(InvoicePdf.render(XML.formatted(bodies)))) {
            assertTrue(pdf.getNumberOfPages() >= 5);
            var stripper = new PDFTextStripper();
            String text = stripper.getText(pdf);
            assertEquals(96, text.split("Servizio", -1).length - 1);
            stripper.setStartPage(pdf.getNumberOfPages());
            String last = stripper.getText(pdf);
            assertTrue(last.contains("B200"));
            assertFalse(last.contains("A100"));
        }
    }

    @Test void simplifiedInvoiceShowsItsOwnTaxFields() throws Exception {
        String xml = XML.formatted(BODY.formatted("S1",
            "<Descrizione>Ricambio</Descrizione><Importo>5.00</Importo><DatiIVA><Imposta>0.90</Imposta></DatiIVA>"))
            .replace("p:FatturaElettronica", "p:FatturaElettronicaSemplificata")
            .replace("v1.2", "v1.0").replace("FPR12", "FSM10").replace("TD04", "TD07");
        try (var pdf = Loader.loadPDF(InvoicePdf.render(xml))) {
            String text = new PDFTextStripper().getText(pdf);
            assertTrue(text.contains("Ricambio"));
            assertTrue(text.contains("0,90"));
        }
    }

    @Test void rejectsUnrelatedXmlAndDoctype() {
        assertThrows(IOException.class, () -> InvoicePdf.render("<other/>"));
        assertThrows(IOException.class, () -> InvoicePdf.render("<!DOCTYPE a>" + XML.formatted(BODY.formatted("A", LINE))));
    }
}
