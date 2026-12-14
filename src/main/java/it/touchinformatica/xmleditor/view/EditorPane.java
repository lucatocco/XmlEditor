package it.touchinformatica.xmleditor.view;

import it.touchinformatica.xmleditor.util.XmlSyntaxHighlighter;
import javafx.application.Platform;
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
import java.util.Deque;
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
    private final BooleanProperty modified    = new SimpleBooleanProperty(false);
    private final StringProperty encoding     = new SimpleStringProperty("UTF-8");
    private final StringProperty lineEnding   = new SimpleStringProperty("LF");
    private boolean suppressModified = false;
    /** Il file aperto aveva un BOM: resta fuori dal testo, torna al salvataggio. */
    private boolean bom;
    private boolean disposed;
    private final Runnable stopHighlighting;

    private static final Preferences PREFS = Preferences.userNodeForPackage(EditorPane.class);
    private static final String PREF_FONT_SIZE = "font_size";
    private static volatile double sharedFontSize = loadFontSize();
    private double fontSize = sharedFontSize;

    public EditorPane() {
        this.codeArea = new CodeArea();
        codeArea.setParagraphGraphicFactory(LineNumberFactory.get(codeArea));
        codeArea.getStyleClass().add("xml-code-area");
        applyFontSize();
        this.stopHighlighting = XmlSyntaxHighlighter.bind(codeArea);
        installAutoCloseTags();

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

    public void undo()      { codeArea.undo(); }
    public void redo()      { codeArea.redo(); }
    public void cut()       { codeArea.cut(); }
    public void copy()      { codeArea.copy(); }
    public void paste()     { codeArea.paste(); }
    public void selectAll() { codeArea.selectAll(); }
    public boolean canUndo(){ return codeArea.getUndoManager().isUndoAvailable(); }
    public boolean canRedo(){ return codeArea.getUndoManager().isRedoAvailable(); }

    // ── Navigazione ────────────────────────────────

    public void goToLine(int line) {
        runOnFx(() -> {
            int target = Math.max(0, line - 1);
            if (target < getLineCount()) {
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

    /** Seleziona l’intero elemento (tag di apertura…tag di chiusura) attorno al caret. */
    public void selectMatchingTag() {
        runOnFx(() -> {
            int[] range = findElementRangeAt(codeArea.getText(), codeArea.getCaretPosition());
            if (range == null) return;
            codeArea.selectRange(range[0], range[1]);
            codeArea.requestFollowCaret();
        });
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
            if (disposed || !">".equals(e.getCharacter())) return;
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

    private record TagInfo(String name, int end, boolean selfClosing, boolean endTag) {}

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
    static int[] findElementRangeAt(String text, int caret) {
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

    private static TagInfo parseTag(String text, int lt) {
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
    private static int skipMarkup(String text, int i) {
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
            int end = text.indexOf('>', i + 2);
            return end < 0 ? text.length() : end + 1;
        }
        return i;
    }

    private static boolean isNameStart(char c) {
        return Character.isLetter(c) || c == '_' || c == ':';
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
        disposed = true;
        if (stopHighlighting != null) stopHighlighting.run();
    }
}
