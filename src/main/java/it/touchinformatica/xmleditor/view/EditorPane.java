package it.touchinformatica.xmleditor.view;

import it.touchinformatica.xmleditor.util.XmlSyntaxHighlighter;
import it.touchinformatica.xmleditor.util.I18n;
import javafx.scene.control.TextInputDialog;
import javafx.scene.control.Alert;
import javafx.scene.input.MouseEvent;
import org.fxmisc.richtext.model.TwoDimensional.Bias;
import javafx.application.Platform;
import javafx.geometry.Point2D;
import javafx.scene.input.KeyEvent;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.scene.layout.StackPane;
import org.fxmisc.flowless.VirtualizedScrollPane;
import org.fxmisc.richtext.CodeArea;
import org.fxmisc.richtext.LineNumberFactory;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.Consumer;
import java.util.prefs.Preferences;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pannello editor basato su RichTextFX CodeArea.
 * Funzionalità notepad: undo/redo, cut/copy/paste, selectAll,
 * word wrap, tracking modifiche, encoding property.
 */
public class EditorPane extends StackPane {

    private final CodeArea codeArea;
    private final MultiCursor cursors;
    private final BooleanProperty modified    = new SimpleBooleanProperty(false);
    private final StringProperty encoding     = new SimpleStringProperty("UTF-8");
    private final StringProperty lineEnding   = new SimpleStringProperty("LF");
    private boolean suppressModified = false;
    /** Il file aperto aveva un BOM: resta fuori dal testo, torna al salvataggio. */
    private boolean bom;
    private boolean disposed;
    private boolean mayHaveFolds;
    private Consumer<CompletionContext> completionCallback;
    private final Runnable stopHighlighting;

    private static final Preferences PREFS = Preferences.userNodeForPackage(EditorPane.class);
    private static final String PREF_FONT_SIZE = "font_size";
    private static volatile double sharedFontSize = loadFontSize();
    private double fontSize = sharedFontSize;

    public EditorPane() {
        this.codeArea = new CodeArea();
        cursors = new MultiCursor(codeArea);
        var numbers = LineNumberFactory.get(codeArea);
        codeArea.setParagraphGraphicFactory(line -> {
            var number = numbers.apply(line);
            number.addEventFilter(MouseEvent.MOUSE_CLICKED, e -> {
                if (e.getClickCount() == 2 && e.isStillSincePress()) {
                    toggleFold(line);
                    e.consume();
                }
            });
            return number;
        });
        codeArea.getStyleClass().add("xml-code-area");
        applyFontSize();
        this.stopHighlighting = XmlSyntaxHighlighter.bind(codeArea, EditorPane::findMatchingTagRanges);
        installAutoCloseTags();
        installCompletionTriggers();

        // Traccia modifiche utente
        codeArea.textProperty().addListener((obs, old, val) -> {
            if (!suppressModified) modified.set(true);
        });

        VirtualizedScrollPane<CodeArea> scrollPane = new VirtualizedScrollPane<>(codeArea);
        getChildren().add(scrollPane);
        getStyleClass().add("editor-pane");
    }

    // ── Testo ──────────────────────────────────────

    public String getText() { return codeArea.getText(); }

    /** Imposta testo senza segnare come modificato, resetta undo history */
    public void setText(String text) {
        runOnFx(() -> {
            cursors.clear();
            mayHaveFolds = false;
            suppressModified = true;
            try {
                codeArea.clear();
                codeArea.appendText(text != null ? text : "");
                codeArea.moveTo(0);
                codeArea.requestFollowCaret();
                codeArea.getUndoManager().forgetHistory();
                modified.set(false);
            } finally {
                suppressModified = false;
            }
        });
    }

    /**
     * Sostituisce tutto il testo come se fosse una modifica dell'utente:
     * resta annullabile con Ctrl+Z e marca il documento come modificato.
     * Da usare per le trasformazioni (es. pretty print), non per il caricamento.
     */
    public void replaceText(String text) {
        runOnFx(() -> {
            codeArea.replaceText(text != null ? text : "");
            codeArea.moveTo(0);
            codeArea.requestFollowCaret();
        });
    }

    public void newDocument() { setText(""); encoding.set("UTF-8"); lineEnding.set("LF"); bom = false; }

    // ── Operazioni Modifica ────────────────────────

