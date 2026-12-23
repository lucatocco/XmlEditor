package it.touchinformatica.xmleditor.controller;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.EnumSet;

import static org.junit.jupiter.api.Assertions.*;

/** BOM e salvataggio atomico: le parti di MainController verificabili senza UI. */
class MainControllerTest {

    @Test
    @DisplayName("il BOM decodificato viene tolto dal testo e rimesso al salvataggio")
    void bomIsStrippedAndRestored() {
        assertEquals("<r/>", MainController.stripLeadingBom("\uFEFF<r/>"));
        assertEquals("<r/>", MainController.stripLeadingBom("<r/>"));
        assertEquals("\uFEFF<r/>", MainController.withBomForSave("<r/>", true));
        assertEquals("\uFEFF<r/>", MainController.withBomForSave("\uFEFF<r/>", true),
            "il BOM non va duplicato");
        assertEquals("<r/>", MainController.withBomForSave("<r/>", false));
    }

    @Test
    @DisplayName("il wrapper del frammento viene rimosso e il resto de-indentato")
    void stripsWrapperRoot() {
        String formatted = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
            + "<root>\n    <a>1</a>\n    <b>2</b>\n</root>\n";
        assertEquals("<a>1</a>\n<b>2</b>", MainController.stripWrapperRoot(formatted));

        String mixed = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<root><p>x <b>y</b></p></root>\n";
        assertEquals("<p>x <b>y</b></p>", MainController.stripWrapperRoot(mixed));
    }

    @Test
    @DisplayName("l’indentazione di base si applica solo alle righe dopo la prima")
    void addsBaseIndentAfterFirstLine() {
        assertEquals("a\n  b\n  c", MainController.addBaseIndent("a\nb\nc", "  "));
        assertEquals("a\nb", MainController.addBaseIndent("a\nb", ""));
    }

    @Test
    @DisplayName("estrae l’URL remoto dalla schemaLocation del documento")
    void extractsRemoteSchemaLocation() {
        String paired = "<p:FatturaElettronica xmlns:p=\"http://ivaservizi.agenziaentrate.gov.it/docs/xsd/fatture/v1.2\" "
            + "xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" "
            + "xsi:schemaLocation=\"urn:other https://example.org/other.xsd http://ivaservizi.agenziaentrate.gov.it/docs/xsd/fatture/v1.2 "
            + "https://example.org/schemas/FatturaElettronica.xsd\">";
        assertEquals("https://example.org/schemas/FatturaElettronica.xsd",
            MainController.extractRemoteSchemaLocation(paired));

        String noNs = "<root xmlns:i='http://www.w3.org/2001/XMLSchema-instance' i:noNamespaceSchemaLocation=\"https://example.org/a.xsd\"/>";
        assertEquals("https://example.org/a.xsd",
            MainController.extractRemoteSchemaLocation(noNs));

        assertNull(MainController.extractRemoteSchemaLocation(
            "<root xsi:schemaLocation=\"urn:x local.xsd\"/>"));
        assertNull(MainController.extractRemoteSchemaLocation("<root/>"));
    }

    @Test
    @DisplayName("il salvataggio atomico segue il symlink e conserva i permessi")
    void atomicSavePreservesSymlinkAndPermissions(@TempDir Path dir) throws Exception {
        Path target = Files.writeString(dir.resolve("target.xml"), "old");
        boolean posix = FileSystems.getDefault().supportedFileAttributeViews().contains("posix");
        if (posix) {
            Files.setPosixFilePermissions(target, EnumSet.of(
                PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.GROUP_READ, PosixFilePermission.OTHERS_READ));
        }

        Path link = dir.resolve("link.xml");
        try {
            Files.createSymbolicLink(link, target);
        } catch (Exception e) {
            Assumptions.abort("symlink non supportati su questa piattaforma: " + e.getMessage());
            return;
        }

        MainController.writeAtomically(link, "new content", StandardCharsets.UTF_8);

        assertTrue(Files.isSymbolicLink(link), "il symlink è stato sostituito da un file normale");
        assertEquals("new content", Files.readString(target));
        if (posix) {
            assertEquals(EnumSet.of(
                    PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.GROUP_READ, PosixFilePermission.OTHERS_READ),
                Files.getPosixFilePermissions(target),
                "i permessi del file sono stati azzerati dal salvataggio");
        }
    }
}
