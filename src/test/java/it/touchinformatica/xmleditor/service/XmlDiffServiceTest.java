package it.touchinformatica.xmleditor.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Confronto strutturale tra documenti. */
class XmlDiffServiceTest {

    private final XmlDiffService diff = new XmlDiffService();

    @Test
    @DisplayName("indentazione e ordine degli attributi non producono differenze")
    void ignoresFormattingAndAttributeOrder() throws Exception {
        String left = "<r a=\"1\" b=\"2\"><c>x</c></r>";
        String right = "<r b=\"2\" a=\"1\">\n  <c>x</c>\n</r>";

        assertTrue(diff.compare(left, right).isEmpty());
    }

    @Test
    @DisplayName("riporta testi, attributi ed elementi aggiunti/rimossi")
    void reportsChanges() throws Exception {
        String left = "<r><a>v1</a><gone>x</gone></r>";
        String right = "<r x=\"9\"><a>v2</a><new>y</new></r>";

        var entries = diff.compare(left, right);

        assertTrue(entries.stream().anyMatch(e -> e.kind() == XmlDiffService.Kind.ATTRIBUTE_CHANGED
            && e.path().equals("/r/@x")), () -> entries.toString());
        assertTrue(entries.stream().anyMatch(e -> e.kind() == XmlDiffService.Kind.TEXT_CHANGED
            && e.path().equals("/r/a")), () -> entries.toString());
        assertTrue(entries.stream().anyMatch(e -> e.kind() == XmlDiffService.Kind.REMOVED
            && e.path().equals("/r/gone")), () -> entries.toString());
        assertTrue(entries.stream().anyMatch(e -> e.kind() == XmlDiffService.Kind.ADDED
            && e.path().equals("/r/new")), () -> entries.toString());
        assertTrue(entries.stream().anyMatch(e -> e.kind() == XmlDiffService.Kind.TEXT_CHANGED
            && "v1".equals(e.leftValue()) && "v2".equals(e.rightValue())), () -> entries.toString());
        assertTrue(entries.stream().anyMatch(e -> e.kind() == XmlDiffService.Kind.ATTRIBUTE_CHANGED
            && e.leftValue() == null && "9".equals(e.rightValue())), () -> entries.toString());
    }

    @Test
    @DisplayName("gli elementi ripetuti sono abbinati per posizione")
    void matchesRepeatedElementsByPosition() throws Exception {
        String left = "<r><i>1</i><i>2</i></r>";
        String right = "<r><i>1</i><i>3</i></r>";

        var entries = diff.compare(left, right);

        assertEquals(1, entries.size());
        assertEquals("/r/i[2]", entries.get(0).path());
        assertEquals(XmlDiffService.Kind.TEXT_CHANGED, entries.get(0).kind());
    }
}
