package it.touchinformatica.xmleditor.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;

import static org.junit.jupiter.api.Assertions.*;

/** Test della ricerca dello schema XSD per un documento. */
class XsdFolderManagerTest {

    private XsdFolderManager withFolder(Path dir) {
        XsdFolderManager mgr = new XsdFolderManager();
        mgr.setXsdFolder(dir);
        return mgr;
    }

    @Test
    @DisplayName("trova lo schema con lo stesso nome del file XML")
    void findsSchemaByName(@TempDir Path dir) throws Exception {
        Files.createFile(dir.resolve("fattura.xsd"));
        Files.createFile(dir.resolve("altro.xsd"));

        var found = withFolder(dir).findMatchingSchema("fattura.xml");

        assertTrue(found.isPresent());
        assertEquals("fattura.xsd", found.get().getFileName().toString());
    }

    @Test
    @DisplayName("la corrispondenza per nome ignora maiuscole e minuscole")
    void matchesCaseInsensitively(@TempDir Path dir) throws Exception {
        Files.createFile(dir.resolve("Fattura.xsd"));

        assertTrue(withFolder(dir).findMatchingSchema("fattura.xml").isPresent());
    }

    @Test
    @DisplayName("senza corrispondenza non restituisce nulla")
    void returnsEmptyWhenNoMatch(@TempDir Path dir) throws Exception {
        Files.createFile(dir.resolve("altro.xsd"));

        assertTrue(withFolder(dir).findMatchingSchema("fattura.xml").isEmpty());
    }

    @Test
    @DisplayName("elenca solo i file .xsd, in ordine")
    void listsOnlySchemasSorted(@TempDir Path dir) throws Exception {
        Files.createFile(dir.resolve("b.xsd"));
        Files.createFile(dir.resolve("a.xsd"));
        Files.createFile(dir.resolve("lettera.txt"));

        var schemas = withFolder(dir).listAvailableSchemas();

        assertEquals(2, schemas.size());
        assertEquals("a.xsd", schemas.get(0).getFileName().toString());
        assertEquals("b.xsd", schemas.get(1).getFileName().toString());
    }

    @Test
    @DisplayName("una cartella vuota risulta configurata ma senza schemi")
    void emptyFolderIsConfigured(@TempDir Path dir) {
        XsdFolderManager mgr = withFolder(dir);

        assertTrue(mgr.isConfigured());
        assertTrue(mgr.listAvailableSchemas().isEmpty());
    }

    @Test
    @DisplayName("un path che non è una directory viene rifiutato")
    void rejectsNonDirectory(@TempDir Path dir) throws Exception {
        Path file = Files.createFile(dir.resolve("non-una-cartella.xsd"));

        assertThrows(IllegalArgumentException.class, () -> new XsdFolderManager().setXsdFolder(file));
    }

    // ──────────────────────────────────────────────
    // SELEZIONE AUTOMATICA DELLO SCHEMA
    // ──────────────────────────────────────────────

    /** Scrive uno schema con il namespace e l'elemento radice indicati. */
    private void writeSchema(Path dir, String fileName, String targetNamespace, String rootElement)
            throws Exception {
        Files.writeString(dir.resolve(fileName), """
            <?xml version="1.0"?>
            <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema"
                       targetNamespace="%s" xmlns="%s">
              <xs:element name="%s"/>
            </xs:schema>
            """.formatted(targetNamespace, targetNamespace, rootElement));
    }

    @Test
    @DisplayName("indicizza namespace ed elemento radice di ogni schema")
    void indexesNamespaceAndRoot(@TempDir Path dir) throws Exception {
        writeSchema(dir, "Pagamenti.00.04.00.xsd", "urn:test:Pagamenti.00.04.00", "Pagamenti");

        var index = withFolder(dir).index();

        assertEquals(1, index.size());
        assertEquals("urn:test:Pagamenti.00.04.00", index.get(0).targetNamespace());
        assertTrue(index.get(0).rootElements().contains("Pagamenti"));
    }

