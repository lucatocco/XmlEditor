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
    @DisplayName("il breadcrumb segue gli elementi aperti attorno al cursore")
    void breadcrumbFollowsCaret() {
        String xml = "<root><a><b>text</b></a></root>";

        var inText = EditorPane.breadcrumbAt(xml, xml.indexOf("text"));
        assertEquals(java.util.List.of("root", "a", "b"),
            inText.stream().map(EditorPane.BreadcrumbSegment::name).toList());
        assertEquals(xml.indexOf("<b>"), inText.get(2).offset());

        var inClose = EditorPane.breadcrumbAt(xml, xml.indexOf("</b>") + 2);
        assertEquals("b", inClose.get(inClose.size() - 1).name());

        var afterA = EditorPane.breadcrumbAt(xml, xml.indexOf("</root>"));
        assertEquals(java.util.List.of("root"),
            afterA.stream().map(EditorPane.BreadcrumbSegment::name).toList());
    }

    @Test
    @DisplayName("gli intervalli corrispondenti sono solo i due tag, non il contenuto")
    void matchingTagRangesAreTheTwoTags() {
        String xml = "<root><a x=\"1\">text</a></root>";

        var ranges = EditorPane.findMatchingTagRanges(xml, xml.indexOf("text"));

        assertEquals(2, ranges.size());
        assertEquals("<a x=\"1\">", xml.substring(ranges.get(0)[0], ranges.get(0)[1]));
        assertEquals("</a>", xml.substring(ranges.get(1)[0], ranges.get(1)[1]));
    }

    @Test
    @DisplayName("il contesto riconosce figlio, attributo, valore e chiusura")
    void completionContexts() {
        String child = "<root><fa";
        var childCtx = EditorPane.completionContextAt(child, child.length(), false);
        assertEquals(EditorPane.CompletionKind.CHILD_ELEMENT, childCtx.kind());
        assertEquals("fa", childCtx.partial());
        assertEquals("root", childCtx.currentElement());
        assertEquals(child.indexOf("fa"), childCtx.replaceStart());

        String attr = "<root><item st";
        var attrCtx = EditorPane.completionContextAt(attr, attr.length(), false);
        assertEquals(EditorPane.CompletionKind.ATTRIBUTE_NAME, attrCtx.kind());
        assertEquals("st", attrCtx.partial());
        assertEquals("item", attrCtx.currentElement());

        String value = "<root><item status=\"sh";
        var valueCtx = EditorPane.completionContextAt(value, value.length(), false);
        assertEquals(EditorPane.CompletionKind.ATTRIBUTE_VALUE, valueCtx.kind());
        assertEquals("sh", valueCtx.partial());
        assertEquals("status", valueCtx.currentAttribute());

        String closing = "<root></ro";
        var closeCtx = EditorPane.completionContextAt(closing, closing.length(), false);
        assertEquals(EditorPane.CompletionKind.CLOSING_TAG, closeCtx.kind());
        assertEquals("ro", closeCtx.partial());
    }

    @Test
    @DisplayName("nel testo normale il contesto automatico è NONE, quello manuale è figlio")
    void contentContextOnlyWhenManual() {
        String xml = "<root>hello";
        assertEquals(EditorPane.CompletionKind.NONE,
            EditorPane.completionContextAt(xml, xml.length(), false).kind());
        assertEquals(EditorPane.CompletionKind.CHILD_ELEMENT,
            EditorPane.completionContextAt(xml, xml.length(), true).kind());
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

    @Test
    @DisplayName("le righe lunghissime vengono spezzate tra tag in contenuto element-only")
    void splitsLongLinesBetweenTags() {
        StringBuilder sb = new StringBuilder("<root>");
        for (int i = 0; i < 2000; i++) sb.append("<item>value ").append(i).append("</item>");
        sb.append("</root>");
        String xml = sb.toString();

        assertTrue(EditorPane.hasLongLine(xml));
        String split = EditorPane.splitLongLines(xml);

        assertTrue(split.contains("\n"), "nessun a-capo inserito");
        assertEquals(xml, split.replace("\n", ""), "rimuovendo gli a-capo inseriti deve tornare l’originale");
        assertTrue(split.lines().allMatch(l -> l.length() <= EditorPane.LONG_LINE_LIMIT + 64),
            "riga residua troppo lunga: " + split.lines().mapToInt(String::length).max().orElse(0));
    }

    @Test
    @DisplayName("in contenuto misto non inserisce a-capo tra elementi")
    void doesNotSplitMixedContent() {
        String xml = "<p>some text " + "<b>x</b><i>y</i>".repeat(3000) + "</p>";

        String split = EditorPane.splitLongLines(xml);

        assertEquals(xml, split, "un a-capo in contenuto misto altererebbe il testo");
    }

    @Test
    @DisplayName("rileva le righe enormi non spezzabili")
    void detectsHugeLines() {
        String huge = "<root><data>" + "A".repeat(EditorPane.HUGE_LINE_CHARS + 10) + "</data></root>";
        assertTrue(EditorPane.hasHugeLine(huge));
        assertTrue(EditorPane.longestLineLength(huge) > EditorPane.HUGE_LINE_CHARS);

        assertFalse(EditorPane.hasHugeLine("<root><a>1</a>\n<b>2</b></root>"));
        assertEquals(3, EditorPane.longestLineLength("a\nabc\nxy"));
    }

    @Test
    @DisplayName("sotto la soglia il testo resta intatto")
    void leavesShortLinesUntouched() {
        String xml = "<root><a>x</a></root>";
        assertFalse(EditorPane.hasLongLine(xml));
        assertEquals(xml, EditorPane.splitLongLines(xml));
    }
}
