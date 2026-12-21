package it.touchinformatica.xmleditor.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Valutazione XPath con namespace del documento. */
class XPathServiceTest {

    private final XPathService xpath = new XPathService();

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