    @Test
    @DisplayName("trova lo schema dal namespace del documento, anche se il file XML ha tutt'altro nome")
    void findsSchemaByNamespace(@TempDir Path dir) throws Exception {
        writeSchema(dir, "Pagamenti.00.04.00.xsd", "urn:test:Pagamenti.00.04.00", "Pagamenti");
        writeSchema(dir, "Incassi.00.04.00.xsd",   "urn:test:Incassi.00.04.00",   "Incassi");

        var root  = new XsdFolderManager.DocumentRoot("Pagamenti", "urn:test:Pagamenti.00.04.00");
        var match = withFolder(dir).findSchemaFor(root, "disposizione_20260910.xml", null);

        assertTrue(match.isPresent());
        assertEquals("Pagamenti.00.04.00.xsd", match.get().path().getFileName().toString());
        assertEquals(XsdFolderManager.MatchKind.NAMESPACE, match.get().kind());
    }

    @Test
    @DisplayName("il namespace distingue due versioni dello stesso tracciato")
    void namespaceDiscriminatesVersions(@TempDir Path dir) throws Exception {
        writeSchema(dir, "Pagamenti.00.04.00.xsd", "urn:test:Pagamenti.00.04.00", "Pagamenti");
        writeSchema(dir, "Pagamenti.00.04.01.xsd", "urn:test:Pagamenti.00.04.01", "Pagamenti");

        var root  = new XsdFolderManager.DocumentRoot("Pagamenti", "urn:test:Pagamenti.00.04.00");
        var match = withFolder(dir).findSchemaFor(root, null, null);

        assertEquals("Pagamenti.00.04.00.xsd", match.orElseThrow().path().getFileName().toString());
    }

    @Test
    @DisplayName("senza namespace ripiega sull'elemento radice")
    void fallsBackToRootElement(@TempDir Path dir) throws Exception {
        writeSchema(dir, "Pagamenti.00.04.00.xsd", "urn:test:Pagamenti.00.04.00", "Pagamenti");

        var root  = new XsdFolderManager.DocumentRoot("Pagamenti", null);
        var match = withFolder(dir).findSchemaFor(root, null, null);

        assertTrue(match.isPresent());
        assertEquals(XsdFolderManager.MatchKind.ROOT_ELEMENT, match.get().kind());
    }

    @Test
    @DisplayName("tra più versioni dichiaranti la radice vince la più recente (10 dopo 9)")
    void rootElementChoosesHighestVersion(@TempDir Path dir) throws Exception {
        writeSchema(dir, "Pagamenti9.xsd", "urn:test:Pagamenti9", "Pagamenti");
        writeSchema(dir, "Pagamenti10.xsd", "urn:test:Pagamenti10", "Pagamenti");

        var root = new XsdFolderManager.DocumentRoot("Pagamenti", null);
        var match = withFolder(dir).findSchemaFor(root, null, null);

        assertEquals("Pagamenti10.xsd", match.orElseThrow().path().getFileName().toString());
    }

    @Test
    @DisplayName("modificare uno schema senza rinominarlo invalida l'indice")
    void indexDetectsContentChangeAtSamePath(@TempDir Path dir) throws Exception {
        writeSchema(dir, "Buono.xsd", "urn:test:VecchioNamespace", "Buono");
        XsdFolderManager mgr = withFolder(dir);
        assertEquals("urn:test:VecchioNamespace", mgr.index().get(0).targetNamespace());

        writeSchema(dir, "Buono.xsd", "urn:altro:NuovoNamespace", "Buono");
        Files.setLastModifiedTime(dir.resolve("Buono.xsd"),
            FileTime.fromMillis(System.currentTimeMillis() + 60_000));

        assertEquals("urn:altro:NuovoNamespace", mgr.index().get(0).targetNamespace());
    }

