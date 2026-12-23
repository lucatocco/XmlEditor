package it.touchinformatica.xmleditor.service;

import it.touchinformatica.xmleditor.util.XsdFolderManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** Validazione in blocco condivisa tra GUI e CLI. */
class BatchValidationServiceTest {

    private static final String SCHEMA = """
        <?xml version="1.0"?>
        <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema">
          <xs:element name="nota">
            <xs:complexType>
              <xs:sequence>
                <xs:element name="testo" type="xs:string"/>
              </xs:sequence>
            </xs:complexType>
          </xs:element>
        </xs:schema>
        """;

    @Test
    @DisplayName("classifica validi, non validi e senza schema in una cartella")
    void classifiesFolder(@TempDir Path dir) throws Exception {
        Path xsdDir = Files.createDirectories(dir.resolve("xsd"));
        Path docs = Files.createDirectories(dir.resolve("docs"));
        Files.writeString(xsdDir.resolve("nota.xsd"), SCHEMA);
        Files.writeString(docs.resolve("valid.xml"), "<nota><testo>x</testo></nota>");
        Files.writeString(docs.resolve("invalid.xml"), "<nota><altro>x</altro></nota>");
        Files.writeString(docs.resolve("unknown.xml"), "<altro/>");

        XsdFolderManager mgr = new XsdFolderManager();
        mgr.setXsdFolder(xsdDir);
        var results = new BatchValidationService().validateFolder(docs, mgr, () -> false, null);

        Map<String, BatchValidationService.Status> byName = results.stream().collect(
            Collectors.toMap(r -> r.file().getFileName().toString(), BatchValidationService.Result::status));
        assertEquals(BatchValidationService.Status.VALID, byName.get("valid.xml"));
        assertEquals(BatchValidationService.Status.INVALID, byName.get("invalid.xml"));
        assertEquals(BatchValidationService.Status.NO_SCHEMA, byName.get("unknown.xml"));
    }

    @Test
    @DisplayName("il token annullato interrompe la scansione")
    void cancellationStopsBatch(@TempDir Path dir) throws Exception {
        Path xsdDir = Files.createDirectories(dir.resolve("xsd"));
        Files.writeString(xsdDir.resolve("nota.xsd"), SCHEMA);
        Files.writeString(dir.resolve("a.xml"), "<nota><testo>x</testo></nota>");
        XsdFolderManager mgr = new XsdFolderManager();
        mgr.setXsdFolder(xsdDir);

        assertThrows(OperationCancelledException.class,
            () -> new BatchValidationService().validateFolder(dir, mgr, () -> true, null));
    }
}
