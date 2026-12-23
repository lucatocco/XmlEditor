package it.touchinformatica.xmleditor.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Valutazione XPath con namespace del documento. */
class XPathServiceTest {

    private final XPathService xpath = new XPathService();

    @Test void xpath31MixedSequencesMapsArraysAndDefaultNamespace() throws Exception {
        var result = xpath.evaluate("<r xmlns='urn:test'><v>2</v></r>",
            "(r/v, map{'key':[11,22]}?key?2, (1 to 3) ! (. * 2), upper-case('abc'))");
        assertEquals("/r/v", result.getFirst().path());
        assertEquals(java.util.List.of("2", "22", "2", "4", "6", "ABC"),
            result.stream().map(XPathService.Result::value).toList());
        assertTrue(xpath.evaluate("<r/>", "()").isEmpty());
    }

    @Test void xpathDoesNotReadFilesOrEnvironment(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        var uri = java.nio.file.Files.writeString(dir.resolve("other.xml"), "<other/>").toUri();
        assertThrows(Exception.class, () -> xpath.evaluate("<r/>", "doc('" + uri + "')"));
        assertThrows(Exception.class, () -> xpath.evaluate("<r/>", "unparsed-text('" + uri + "')"));
        assertTrue(xpath.evaluate("<r/>", "available-environment-variables()").isEmpty());
    }

    @Test
    @DisplayName("trova nodi in un namespace usando il prefisso del documento")
    void findsNamespacedNodes() throws Exception {
        String xml = "<r xmlns:m=\"urn:m\"><m:a>1</m:a><m:a>2</m:a></r>";

        var results = xpath.evaluate(xml, "/r/m:a");

        assertEquals(2, results.size());
        assertEquals("1", results.get(0).value());
        assertEquals("/r/m:a[1]", results.get(0).path());
        assertEquals("2", results.get(1).value());
    }

    @Test
    @DisplayName("restituisce attributi con il loro percorso")
    void returnsAttributes() throws Exception {
        var results = xpath.evaluate("<r><a id=\"42\">x</a></r>", "/r/a/@id");

        assertEquals(1, results.size());
        assertEquals("/r/a/@id", results.get(0).path());
        assertEquals("42", results.get(0).value());
    }

    @Test
    @DisplayName("oltre il limite DOM la valutazione viene rifiutata senza costruire il DOM")
    void rejectsOversizedDocuments() {
        String xml = "<r>" + "x".repeat(XmlService.MAX_DOM_CHARS + 1) + "</r>";

        assertThrows(IllegalArgumentException.class, () -> xpath.evaluate(xml, "/r"));
    }

    @Test
    @DisplayName("le espressioni scalari restituiscono un unico risultato")
    void evaluatesScalars() throws Exception {
        var results = xpath.evaluate("<r><a/><a/></r>", "count(/r/a)");

        assertEquals(1, results.size());
        assertEquals("2", results.get(0).value());
    }
}
