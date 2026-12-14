package it.touchinformatica.xmleditor.view;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Scansione dei tag per chiusura automatica e selezione della coppia. */
class EditorPaneTest {

    @Test
    @DisplayName("riconosce un tag di apertura non ancora chiuso")
    void detectsIncompleteStartTag() {
        assertEquals("a", EditorPane.incompleteStartTag("<root><a"));
        assertEquals("ns:item", EditorPane.incompleteStartTag("<ns:item id=\"1\""));
        assertNull(EditorPane.incompleteStartTag("</a"));
        assertNull(EditorPane.incompleteStartTag("<a/"));
        assertNull(EditorPane.incompleteStartTag("<!-- comment"));
        assertNull(EditorPane.incompleteStartTag("plain text"));
    }

    @Test
    @DisplayName("trova l’intervallo dell’elemento a partire dal tag di apertura")
    void findsElementRangeFromOpeningTag() {
        String xml = "<r><a>x</a><b/></r>";
        int start = xml.indexOf("<a>");

        int[] range = EditorPane.findElementRange(xml, start);

        assertNotNull(range);
        assertEquals("<a>x</a>", xml.substring(range[0], range[1]));
    }

    @Test
    @DisplayName("trova l’elemento anche con il cursore nel tag di chiusura")
    void findsElementRangeFromClosingTag() {
        String xml = "<r><a>x</a></r>";
        int caret = xml.indexOf("</a>") + 2;

        int[] range = EditorPane.findElementRangeAt(xml, caret);

        assertNotNull(range);
        assertEquals("<a>x</a>", xml.substring(range[0], range[1]));
    }
}
