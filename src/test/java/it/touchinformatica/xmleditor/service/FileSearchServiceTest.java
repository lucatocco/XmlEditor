package it.touchinformatica.xmleditor.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** Ricerca ricorsiva nei file. */
class FileSearchServiceTest {

    private final FileSearchService search = new FileSearchService();

    @Test
    @DisplayName("trova le occorrenze in sottocartelle con riga e colonna")
    void findsOccurrencesRecursively(@TempDir Path dir) throws Exception {
        Path sub = Files.createDirectories(dir.resolve("sub"));
        Files.writeString(sub.resolve("a.xml"), "<r>\n  <Name>Alpha</Name>\n</r>");
        Files.writeString(dir.resolve("b.xml"), "nothing here");

        var matches = search.search(dir, "alpha", false, 10);

        assertEquals(1, matches.size());
        assertEquals("a.xml", matches.get(0).file().getFileName().toString());
        assertEquals(2, matches.get(0).line());
        assertTrue(matches.get(0).column() > 1);
    }

    @Test
    @DisplayName("la ricerca regex rispetta il filtro maiuscole")
    void regexSearchHonoursCase(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("a.xml"), "Alpha alpha ALPHA");

        var sensitive = search.search(dir, "alph+a", true, true, 10, () -> false);
        var insensitive = search.search(dir, "alph+a", false, true, 10, () -> false);

        assertEquals(1, sensitive.size());
        assertEquals(3, insensitive.size());
        assertThrows(java.util.regex.PatternSyntaxException.class,
            () -> search.search(dir, "[", false, true, 10, () -> false));
    }

    @Test
    @DisplayName("replace sostituisce in tutti i file e conta occorrenze e file")
    void replacesInFiles(@TempDir Path dir) throws Exception {
        Path a = Files.writeString(dir.resolve("a.xml"), "alpha beta alpha");
        Path b = Files.writeString(dir.resolve("b.txt"), "ALPHA");

        var result = search.replace(dir, "alpha", "gamma", false, false, () -> false);

        assertEquals(2, result.filesChanged());
        assertEquals(3, result.replacements());
        assertEquals("gamma beta gamma", Files.readString(a));
        assertEquals("gamma", Files.readString(b));
    }

    @Test
    @DisplayName("replace con regex espande i gruppi di sostituzione")
    void replaceWithRegexGroups(@TempDir Path dir) throws Exception {
        Path a = Files.writeString(dir.resolve("a.xml"), "alpha");

        var result = search.replace(dir, "alph(a)", "bet$1", false, true, () -> false);

        assertEquals(1, result.replacements());
        assertEquals("beta", Files.readString(a));
    }

    @Test
    @DisplayName("replace annullato prima della scansione non modifica nulla")
    void cancelledReplaceChangesNothing(@TempDir Path dir) throws Exception {
        Path a = Files.writeString(dir.resolve("a.xml"), "alpha");

        assertThrows(OperationCancelledException.class,
            () -> search.replace(dir, "alpha", "gamma", false, false, () -> true));
        assertEquals("alpha", Files.readString(a));
    }

    @Test
    @DisplayName("un token già annullato interrompe la ricerca")
    void cancellationStopsSearch(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("a.xml"), "hello");

        assertThrows(OperationCancelledException.class,
            () -> search.search(dir, "hello", false, 10, () -> true));
    }

    @Test
    @DisplayName("il limite massimo di risultati viene rispettato")
    void respectsMaxMatches(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("a.xml"), "x x x x x");

        assertEquals(2, search.search(dir, "x", true, 2).size());
    }
}
