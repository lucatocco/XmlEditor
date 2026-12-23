package it.touchinformatica.xmleditor.view;

import it.touchinformatica.xmleditor.util.I18n;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.fxmisc.richtext.CodeArea;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Barra di ricerca e sostituzione con navigazione avanti/indietro nel CodeArea.
 */
public class SearchBar extends VBox {

    private final TextField searchField;
    private final TextField replaceField;
    private final CheckBox matchCaseBox;
    private final CheckBox regexBox;
    private final Label countLabel;
    private final EditorPane editorPane;

    // Stato ricerca
    private String lastQuery = "";
    private int currentIndex = -1;
    private final List<Integer> occurrences = new ArrayList<>();
    private final List<Integer> occurrenceLengths = new ArrayList<>();
    /** true quando il testo è cambiato dopo l'ultimo calcolo: gli offset non valgono più. */
    private boolean stale = false;

    public SearchBar(EditorPane editorPane) {
        this.editorPane = editorPane;

        searchField = new TextField();
        searchField.setPromptText(I18n.t("search.prompt"));
        searchField.setPrefWidth(280);
        HBox.setHgrow(searchField, Priority.ALWAYS);

        replaceField = new TextField();
        replaceField.setPromptText(I18n.t("search.replacePrompt"));
        replaceField.setPrefWidth(280);
        HBox.setHgrow(replaceField, Priority.ALWAYS);

        countLabel = new Label("");
        countLabel.setMinWidth(90);

        Button btnPrev = new Button("◀");
        Button btnNext = new Button("▶");
        Button btnClose = new Button("✕");
        btnPrev.setTooltip(new Tooltip(I18n.t("search.previous")));
        btnNext.setTooltip(new Tooltip(I18n.t("search.next")));
        btnClose.setTooltip(new Tooltip(I18n.t("search.close")));

        Button btnReplace = new Button(I18n.t("search.replace"));
        Button btnReplaceAll = new Button(I18n.t("search.replaceAll"));
        matchCaseBox = new CheckBox(I18n.t("search.matchCase"));
        regexBox = new CheckBox(I18n.t("search.regex"));

        btnPrev.setOnAction(e -> movePrev());
        btnNext.setOnAction(e -> moveNext());
        btnClose.setOnAction(e -> hide());
        btnReplace.setOnAction(e -> replaceOne());
        btnReplaceAll.setOnAction(e -> replaceAll());

        searchField.textProperty().addListener((obs, old, val) -> performSearch(val));
        matchCaseBox.selectedProperty().addListener((obs, old, val) -> {
            if (!lastQuery.isBlank()) performSearch(lastQuery);
        });
        regexBox.selectedProperty().addListener((obs, old, val) -> {
            if (!lastQuery.isBlank()) performSearch(lastQuery);
        });

        // Modificare il documento sposta tutto: senza questo, saltare al risultato
        // successivo puntava oltre la fine del testo e sollevava un'eccezione.
        editorPane.getCodeArea().textProperty().addListener((obs, old, val) -> stale = true);
        searchField.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ENTER) {
                if (e.isShiftDown()) movePrev();
                else moveNext();
            }
        });
        replaceField.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ENTER) replaceOne();
        });

        HBox searchRow = new HBox(6,
            new Label("🔍  "), searchField, btnPrev, btnNext, countLabel, btnClose);
        HBox replaceRow = new HBox(6,
            new Label("↔  "), replaceField, btnReplace, btnReplaceAll, matchCaseBox, regexBox);
        getChildren().addAll(searchRow, replaceRow);

        setSpacing(4);
        setPadding(new Insets(4, 8, 4, 8));
        getStyleClass().add("search-bar");

        setVisible(false);
        setManaged(false);
    }

    // ──────────────────────────────────────────────
    // VISIBILITÀ
    // ──────────────────────────────────────────────

    /** Ricarica i testi dopo un cambio di lingua. */
    public void applyLanguage() {
        searchField.setPromptText(I18n.t("search.prompt"));
        replaceField.setPromptText(I18n.t("search.replacePrompt"));
        matchCaseBox.setText(I18n.t("search.matchCase"));
        regexBox.setText(I18n.t("search.regex"));
        if (occurrences.isEmpty() && lastQuery != null && !lastQuery.isBlank()) {
            countLabel.setText(I18n.t("search.noResults"));
        }
    }

    public void toggleVisible() {
        if (isVisible()) hide();
        else {
            show();
            searchField.requestFocus();
        }
    }

    /** Mostra la barra con il cursore nel campo di sostituzione (Ctrl+H). */
    public void showReplace() {
        show();
        replaceField.requestFocus();
    }

    public void show() {
        setVisible(true);
        setManaged(true);
        searchField.requestFocus();
    }

    public void hide() {
        setVisible(false);
        setManaged(false);
    }

    // ──────────────────────────────────────────────
    // RICERCA
    // ──────────────────────────────────────────────

    private void performSearch(String query) {
        lastQuery = query;
        currentIndex = -1;

        if (query == null || query.isBlank()) {
            occurrences.clear();
            occurrenceLengths.clear();
            stale = false;
            countLabel.setText("");
            clearHighlight();
            return;
        }

        if (!recompute()) return;

        countLabel.setText(occurrences.isEmpty()
            ? I18n.t("search.noResults")
            : "0/" + occurrences.size()
        );

        if (!occurrences.isEmpty()) {
            currentIndex = 0;
            highlight(currentIndex);
        }
    }

    /** Ricalcola le posizioni sul testo corrente, senza toccare la selezione. */
    private boolean recompute() {
        occurrences.clear();
        occurrenceLengths.clear();
        stale = false;
        if (lastQuery == null || lastQuery.isBlank()) return true;

        String text = editorPane.getText();

        if (regexBox.isSelected()) {
            Pattern pattern;
            try {
                pattern = compilePattern(lastQuery);
            } catch (PatternSyntaxException e) {
                countLabel.setText(I18n.t("search.invalidRegex", e.getMessage()));
                return false;
            }
            Matcher matcher = pattern.matcher(text);
            while (matcher.find()) {
                occurrences.add(matcher.start());
                occurrenceLengths.add(Math.max(1, matcher.end() - matcher.start()));
            }
            return true;
        }

        // Confronto sul testo originale: `toLowerCase()` di una copia può
        // cambiare lunghezza (es. "İ" → "i̇") e spostare tutti gli offset.
        String q = lastQuery;
        boolean ignoreCase = !matchCaseBox.isSelected();
        for (int idx = 0; idx + q.length() <= text.length(); ) {
            if (text.regionMatches(ignoreCase, idx, q, 0, q.length())) {
                occurrences.add(idx);
                occurrenceLengths.add(q.length());
                idx += q.length();
            } else {
                idx++;
            }
        }
        return true;
    }

    private Pattern compilePattern(String query) {
        int flags = matchCaseBox.isSelected() ? 0 : Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
        return Pattern.compile(query, flags);
    }

    /** Riallinea gli offset al testo attuale prima di spostarsi tra i risultati. */
    private void refreshIfStale() {
        if (!stale) return;
        recompute();
        if (occurrences.isEmpty()) {
            currentIndex = -1;
            countLabel.setText(I18n.t("search.noResults"));
        } else if (currentIndex >= occurrences.size()) {
            currentIndex = occurrences.size() - 1;
        }
    }

    private void moveNext() {
        refreshIfStale();
        if (occurrences.isEmpty()) return;
        currentIndex = (currentIndex + 1) % occurrences.size();
        highlight(currentIndex);
    }

    private void movePrev() {
        refreshIfStale();
        if (occurrences.isEmpty()) return;
        currentIndex = (currentIndex - 1 + occurrences.size()) % occurrences.size();
        highlight(currentIndex);
    }

    private void highlight(int idx) {
        CodeArea area = editorPane.getCodeArea();
        if (idx < 0 || idx >= occurrences.size()) return;
        int pos = occurrences.get(idx);
        // Rete di sicurezza: il testo potrebbe essere cambiato anche adesso
        if (pos > area.getLength()) { refreshIfStale(); return; }
        int len = idx < occurrenceLengths.size() ? occurrenceLengths.get(idx) : lastQuery.length();
        int end = Math.min(pos + len, area.getLength());
        editorPane.reveal(pos);
        area.selectRange(pos, end);
        area.requestFollowCaret();
        countLabel.setText((idx + 1) + "/" + occurrences.size());
    }

    private void clearHighlight() {
        editorPane.getCodeArea().deselect();
    }

    // ──────────────────────────────────────────────
    // SOSTITUZIONE
    // ──────────────────────────────────────────────

    private void replaceOne() {
        refreshIfStale();
        if (occurrences.isEmpty()) {
            countLabel.setText(I18n.t("search.noResults"));
            return;
        }
        if (currentIndex < 0 || currentIndex >= occurrences.size()) currentIndex = 0;

        CodeArea area = editorPane.getCodeArea();
        int pos = occurrences.get(currentIndex);
        int len = occurrenceLengths.get(currentIndex);
        if (pos + len > area.getLength()) {
            refreshIfStale();
            return;
        }

        String replacement;
        try {
            replacement = replacementFor(pos, len);
        } catch (RuntimeException e) {
            countLabel.setText(I18n.t("search.invalidRegex", e.getMessage()));
            return;
        }
        area.replaceText(pos, pos + len, replacement);
        recompute();

        countLabel.setText(I18n.t("search.replacedCount", 1, occurrences.size()));
        int next = firstIndexAtOrAfter(pos);
        if (next >= 0) {
            currentIndex = next;
            highlight(currentIndex);
        }
    }

    private void replaceAll() {
        refreshIfStale();
        if (occurrences.isEmpty()) {
            countLabel.setText(I18n.t("search.noResults"));
            return;
        }

        CodeArea area = editorPane.getCodeArea();
        String text = area.getText();
        String newText;
        int count = occurrences.size();
        try {
            if (regexBox.isSelected()) {
                newText = compilePattern(lastQuery).matcher(text).replaceAll(replaceField.getText());
            } else {
                StringBuilder sb = new StringBuilder(text.length());
                int last = 0;
                for (int i = 0; i < occurrences.size(); i++) {
                    int pos = occurrences.get(i);
                    int len = occurrenceLengths.get(i);
                    sb.append(text, last, pos).append(replaceField.getText());
                    last = pos + len;
                }
                sb.append(text.substring(last));
                newText = sb.toString();
            }
        } catch (RuntimeException e) {
            countLabel.setText(I18n.t("search.invalidRegex", e.getMessage()));
            return;
        }

        area.replaceText(0, area.getLength(), newText);   // una sola operazione annullabile
        recompute();
        currentIndex = -1;
        countLabel.setText(I18n.t("search.replacedCount", count, occurrences.size()));
    }

    private String replacementFor(int pos, int len) {
        String replacement = replaceField.getText();
        if (!regexBox.isSelected()) return replacement;
        String matched = editorPane.getCodeArea().getText(pos, pos + len);
        return compilePattern(lastQuery).matcher(matched).replaceFirst(replacement);
    }

    private int firstIndexAtOrAfter(int pos) {
        for (int i = 0; i < occurrences.size(); i++) {
            if (occurrences.get(i) >= pos) return i;
        }
        return -1;
    }
}
