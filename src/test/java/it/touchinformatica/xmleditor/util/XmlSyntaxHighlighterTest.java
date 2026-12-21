package it.touchinformatica.xmleditor.util;

import org.fxmisc.richtext.model.StyleSpan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Evidenziazione dei tag corrispondenti nel syntax highlighting. */
class XmlSyntaxHighlighterTest {

    @Test
    @DisplayName("gli intervalli corrispondenti ricevono la classe xml-matching-tag")
    void matchingRangesGetExtraClass() {
        String xml = "<root><a x=\"1\">text</a></root>";
        int openStart = xml.indexOf("<a");
        int openEnd = xml.indexOf('>', openStart) + 1;
        int closeStart = xml.indexOf("</a>");
        int closeEnd = closeStart + "</a>".length();

        var spans = XmlSyntaxHighlighter.computeHighlighting(xml,
            List.of(new int[]{openStart, openEnd}, new int[]{closeStart, closeEnd}));

        assertEquals(xml.length(), spans.length());
        boolean sawOpen = false;
        boolean sawClose = false;
        int pos = 0;
        for (StyleSpan<java.util.Collection<String>> span : spans) {
            if (span.getStyle().contains(XmlSyntaxHighlighter.MATCHING_TAG_CLASS)) {
                if (pos == openStart) sawOpen = true;
                if (pos == closeStart) sawClose = true;
            }
            pos += span.getLength();
        }
        assertTrue(sawOpen, "tag di apertura non evidenziato");
        assertTrue(sawClose, "tag di chiusura non evidenziato");
    }

    @Test
    @DisplayName("senza intervalli nessun segmento è evidenziato")
    void noRangesNoHighlight() {
        var spans = XmlSyntaxHighlighter.computeHighlighting("<r><a>x</a></r>");
        boolean any = false;
        for (StyleSpan<java.util.Collection<String>> span : spans) {
            any |= span.getStyle().contains(XmlSyntaxHighlighter.MATCHING_TAG_CLASS);
        }
        assertFalse(any);
    }
}
