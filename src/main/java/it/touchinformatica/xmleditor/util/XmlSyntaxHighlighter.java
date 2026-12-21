package it.touchinformatica.xmleditor.util;

import javafx.application.Platform;
import org.fxmisc.richtext.CodeArea;
import org.fxmisc.richtext.model.StyleSpans;
import org.fxmisc.richtext.model.StyleSpansBuilder;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Syntax highlighting XML per RichTextFX CodeArea.
 * Riconosce: tag, attributi, valori, commenti, CDATA, dichiarazione XML.
 */
public class XmlSyntaxHighlighter {

    // Gruppi regex ordinati per priorità
    private static final Pattern XML_PATTERN = Pattern.compile(
        "(?<COMMENT><!--[\\s\\S]*?-->)"
        + "|(?<CDATA><!\\[CDATA\\[[\\s\\S]*?\\]\\]>)"
        + "|(?<XMLDECL><\\?[^?]*\\?>)"
        + "|(?<TAG></?[\\w:\\-]+)"
        + "|(?<ATTRNAME>[\\w:\\-]+)(?=\\s*=)"
        + "|=\\s*(?<ATTRVALUE>\"[^\"]*\"|'[^']*')"
        + "|(?<CLOSETAG>/?\\s*>)"
    );

    /** Classe CSS aggiunta ai tag di apertura/chiusura dell’elemento corrente. */
    public static final String MATCHING_TAG_CLASS = "xml-matching-tag";

    private record Segment(int start, int end, Collection<String> styles) {}

    /**
     * Calcola gli StyleSpans per il testo XML dato.
     * Da chiamare in un thread e applicare con Platform.runLater().
     */
    public static StyleSpans<Collection<String>> computeHighlighting(String text) {
        return computeHighlighting(text, List.of());
    }

    public static StyleSpans<Collection<String>> computeHighlighting(
            String text, int highlightStart, int highlightEnd) {
        return computeHighlighting(text, highlightStart >= 0 && highlightEnd > highlightStart
            ? List.of(new int[]{highlightStart, highlightEnd}) : List.of());
    }

    /**
     * Come sopra, ma gli intervalli in `highlightRanges` ricevono anche la
     * classe `xml-matching-tag` sommata allo stile sintattico esistente.
     */
    public static StyleSpans<Collection<String>> computeHighlighting(
            String text, List<int[]> highlightRanges) {
        List<int[]> ranges = new ArrayList<>();
        if (highlightRanges != null) {
            for (int[] range : highlightRanges) {
                if (range == null || range.length < 2) continue;
                int from = Math.max(0, Math.min(range[0], text.length()));
                int to = Math.max(from, Math.min(range[1], text.length()));
                if (to > from) ranges.add(new int[]{from, to});
            }
        }

        List<Segment> segments = new ArrayList<>();
        Matcher matcher = XML_PATTERN.matcher(text);
        int lastEnd = 0;
        while (matcher.find()) {
            String styleClass = getStyleClass(matcher);
            int styleStart = matcher.start();
            int styleEnd = matcher.end();
            if (matcher.group("ATTRVALUE") != null) {
                styleStart = matcher.start("ATTRVALUE");
            }
            addSegment(segments, lastEnd, styleStart, Collections.emptyList());
            addSegment(segments, styleStart, styleEnd, Collections.singleton(styleClass));
            lastEnd = matcher.end();
        }
        addSegment(segments, lastEnd, text.length(), Collections.emptyList());

        StyleSpansBuilder<Collection<String>> spansBuilder = new StyleSpansBuilder<>();
        for (Segment segment : segments) {
            List<Integer> cuts = new ArrayList<>();
            cuts.add(segment.start());
            cuts.add(segment.end());
            for (int[] range : ranges) {
                if (range[0] > segment.start() && range[0] < segment.end()) cuts.add(range[0]);
                if (range[1] > segment.start() && range[1] < segment.end()) cuts.add(range[1]);
            }
            cuts.sort(null);
            for (int i = 0; i + 1 < cuts.size(); i++) {
                int from = cuts.get(i);
                int to = cuts.get(i + 1);
                if (to <= from) continue;
                Collection<String> styles = segment.styles();
                boolean highlighted = ranges.stream().anyMatch(r -> from < r[1] && to > r[0]);
                if (highlighted && !styles.contains(MATCHING_TAG_CLASS)) {
                    List<String> merged = new ArrayList<>(styles);
                    merged.add(MATCHING_TAG_CLASS);
                    styles = merged;
                }
                spansBuilder.add(styles, to - from);
            }
        }
        return spansBuilder.create();
    }