    public void undo()      { cursors.clear(); codeArea.undo(); }
    public void redo()      { cursors.clear(); codeArea.redo(); }
    public void cut()       { if (!cursors.copy(true)) codeArea.cut(); }
    public void copy()      { if (!cursors.copy(false)) codeArea.copy(); }
    public void paste()     { if (!cursors.paste()) codeArea.paste(); }
    public void selectAll() { codeArea.selectAll(); }
    public int getSelectionStart() { return codeArea.getSelection().getStart(); }
    public int getSelectionEnd() { return codeArea.getSelection().getEnd(); }
    public String getSelectedText() { return codeArea.getSelectedText(); }
    public boolean hasSelection() { return getSelectionEnd() > getSelectionStart(); }

    /** Sostituisce un intervallo e seleziona il testo inserito (operazione annullabile). */
    public void replaceRange(int start, int end, String text) {
        runOnFx(() -> {
            int from = Math.max(0, Math.min(start, codeArea.getLength()));
            int to = Math.max(from, Math.min(end, codeArea.getLength()));
            String value = text != null ? text : "";
            codeArea.replaceText(from, to, value);
            codeArea.selectRange(from, from + value.length());
            codeArea.requestFollowCaret();
        });
    }

    public boolean canUndo(){ return codeArea.getUndoManager().isUndoAvailable(); }
    public boolean canRedo(){ return codeArea.getUndoManager().isRedoAvailable(); }

    public void selectOccurrences() {
        if (!hasSelection()) codeArea.selectWord();
        String selection = getSelectedText();
        if (selection.isEmpty()) return;
        unfoldAll();
        if (!cursors.occurrences(selection)) warn("edit.limit");
    }

    private void warn(String key) {
        Alert alert = new Alert(Alert.AlertType.WARNING, I18n.t(key));
        alert.initOwner(getScene().getWindow());
        alert.setHeaderText(null);
        alert.showAndWait();
    }

    public void editLines(int direction) {
        unfoldAll();
        var edit = EditorEdits.lines(getText(), getSelectionStart(), getSelectionEnd(), direction);
        if (edit == null) return;
        codeArea.replaceText(edit.from(), edit.to(), edit.value());
        codeArea.selectRange(edit.start(), edit.end());
        codeArea.requestFollowCaret();
    }

    public void toggleComment() {
        cursors.clear();
        int start = getSelectionStart(), end = getSelectionEnd();
        String text = getText();
        if (start == end) {
            start = text.lastIndexOf('\n', start - 1) + 1;
            end = EditorEdits.lineEnd(text, end);
        }
        String replacement = EditorEdits.comment(text.substring(start, end));
        if (replacement == null) warn("edit.invalidComment");
        else replaceRange(start, end, replacement);
    }

    public void renameTag() {
        cursors.clear();
        String text = getText();
        var tag = EditorEdits.element(text, codeArea.getCaretPosition(), false);
        if (tag == null) { warn("edit.noTag"); return; }
        var dialog = new TextInputDialog(tag.name());
        dialog.initOwner(getScene().getWindow());
        dialog.setTitle(I18n.t("edit.rename"));
        dialog.setHeaderText("<" + tag.name() + ">");
        dialog.showAndWait().ifPresent(name -> {
            if (name.equals(tag.name()) || !text.equals(getText())) return;
            if (!EditorEdits.validName(name)) { warn("edit.invalidName"); return; }
            var changes = codeArea.createMultiChange();
            if (tag.close() >= 0)
                changes.replaceTextAbsolutely(tag.close() + 2, tag.close() + 2 + tag.name().length(), name);
            changes.replaceTextAbsolutely(tag.open() + 1, tag.open() + 1 + tag.name().length(), name);
            changes.commit();
            codeArea.selectRange(tag.open() + 1, tag.open() + 1 + name.length());
            codeArea.requestFollowCaret();
        });
    }

    public void toggleFold() { toggleFold(codeArea.getCurrentParagraph()); }

    private void toggleFold(int line) {
        cursors.clear();
        if (line + 1 < getLineCount() && codeArea.isFolded(line + 1)) {
            codeArea.unfoldParagraphs(line);
            return;
        }
        int offset = codeArea.getAbsolutePosition(line, 0);
        var tag = EditorEdits.element(getText(), offset, true);
        if (tag == null) return;
        int first = paragraph(tag.open()), last = paragraph(tag.close());
        if (last > first) {
            mayHaveFolds = true;
            codeArea.foldParagraphs(first, last);
        }
    }

    private int paragraph(int offset) {
        return codeArea.offsetToPosition(offset, Bias.Forward).getMajor();
    }

