package it.touchinformatica.xmleditor.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** Bozze di recupero: salvataggio, rilettura e cancellazione. */
class DraftStoreTest {

    @Test
    @DisplayName("una bozza si salva, si rilegge con metadati e si cancella")
    void roundTrip(@TempDir Path dir) throws Exception {
        Path draftDir = dir.resolve("drafts");
        Path target = dir.resolve("doc.xml");
        Files.writeString(target, "<r/>");

        DraftStore.save(draftDir, target, "<r>\n  <a>draft</a>\n</r>", "ISO-8859-1", "CRLF", 1234L);

        var draft = DraftStore.load(draftDir, target).orElseThrow();
        assertEquals("<r>\n  <a>draft</a>\n</r>", draft.content());
        assertEquals("ISO-8859-1", draft.encoding());
        assertEquals("CRLF", draft.lineEnding());
        assertEquals(1234L, draft.sourceModifiedMillis());

        DraftStore.delete(draftDir, target);
        assertTrue(DraftStore.load(draftDir, target).isEmpty());
    }
}