    private static void addSegment(List<Segment> segments, int start, int end,
                                   Collection<String> styles) {
        if (end > start) segments.add(new Segment(start, end, styles));
    }

    private static String getStyleClass(Matcher m) {
        if (m.group("COMMENT")  != null) return "xml-comment";
        if (m.group("CDATA")    != null) return "xml-cdata";
        if (m.group("XMLDECL")  != null) return "xml-decl";
        if (m.group("TAG")      != null) return "xml-tag";
        if (m.group("ATTRNAME") != null) return "xml-attr-name";
        if (m.group("ATTRVALUE")!= null) return "xml-attr-value";
        if (m.group("CLOSETAG") != null) return "xml-tag";
        return "xml-text";
    }

    /** Testo oltre questa dimensione non viene colorato (evita freeze su file enormi). */
    private static final int MAX_HIGHLIGHT_CHARS = 500_000;

    /**
     * Collega il syntax highlighting in tempo reale a una CodeArea.
     * Usa un ScheduledExecutorService per debounce senza dipendenze da org.reactfx.
     *
     * @return da invocare alla chiusura del tab per fermare il thread di supporto,
     *         che altrimenti resterebbe vivo per tutta la sessione
     */
    /** Trova gli intervalli dei tag corrispondenti attorno al caret, per evidenziarli. */
    @FunctionalInterface
    public interface MatchingTagFinder {
        List<int[]> find(String text, int caret);
    }

    public static Runnable bind(CodeArea codeArea) {
        return bind(codeArea, null);
    }

    public static Runnable bind(CodeArea codeArea, MatchingTagFinder matchingTagFinder) {
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "xml-highlighter");
            t.setDaemon(true);
            return t;
        });
        AtomicReference<ScheduledFuture<?>> pending = new AtomicReference<>();
        AtomicLong generation = new AtomicLong();

        Runnable schedule = () -> scheduleHighlighting(
            codeArea, matchingTagFinder, executor, pending, generation);
        codeArea.textProperty().addListener((obs, oldText, newText) -> schedule.run());
        if (matchingTagFinder != null) {
            codeArea.caretPositionProperty().addListener((obs, oldPos, newPos) -> schedule.run());
        }

        return executor::shutdownNow;
    }

    private static void scheduleHighlighting(CodeArea codeArea, MatchingTagFinder finder,
                                             ScheduledExecutorService executor,
                                             AtomicReference<ScheduledFuture<?>> pending,
                                             AtomicLong generation) {
        // Un task già partito non si ferma con cancel(false): il contatore
        // impedisce comunque che risultati vecchi finiscano sul testo nuovo.
        long gen = generation.incrementAndGet();
        ScheduledFuture<?> prev = pending.get();
        if (prev != null) prev.cancel(false);

        String text = codeArea.getText();
        if (text.length() > MAX_HIGHLIGHT_CHARS) return;
        int caret = codeArea.getCaretPosition();
        pending.set(executor.schedule(() -> {
            List<int[]> ranges = finder != null ? finder.find(text, caret) : List.of();
            StyleSpans<Collection<String>> spans = computeHighlighting(text, ranges);
            Platform.runLater(() -> {
                if (gen != generation.get()) return;
                if (!codeArea.getText().equals(text)) return;
                if (codeArea.getLength() > 0) {
                    codeArea.setStyleSpans(0, spans);
                }
            });
        }, 150, TimeUnit.MILLISECONDS));
    }
}