    void reveal(int offset) {
        cursors.clear();
        int line = paragraph(offset);
        while (line > 0 && codeArea.isFolded(line)) {
            int first = line;
            while (first > 0 && codeArea.isFolded(first)) first--;
            if (first == 0 && codeArea.isFolded(0)) break;
            codeArea.unfoldParagraphs(first);
        }
    }

    public void unfoldAll() {
        cursors.clear();
        if (!mayHaveFolds) return;
        int anchor = codeArea.getAnchor(), caret = codeArea.getCaretPosition();
        for (int i = 1; i < getLineCount(); i++)
            while (codeArea.isFolded(i)) codeArea.unfoldParagraphs(i - 1);
        codeArea.selectRange(anchor, caret);
        mayHaveFolds = false;
    }

    // ── Navigazione ────────────────────────────────

    /** Porta il cursore all’offset assoluto indicato e lo segue con la vista. */
    public void goToOffset(int offset) {
        runOnFx(() -> {
            int target = Math.max(0, Math.min(offset, codeArea.getLength()));
            reveal(target);
            codeArea.moveTo(target);
            codeArea.requestFollowCaret();
        });
    }

    public void goToLine(int line) {
        runOnFx(() -> {
            int target = Math.max(0, line - 1);
            if (target < getLineCount()) {
                reveal(codeArea.getAbsolutePosition(target, 0));
                codeArea.moveTo(target, 0);
                codeArea.requestFollowCaret();
            }
        });
    }

    /**
     * Porta il cursore sul tag che termina in (riga, colonna) e lo evidenzia.
     *
     * <p>Il parser SAX indica la fine del tag di apertura; l'inizio si ritrova
     * risalendo al {@code <} precedente, così il click sull'albero seleziona
     * l'intero {@code <elemento attr="…">} invece di fermarsi a inizio riga.</p>
     */
    public void selectTagAt(int line, int column) {
        runOnFx(() -> {
            int paragraph = Math.max(0, line - 1);
            if (paragraph >= getLineCount()) return;

            int col = Math.max(0, Math.min(column - 1, codeArea.getParagraphLength(paragraph)));
            int end = codeArea.getAbsolutePosition(paragraph, col);
            end = Math.max(0, Math.min(end, codeArea.getLength()));

            int start = Math.max(0, tagStartAt(line, column));
            if (start > end) start = end;

            reveal(start);
            codeArea.selectRange(start, end);
            codeArea.requestFollowCaret();
        });
    }

    /** Posizione assoluta dell’inizio del tag che termina in (riga, colonna), o -1. */
    public int tagStartAt(int line, int column) {
        int paragraph = Math.max(0, line - 1);
        if (paragraph >= getLineCount()) return -1;
        int col = Math.max(0, Math.min(column - 1, codeArea.getParagraphLength(paragraph)));
        int end = codeArea.getAbsolutePosition(paragraph, col);
        end = Math.max(0, Math.min(end, codeArea.getLength()));
        int start = codeArea.getText().lastIndexOf('<', Math.max(0, end - 1));
        return start <= end ? start : end;
    }

    /** Testo XML dell’elemento il cui tag di apertura termina in (riga, colonna), o null. */
    public String extractElementAt(int line, int column) {
        int start = tagStartAt(line, column);
        if (start < 0) return null;
        int[] range = findElementRange(codeArea.getText(), start);
        return range == null ? null : codeArea.getText(range[0], range[1]);
    }

    /** Un segmento del breadcrumb: nome elemento e offset del suo tag di apertura. */
    public record BreadcrumbSegment(String name, int offset) {}

    /** Percorso degli elementi aperti attorno al caret, dalla radice al corrente. */
    public List<BreadcrumbSegment> getBreadcrumbSegmentsAtCaret() {
        return breadcrumbAt(codeArea.getText(), codeArea.getCaretPosition());
    }