    @Test
    @DisplayName("una sottocartella illeggibile non fa esplodere l'elenco degli schemi")
    void unreadableSubdirectoryIsSkipped(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("a.xsd"), "<x/>");
        Path blocked = Files.createDirectories(dir.resolve("blocked"));
        Files.writeString(blocked.resolve("b.xsd"), "<x/>");
        blocked.toFile().setReadable(false, false);
        blocked.toFile().setExecutable(false, false);
        try {
            var schemas = assertDoesNotThrow(() -> withFolder(dir).listAvailableSchemas());
            assertTrue(schemas.stream().anyMatch(p -> p.getFileName().toString().equals("a.xsd")),
                "a.xsd doveva restare elencato");
        } finally {
            blocked.toFile().setReadable(true, false);
            blocked.toFile().setExecutable(true, false);
        }
    }

    @Test
    @DisplayName("schemaLocation ha la precedenza sul namespace")
    void schemaLocationWins(@TempDir Path dir) throws Exception {
        writeSchema(dir, "Pagamenti.00.04.00.xsd", "urn:test:Pagamenti.00.04.00", "Pagamenti");
        writeSchema(dir, "Esplicito.xsd",          "urn:test:Altro",              "Pagamenti");

        var root  = new XsdFolderManager.DocumentRoot("Pagamenti", "urn:test:Pagamenti.00.04.00");
        var match = withFolder(dir).findSchemaFor(root, null, "Esplicito.xsd");

        assertEquals("Esplicito.xsd", match.orElseThrow().path().getFileName().toString());
        assertEquals(XsdFolderManager.MatchKind.SCHEMA_LOCATION, match.get().kind());
    }

    @Test
    @DisplayName("senza corrispondenze non sceglie nulla, invece di indovinare")
    void noMatchReturnsEmpty(@TempDir Path dir) throws Exception {
        writeSchema(dir, "Pagamenti.00.04.00.xsd", "urn:test:Pagamenti.00.04.00", "Pagamenti");

        var root = new XsdFolderManager.DocumentRoot("Sconosciuto", "urn:test:Sconosciuto");

        assertTrue(withFolder(dir).findSchemaFor(root, "ignoto.xml", null).isEmpty());
    }

    @Test
    @DisplayName("uno schema illeggibile non fa fallire l'indicizzazione degli altri")
    void brokenSchemaDoesNotBreakIndex(@TempDir Path dir) throws Exception {
        writeSchema(dir, "Buono.xsd", "urn:test:Buono", "Buono");
        Files.writeString(dir.resolve("Rotto.xsd"), "<xs:schema><non chiuso>");

        var mgr = withFolder(dir);

        assertEquals(2, mgr.index().size());
        var root = new XsdFolderManager.DocumentRoot("Buono", "urn:test:Buono");
        assertTrue(mgr.findSchemaFor(root, null, null).isPresent());
    }

    @Test
    @DisplayName("senza cartella impostata non cerca nulla")
    void unconfiguredFindsNothing() {
        XsdFolderManager mgr = new XsdFolderManager();
        mgr.clearXsdFolder();

        assertFalse(mgr.isConfigured());
        assertTrue(mgr.findMatchingSchema("fattura.xml").isEmpty());
        assertTrue(mgr.listAvailableSchemas().isEmpty());
        assertTrue(mgr.findSchemaFor(
            new XsdFolderManager.DocumentRoot("qualsiasi", "urn:x"), "a.xml", null).isEmpty());
    }

    // ──────────────────────────────────────────────
    // IMPORTAZIONE NELLA CARTELLA XSD
    // ──────────────────────────────────────────────

    @Test
    @DisplayName("importa uno XSD e gli schemi che importa, conservando i path relativi")
    void importsSchemaAndItsImports(@TempDir Path sourceDir, @TempDir Path targetDir)
            throws Exception {
        Path common = Files.createDirectories(sourceDir.resolve("common"));
        Path sub = Files.createDirectories(sourceDir.resolve("sub"));
        Files.writeString(common.resolve("types.xsd"), """
            <?xml version="1.0"?>
            <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema" targetNamespace="urn:test:types">
              <xs:simpleType name="Codice"><xs:restriction base="xs:string"/></xs:simpleType>
            </xs:schema>
            """);
        Files.writeString(sub.resolve("main.xsd"), """
            <?xml version="1.0"?>
            <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:t="urn:test:types">
              <xs:import schemaLocation="../common/types.xsd" namespace="urn:test:types"/>
              <xs:element name="main" type="xs:string"/>
            </xs:schema>
            """);

        XsdFolderManager mgr = withFolder(targetDir);
        var result = mgr.importSchemaTree(sub.resolve("main.xsd"));

        assertEquals("main.xsd", result.mainSchema().getFileName().toString());
        assertEquals(2, result.copiedFiles());
        assertTrue(result.warnings().isEmpty(), () -> "avvisi inattesi: " + result.warnings());
        assertTrue(Files.isRegularFile(targetDir.resolve("sub/main.xsd")), "main.xsd non copiato");
        assertTrue(Files.isRegularFile(targetDir.resolve("common/types.xsd")), "types.xsd non copiato");
        assertEquals(2, mgr.listAvailableSchemas().size(), "l'elenco non vede le sottocartelle");
        assertEquals("main.xsd", mgr.findMatchingSchema("main.xml").orElseThrow()
            .getFileName().toString(), "ricerca per nome nelle sottocartelle");
    }

    @Test
    @DisplayName("un import remoto non viene copiato e viene segnalato")
    void skipsRemoteImports(@TempDir Path sourceDir, @TempDir Path targetDir) throws Exception {
        Path main = sourceDir.resolve("main.xsd");
        Files.writeString(main, """
            <?xml version="1.0"?>
            <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema">
              <xs:import namespace="urn:x" schemaLocation="https://example.org/x.xsd"/>
              <xs:element name="main" type="xs:string"/>
            </xs:schema>
            """);

        var result = withFolder(targetDir).importSchemaTree(main);

        assertEquals(1, result.copiedFiles());
        assertEquals(1, result.warnings().size());
        assertTrue(result.warnings().get(0).contains("https://example.org/x.xsd"));
    }

    @Test
    @DisplayName("un import file: mancante è un avviso e non blocca il resto della copia")
    void missingFileUriImportWarnsAndContinues(@TempDir Path sourceDir, @TempDir Path targetDir)
            throws Exception {
        String missingUri = sourceDir.resolve("assente.xsd").toUri().toString();
        Path main = sourceDir.resolve("main.xsd");
        Files.writeString(main, """
            <?xml version="1.0"?>
            <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema">
              <xs:import namespace="urn:x" schemaLocation="%s"/>
              <xs:element name="main" type="xs:string"/>
            </xs:schema>
            """.formatted(missingUri));

        var result = withFolder(targetDir).importSchemaTree(main);

        assertEquals(1, result.copiedFiles());
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains(missingUri)),
            () -> "avviso sul file mancante atteso: " + result.warnings());
    }

    @Test
    @DisplayName("se una destinazione è bloccata non viene copiato nulla (niente import a metà)")
    void blockedDestinationLeavesNoPartialCopy(@TempDir Path sourceDir, @TempDir Path targetDir)
            throws Exception {
        Files.writeString(sourceDir.resolve("types.xsd"), """
            <?xml version="1.0"?>
            <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema" targetNamespace="urn:test:types">
              <xs:simpleType name="Codice"><xs:restriction base="xs:string"/></xs:simpleType>
            </xs:schema>
            """);
        Path main = sourceDir.resolve("main.xsd");
        Files.writeString(main, """
            <?xml version="1.0"?>
            <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:t="urn:test:types">
              <xs:include schemaLocation="types.xsd"/>
              <xs:element name="main" type="xs:string"/>
            </xs:schema>
            """);
        Files.createDirectories(targetDir.resolve("types.xsd"));   // blocca la destinazione

        assertThrows(java.io.IOException.class,
            () -> withFolder(targetDir).importSchemaTree(main));
        assertFalse(Files.isRegularFile(targetDir.resolve("main.xsd")),
            "main.xsd non doveva essere copiato se l'import fallisce");
    }
}
