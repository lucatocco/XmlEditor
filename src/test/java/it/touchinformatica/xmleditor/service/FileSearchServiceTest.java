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