    static List<BreadcrumbSegment> breadcrumbAt(String text, int caret) {
        if (text == null || text.isEmpty()) return List.of();
        int limit = Math.max(0, Math.min(caret, text.length()));
        Deque<BreadcrumbSegment> stack = new ArrayDeque<>();
        int i = 0;
        while (i < limit) {
            int skipped = skipMarkup(text, i);
            if (skipped > i) {
                i = Math.min(skipped, limit);
                continue;
            }
            if (text.charAt(i) == '<' && i + 1 < text.length()
                    && (isNameStart(text.charAt(i + 1)) || text.charAt(i + 1) == '/')) {
                TagInfo tag = parseTag(text, i);
                if (tag == null) {
                    i++;
                    continue;
                }
                if (tag.end() > limit) {
                    // Caret dentro questo tag: un’apertura conta come elemento corrente.
                    if (!tag.endTag() && !tag.selfClosing()) {
                        stack.push(new BreadcrumbSegment(tag.name(), i));
                    }
                    break;
                }
                if (tag.endTag()) {
                    boolean present = stack.stream().anyMatch(f -> f.name().equals(tag.name()));
                    if (present) {
                        while (!stack.isEmpty()) {
                            BreadcrumbSegment top = stack.pop();
                            if (top.name().equals(tag.name())) break;
                        }
                    }
                } else if (!tag.selfClosing()) {
                    stack.push(new BreadcrumbSegment(tag.name(), i));
                }
                i = tag.end();
            } else {
                i++;
            }
        }
        List<BreadcrumbSegment> segments = new ArrayList<>(stack);
        java.util.Collections.reverse(segments);
        return List.copyOf(segments);
    }

    /**
     * Intervalli dei tag di apertura e chiusura dell’elemento corrente
     * (secondo il breadcrumb), per l’evidenziazione persistente.
     */
    public static List<int[]> findMatchingTagRanges(String text, int caret) {
        List<BreadcrumbSegment> crumbs = breadcrumbAt(text, caret);
        if (crumbs.isEmpty()) return List.of();
        int start = crumbs.get(crumbs.size() - 1).offset();
        int[] element = findElementRange(text, start);
        if (element == null) return List.of();
        TagInfo open = parseTag(text, element[0]);
        if (open == null) return List.of();

        List<int[]> ranges = new ArrayList<>();
        ranges.add(new int[]{element[0], open.end()});
        if (!open.selfClosing() && !open.endTag()) {
            String closePrefix = "</" + open.name();
            int closeStart = text.lastIndexOf(closePrefix, element[1] - 1);
            if (closeStart >= element[0]) {
                TagInfo close = parseTag(text, closeStart);
                if (close != null && close.endTag() && close.end() == element[1]) {
                    ranges.add(new int[]{closeStart, close.end()});
                }
            }
        }
        return ranges;
    }

    /** Seleziona l’intero elemento (tag di apertura…tag di chiusura) attorno al caret. */
    public void selectMatchingTag() {
        runOnFx(() -> {
            int[] range = findElementRangeAt(codeArea.getText(), codeArea.getCaretPosition());
            if (range == null) return;
            codeArea.selectRange(range[0], range[1]);
            codeArea.requestFollowCaret();
        });
    }

    // ── Completamento assistito ──────────────────────

    public enum CompletionKind { CHILD_ELEMENT, ATTRIBUTE_NAME, ATTRIBUTE_VALUE, CLOSING_TAG, NONE }

    /**
     * Contesto di completamento al caret: tipo, testo parziale già digitato,
     * antenati, elemento/attributo correnti e intervallo da sostituire.
     */
    public record CompletionContext(CompletionKind kind, String partial,
                                    List<BreadcrumbSegment> ancestors,
                                    String currentElement, String currentAttribute,
                                    int replaceStart, int replaceEnd) {
        public List<String> ancestorNames() {
            return ancestors.stream().map(BreadcrumbSegment::name).toList();
        }
    }

    public void setCompletionCallback(Consumer<CompletionContext> callback) {
        this.completionCallback = callback;
    }

    /** Contesto corrente, per invocazione manuale (Ctrl+Space). */
    public void requestCompletion() {
        if (!disposed && completionCallback != null) {
            completionCallback.accept(getCompletionContext(true));
        }
    }

    public CompletionContext getCompletionContext() {
        return completionContextAt(codeArea.getText(), codeArea.getCaretPosition(), false);
    }

    public CompletionContext getCompletionContext(boolean manual) {
        return completionContextAt(codeArea.getText(), codeArea.getCaretPosition(), manual);
    }

