package it.touchinformatica.xmleditor.view;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class EditorEditsTest {
    private static String apply(String text, EditorEdits.Edit edit) {
        return text.substring(0, edit.from()) + edit.value() + text.substring(edit.to());
    }

    @Test void blockEndingAtColumnZeroExcludesFollowingLine() {
        String text = "one\na\nb\nlast";
        var moved = EditorEdits.lines(text, 4, 8, 1);
        String result = apply(text, moved);
        assertEquals("one\nlast\na\nb", result);
        assertEquals("a\nb", result.substring(moved.start(), moved.end()));
        assertEquals(text, apply(result, EditorEdits.lines(result, moved.start(), moved.end(), -1)));
        assertEquals("one\na\nb\na\nb\nlast", apply(text, EditorEdits.lines(text, 4, 8, 0)));
    }

    @Test void lastLineAndEmptyLinesPreserveBoundaries() {
        String text = "a\n\nb";
        assertEquals("a\nb\n", apply(text, EditorEdits.lines(text, 2, 2, 1)));
        assertEquals("a\n\nb\nb", apply(text, EditorEdits.lines(text, 4, 4, 0)));
        assertNull(EditorEdits.lines(text, 0, 0, -1));
        assertNull(EditorEdits.lines(text, 4, 4, 1));
    }

    @Test void commentRoundTripPreservesIndentAndRejectsNestedComments() {
        String text = "  <r>\n      <a/>\n  </r>";
        assertEquals(text, EditorEdits.comment(EditorEdits.comment(text)));
        assertEquals("  <a/> ", EditorEdits.comment("  <!--<a/>--> "));
        assertNull(EditorEdits.comment("a--b"));
        assertNull(EditorEdits.comment("a-"));
        assertNull(EditorEdits.comment("<!--a--><!--b-->"));
    }

    @Test void renameIdentifiesExactNestedPairAndIgnoresMarkup() {
        String xml = "<!DOCTYPE a [<!ENTITY x '<a/>'>]><a><!--<a/>--><a id='>'><![CDATA[</a>]]></a></a>";
        var tag = EditorEdits.element(xml, xml.indexOf("id="), false);
        assertEquals(xml.indexOf("<a id"), tag.open());
        assertEquals(xml.indexOf("</a></a>"), tag.close());
        assertEquals(tag, EditorEdits.element(xml, tag.close() + 2, false));
        assertNull(EditorEdits.element(xml, xml.indexOf("<a/>") + 1, false));
        assertNull(EditorEdits.element(xml, xml.indexOf("<!--") + 5, false));
        assertNull(EditorEdits.element("<a><b></a>", 1, false));
        assertEquals(-1, EditorEdits.element("<ns:foo/>", 3, false).close());
        assertTrue(EditorEdits.validName("p:quantità"));
        for (String invalid : new String[]{"", "1a", "a::b", "a b", "a/>"})
            assertFalse(EditorEdits.validName(invalid));
    }

    @Test void foldsMultilineElementAroundInlineContent() {
        String text = "<root>\n  <a>\n    <b/>\n  </a>\n</root>";
        var tag = EditorEdits.element(text, text.indexOf("  <a>"), true);
        assertEquals(text.indexOf("<a>"), tag.open());
        assertEquals(text.indexOf("</a>"), tag.close());
        assertEquals(tag, EditorEdits.element(text, text.indexOf("<b/>"), true));
        assertNull(EditorEdits.element("<root/>", 0, true));
    }
}
