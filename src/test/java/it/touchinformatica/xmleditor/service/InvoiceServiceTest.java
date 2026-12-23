package it.touchinformatica.xmleditor.service;

import org.bouncycastle.cms.CMSProcessableByteArray;
import org.bouncycastle.cms.CMSSignedDataGenerator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Base64;
import static org.junit.jupiter.api.Assertions.*;

class InvoiceServiceTest {
    private static final String XML = """
        <p:FatturaElettronica versione="FPR12"
          xmlns:p="http://ivaservizi.agenziaentrate.gov.it/docs/xsd/fatture/v1.2">
          <FatturaElettronicaBody><Allegati>
            <NomeAttachment>../test.txt</NomeAttachment>
            <Attachment>YQ==
            </Attachment>
          </Allegati></FatturaElettronicaBody>
        </p:FatturaElettronica>
        """;

    @Test void catalogDistinguishesFormats() {
        assertTrue(SchemaCatalog.lookup(XML).endsWith("Schema_VFPR12_v1.2.4.xsd"));
        assertTrue(SchemaCatalog.lookup(XML.replace("FPR12", "FPA12")).endsWith("Schema_VFPA12_v1.2.4.xsd"));
        assertTrue(SchemaCatalog.lookup(XML.replace("FPR12", "FSM10").replace("v1.2", "v1.0")
            .replace("p:FatturaElettronica", "p:FatturaElettronicaSemplificata")).endsWith("Schema_VFSM10_v1.0.3.xsd"));
        assertNull(SchemaCatalog.lookup(XML.replace("FPR12", "FPR99")));
        assertNull(SchemaCatalog.lookup(XML.replace("v1.2", "v1.3")));
    }

    @Test void extractsBinaryAndTextCmsWithoutChangingEnvelope(@TempDir Path dir) throws Exception {
        byte[] xml = XML.getBytes(StandardCharsets.UTF_8);
        byte[] cms = new CMSSignedDataGenerator().generate(new CMSProcessableByteArray(xml), true).getEncoded();
        Path file = dir.resolve("fattura.xml.P7M");
        for (byte[] contents : new byte[][] {cms, Base64.getMimeEncoder().encode(cms)}) {
            Files.write(file, contents);
            assertArrayEquals(xml, InvoiceService.extractXml(file));
            assertEquals(SchemaCatalog.lookup(XML), InvoiceService.officialSchema(file));
            assertArrayEquals(contents, Files.readAllBytes(file));
        }
        Files.writeString(file, "bad data");
        assertThrows(IOException.class, () -> InvoiceService.extractXml(file));
    }

    @Test void attachmentIsDecodedAndConfined() throws Exception {
        var files = InvoiceService.attachments(XML);
        assertEquals(1, files.size());
        assertFalse(files.getFirst().name().contains("/"));
        assertArrayEquals(new byte[]{97}, files.getFirst().bytes());
        assertThrows(IOException.class, () -> InvoiceService.attachments(XML.replace("YQ==", "!!")));
    }
}