    static CompletionContext completionContextAt(String text, int caret, boolean manual) {
        int limit = Math.max(0, Math.min(caret, text.length()));
        List<BreadcrumbSegment> crumbs = breadcrumbAt(text, limit);
        String lastName = crumbs.isEmpty() ? null : crumbs.get(crumbs.size() - 1).name();
        CompletionContext none = new CompletionContext(CompletionKind.NONE, "",
            crumbs, lastName, null, limit, limit);

        int lt = limit > 0 ? text.lastIndexOf('<', limit - 1) : -1;
        if (lt < 0) {
            return manual
                ? new CompletionContext(CompletionKind.CHILD_ELEMENT, "", crumbs, lastName, null, limit, limit)
                : none;
        }

        TagInfo tagAtLt = parseTag(text, lt);
        boolean insideTag = !(tagAtLt != null && tagAtLt.end() <= limit);
        if (!insideTag) {
            // Caret nel contenuto dopo un tag completo: nessun completamento
            // automatico; su richiesta esplicita si suggeriscono i figli.
            return manual
                ? new CompletionContext(CompletionKind.CHILD_ELEMENT, "", crumbs, lastName, null, limit, limit)
                : none;
        }

        String segment = text.substring(lt, limit);
        if (segment.startsWith("</")) {
            Matcher m = Pattern.compile("^</([A-Za-z_][A-Za-z0-9_.:-]*)").matcher(segment);
            String partial = m.find() ? m.group(1) : "";
            return new CompletionContext(CompletionKind.CLOSING_TAG, partial, crumbs,
                lastName, null, lt + 2, limit);
        }
        if (segment.startsWith("<!") || segment.startsWith("<?")) return none;

        Matcher nameMatcher = Pattern.compile("^<([A-Za-z_][A-Za-z0-9_.:-]*)").matcher(segment);
        if (!nameMatcher.find()) {
            // Solo "<" (o "<" seguito da spazi): contesto elemento figlio.
            return new CompletionContext(CompletionKind.CHILD_ELEMENT, "", crumbs, lastName, null, limit, limit);
        }
        String elementName = nameMatcher.group(1);

        // Dentro un valore tra virgolette?
        char quote = 0;
        int quoteStart = -1;
        for (int i = lt; i < limit; i++) {
            char c = text.charAt(i);
            if (quote == 0) {
                if (c == '"' || c == '\'') {
                    quote = c;
                    quoteStart = i;
                }
            } else if (c == quote) {
                quote = 0;
            }
        }
        if (quote != 0) {
            Matcher am = Pattern.compile("([A-Za-z_][A-Za-z0-9_.:-]*)\\s*=\\s*$")
                .matcher(text.substring(lt, quoteStart));
            String attribute = am.find() ? am.group(1) : null;
            return new CompletionContext(CompletionKind.ATTRIBUTE_VALUE,
                text.substring(quoteStart + 1, limit), crumbs, elementName, attribute,
                quoteStart + 1, limit);
        }

        int lastWhitespace = -1;
        for (int i = limit - 1; i > lt; i--) {
            if (Character.isWhitespace(text.charAt(i))) {
                lastWhitespace = i;
                break;
            }
        }
        if (lastWhitespace < 0) {
            // Sta ancora scrivendo il nome del tag: completamento elemento.
            return new CompletionContext(CompletionKind.CHILD_ELEMENT, elementName,
                crumbs, lastName, null, lt + 1, limit);
        }
        String partial = text.substring(lastWhitespace + 1, limit);
        if (partial.contains("=")) return none;
        return new CompletionContext(CompletionKind.ATTRIBUTE_NAME, partial, crumbs,
            elementName, null, limit - partial.length(), limit);
    }

    private void installCompletionTriggers() {
        codeArea.addEventFilter(KeyEvent.KEY_TYPED, e -> {
            if (disposed || e.isConsumed() || cursors.active() || completionCallback == null) return;
            String ch = e.getCharacter();
            if (ch == null || ch.length() != 1) return;
            char c = ch.charAt(0);
            boolean relevant = c == '<' || c == '"' || c == '\''
                || Character.isLetter(c) || c == '_' || c == ':';
            if (!relevant) return;
            Platform.runLater(() -> {
                if (!disposed && completionCallback != null) {
                    completionCallback.accept(getCompletionContext());
                }
            });
        });
    }

    /** Applica un suggerimento sostituendo [start,end) e mettendo il caret dopo il testo inserito. */
    public void applyCompletion(int start, int end, String insert) {
        runOnFx(() -> {
            int from = Math.max(0, Math.min(start, codeArea.getLength()));
            int to = Math.max(from, Math.min(end, codeArea.getLength()));
            String value = insert != null ? insert : "";
            codeArea.replaceText(from, to, value);
            codeArea.moveTo(from + value.length());
            codeArea.requestFollowCaret();
        });
    }

    /** Coordinate schermo del bordo inferiore del caret, per posizionare il popup. */
    public Point2D getCaretScreenPosition() {
        return codeArea.getCaretBounds()
            .map(b -> codeArea.localToScreen(b.getMinX(), b.getMaxY()))
            .orElse(null);
    }

    public int getLineCount() {
        return ((java.util.List<?>) codeArea.getParagraphs()).size();
    }

    // ── Zoom del testo ───────────────────────────────

    private static double loadFontSize() {
        double saved = PREFS.getDouble(PREF_FONT_SIZE, 13.0);
        return Math.max(9.0, Math.min(28.0, saved));
    }

    public double getFontSize() { return fontSize; }

    public static double getSharedFontSize() { return sharedFontSize; }

    public void setFontSize(double size, boolean persist) {
        fontSize = Math.max(9.0, Math.min(28.0, size));
        sharedFontSize = fontSize;
        if (persist) PREFS.putDouble(PREF_FONT_SIZE, fontSize);
        applyFontSize();
    }

    private void applyFontSize() {
        codeArea.setStyle("-fx-font-size: " + fontSize + "px;");
    }

    // ── Chiusura automatica dei tag ───────────────────

    private void installAutoCloseTags() {
        codeArea.addEventFilter(KeyEvent.KEY_TYPED, e -> {
            if (disposed || e.isConsumed() || cursors.active() || !">".equals(e.getCharacter())) return;
            int caret = codeArea.getCaretPosition();
            int from = Math.max(0, caret - 512);
            String tag = incompleteStartTag(codeArea.getText(from, caret));
            if (tag == null) return;
            int insertAt = caret + 1;   // dopo la ‘>’ che sta per essere inserita
            String closing = "</" + tag + ">";
            Platform.runLater(() -> {
                if (disposed) return;
                int at = Math.min(insertAt, codeArea.getLength());
                codeArea.insertText(at, closing);
                codeArea.moveTo(at);
            });
        });
    }

    /** Nome del tag iniziato ma non chiuso in `before`, o null se non è un tag di apertura. */
    static String incompleteStartTag(String before) {
        if (before == null) return null;
        int lt = before.lastIndexOf('<');
        if (lt < 0) return null;
        String segment = before.substring(lt);
        if (segment.startsWith("</") || segment.startsWith("<!") || segment.startsWith("<?")) return null;
        if (segment.contains(">") || segment.endsWith("/")) return null;
        Matcher m = Pattern.compile("^<([A-Za-z_][\\w:.-]*)(\\s[^<>]*?)?$").matcher(segment);
        return m.matches() ? m.group(1) : null;
    }

    // ── Scansione coppie di tag ───────────────────────

    record TagInfo(String name, int end, boolean selfClosing, boolean endTag) {}

    /** Intervallo [inizio, fine) dell’elemento che inizia in `tagStart`, o null se malformato. */
    static int[] findElementRange(String text, int tagStart) {
        TagInfo first = parseTag(text, tagStart);
        if (first == null) return null;
        if (first.selfClosing() || first.endTag()) return new int[]{tagStart, first.end()};

        Deque<String> stack = new ArrayDeque<>();
        stack.push(first.name());
        int i = first.end();
        while (i < text.length()) {
            int skipped = skipMarkup(text, i);
            if (skipped > i) { i = skipped; continue; }
            if (text.charAt(i) == '<' && i + 1 < text.length()
                    && (isNameStart(text.charAt(i + 1)) || text.charAt(i + 1) == '/')) {
                TagInfo tag = parseTag(text, i);
                if (tag == null) return null;
                if (tag.endTag()) {
                    if (stack.isEmpty() || !stack.peek().equals(tag.name())) return null;
                    stack.pop();
                    if (stack.isEmpty()) return new int[]{tagStart, tag.end()};
                } else if (!tag.selfClosing()) {
                    stack.push(tag.name());
                }
                i = tag.end();
            } else {
                i++;
            }
        }
        return null;
    }

    /** Intervallo dell’elemento che contiene il caret (in uno dei suoi due tag), o null. */
    public static int[] findElementRangeAt(String text, int caret) {
        int lt = Math.min(caret, text.length());
        while (lt > 0) {
            int start = text.lastIndexOf('<', lt - 1);
            if (start < 0) return null;
            TagInfo tag = parseTag(text, start);
            if (tag != null && caret >= start && caret <= tag.end()) {
                if (!tag.endTag()) return findElementRange(text, start);
                // Caret nel tag di chiusura: si risale dall’inizio del documento.
                Deque<int[]> stack = new ArrayDeque<>();   // [nome-codice, inizio]
                int i = 0;
                while (i < text.length()) {
                    int skipped = skipMarkup(text, i);
                    if (skipped > i) { i = skipped; continue; }
                    if (text.charAt(i) == '<' && i + 1 < text.length()
                            && (isNameStart(text.charAt(i + 1)) || text.charAt(i + 1) == '/')) {
                        TagInfo t = parseTag(text, i);
                        if (t == null) return null;
                        if (t.endTag()) {
                            if (!stack.isEmpty()) {
                                int[] open = stack.pop();
                                if (i == start) return new int[]{open[1], t.end()};
                            }
                        } else if (!t.selfClosing()) {
                            stack.push(new int[]{t.name().hashCode(), i});
                        }
                        i = t.end();
                    } else {
                        i++;
                    }
                }
                return null;
            }
            lt = start;
        }
        return null;
    }

    static TagInfo parseTag(String text, int lt) {
        if (lt < 0 || lt >= text.length() || text.charAt(lt) != '<') return null;
        int i = lt + 1;
        boolean endTag = false;
        if (i < text.length() && text.charAt(i) == '/') { endTag = true; i++; }
        if (i >= text.length() || !isNameStart(text.charAt(i))) return null;
        int nameStart = i;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c) || c == '/' || c == '>' || c == '<') break;
            i++;
        }
        String name = text.substring(nameStart, i);
        char quote = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '<') {
                return null;
            } else if (c == '>') {
                int j = i - 1;
                while (j > lt && Character.isWhitespace(text.charAt(j))) j--;
                boolean selfClosing = !endTag && text.charAt(j) == '/';
                return new TagInfo(name, i + 1, selfClosing, endTag);
            }
            i++;
        }
        return null;
    }

    /** Se in `i` inizia un commento/CDATA/PI/DOCTYPE lo salta e restituisce la fine. */
    static int skipMarkup(String text, int i) {
        if (text.startsWith("<!--", i)) {
            int end = text.indexOf("-->", i + 4);
            return end < 0 ? text.length() : end + 3;
        }
        if (text.startsWith("<![CDATA[", i)) {
            int end = text.indexOf("]]>", i + 9);
            return end < 0 ? text.length() : end + 3;
        }
        if (text.startsWith("<?", i)) {
            int end = text.indexOf("?>", i + 2);
            return end < 0 ? text.length() : end + 2;
        }
        if (text.startsWith("<!", i)) {
            int depth = 0;
            char quote = 0;
            for (int j = i + 2; j < text.length(); j++) {
                char c = text.charAt(j);
                if (quote != 0) {
                    if (c == quote) quote = 0;
                } else if (c == '\'' || c == '"') quote = c;
                else if (text.startsWith("<!--", j)) j = skipMarkup(text, j) - 1;
                else if (c == '[') depth++;
                else if (c == ']' && depth > 0) depth--;
                else if (c == '>' && depth == 0) return j + 1;
            }
            return text.length();
        }
        return i;
    }

    private static boolean isNameStart(char c) {
        return Character.isLetter(c) || c == '_' || c == ':';
    }

    // ── Righe lunghissime ─────────────────────────────

    /** Oltre questa lunghezza una riga dell’editor diventa ingestibile per il layout. */
    static final int LONG_LINE_LIMIT = 8192;

    /** Oltre questa lunghezza una singola riga resta problematica anche dopo lo spezzamento tra tag. */
    public static final int HUGE_LINE_CHARS = 1_000_000;

    public static int longestLineLength(String text) {
        int longest = 0;
        int line = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                longest = Math.max(longest, line);
                line = 0;
            } else {
                line++;
            }
        }
        return Math.max(longest, line);
    }

    public static boolean hasHugeLine(String text) {
        return longestLineLength(text) > HUGE_LINE_CHARS;
    }

    public static boolean hasLongLine(String text) {
        int line = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n') line = 0;
            else if (++line > LONG_LINE_LIMIT) return true;
        }
        return false;
    }

    private static final class SplitFrame {
        final String name;
        boolean hasText;
        SplitFrame(String name) { this.name = name; }
    }

    /**
     * Spezza le righe oltre `LONG_LINE_LIMIT` inserendo un a-capo tra tag
     * consecutivi (`><`), solo quando il genitore non ha ancora testo non
     * bianco: lì il whitespace è ignorabile e il documento resta equivalente.
     * Commenti, CDATA, PI e valori tra virgolette non vengono spezzati.
     * Se non serve alcun inserimento restituisce il testo originale.
     */
    public static String splitLongLines(String text) {
        if (text == null || !hasLongLine(text)) return text;

        StringBuilder out = new StringBuilder(text.length() + 1024);
        Deque<SplitFrame> stack = new ArrayDeque<>();
        int lineLen = 0;
        int i = 0;
        boolean changed = false;
        int n = text.length();

        while (i < n) {
            int skipped = skipMarkup(text, i);
            if (skipped > i) {
                if (text.startsWith("<![CDATA[", i)) markParentText(stack);
                out.append(text, i, skipped);
                for (int k = i; k < skipped; k++) {
                    lineLen = text.charAt(k) == '\n' ? 0 : lineLen + 1;
                }
                i = skipped;
                continue;
            }

            char c = text.charAt(i);
            if (c == '<' && i + 1 < n && (isNameStart(text.charAt(i + 1)) || text.charAt(i + 1) == '/')) {
                TagInfo tag = parseTag(text, i);
                if (tag == null) {
                    out.append(c);
                    i++;
                    continue;
                }
                boolean overLimit = lineLen > LONG_LINE_LIMIT;
                SplitFrame parent = parentAfter(tag, stack);

                out.append(text, i, tag.end());
                lineLen += tag.end() - i;

                if (tag.endTag()) {
                    popTo(stack, tag.name());
                } else if (!tag.selfClosing()) {
                    stack.push(new SplitFrame(tag.name()));
                }

                if (overLimit && parent != null && !parent.hasText
                        && tag.end() < n && text.charAt(tag.end()) == '<') {
                    out.append('\n');
                    lineLen = 0;
                    changed = true;
                }
                i = tag.end();
                continue;
            }

            if (!Character.isWhitespace(c)) markParentText(stack);
            out.append(c);
            lineLen = c == '\n' ? 0 : lineLen + 1;
            i++;
        }
        return changed ? out.toString() : text;
    }

    private static void markParentText(Deque<SplitFrame> stack) {
        if (!stack.isEmpty()) stack.peek().hasText = true;
    }

    private static SplitFrame parentAfter(TagInfo tag, Deque<SplitFrame> stack) {
        if (stack.isEmpty()) return null;
        if (!tag.endTag()) return stack.peek();
        var it = stack.iterator();
        it.next();   // l’elemento che si sta chiudendo
        return it.hasNext() ? it.next() : null;
    }

    private static void popTo(Deque<SplitFrame> stack, String name) {
        while (!stack.isEmpty()) {
            SplitFrame top = stack.pop();
            if (top.name.equals(name)) return;
        }
    }

    // ── Word Wrap ──────────────────────────────────

    public void setWordWrap(boolean wrap) { codeArea.setWrapText(wrap); }
    public boolean isWordWrap()           { return codeArea.isWrapText(); }

    // ── Properties ─────────────────────────────────

    public BooleanProperty modifiedProperty() { return modified; }
    public boolean isModified()               { return modified.get(); }
    public void markSaved()                   { modified.set(false); }

    public StringProperty encodingProperty()   { return encoding; }
    public String getEncoding()                { return encoding.get(); }
    public void setEncoding(String enc)        { encoding.set(enc); }

    public StringProperty lineEndingProperty() { return lineEnding; }
    public String getLineEnding()              { return lineEnding.get(); }
    public void setLineEnding(String le)       { lineEnding.set(le); }

    public Charset getCharset() {
        try { return Charset.forName(encoding.get()); }
        catch (Exception e) { return StandardCharsets.UTF_8; }
    }

    public boolean hasBom() { return bom; }
    public void setBom(boolean bom) { this.bom = bom; }

    public CodeArea getCodeArea() { return codeArea; }

    /**
     * Evita di accodare un secondo giro di runLater quando il caller è già sul
     * thread FX: in quel caso il testo deve essere visibile subito, non al frame
     * successivo (un Ctrl+S immediato dopo l'apertura salverebbe il vecchio testo).
     */
    private static void runOnFx(Runnable action) {
        if (Platform.isFxApplicationThread()) action.run();
        else Platform.runLater(action);
    }

    /** Libera il thread del syntax highlighting. Da chiamare alla chiusura del tab. */
    public void dispose() {
        cursors.clear();
        disposed = true;
        completionCallback = null;
        if (stopHighlighting != null) stopHighlighting.run();
    }
}
