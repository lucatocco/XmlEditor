package it.touchinformatica.xmleditor.view;

import it.touchinformatica.xmleditor.util.I18n;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import org.fxmisc.richtext.CodeArea;

/**
 * Barra di ricerca con navigazione avanti/indietro nel CodeArea.
 */
public class SearchBar extends HBox {

    private final TextField searchField;
    private final Label countLabel;
    private final EditorPane editorPane;

    // Stato ricerca
    private String lastQuery = "";
    private int currentIndex = -1;
    private java.util.List<Integer> occurrences = new java.util.ArrayList<>();
    /** true quando il testo è cambiato dopo l'ultimo calcolo: gli offset non valgono più. */
    private boolean stale = false;

    public SearchBar(EditorPane editorPane) {
        this.editorPane = editorPane;

        searchField = new TextField();
        searchField.setPromptText(I18n.t("search.prompt"));
        searchField.setPrefWidth(280);
        HBox.setHgrow(searchField, Priority.ALWAYS);

        countLabel = new Label("");
        countLabel.setMinWidth(90);

        Button btnPrev = new Button("◀");
        Button btnNext = new Button("▶");
        Button btnClose = new Button("✕");

        btnPrev.setOnAction(e -> movePrev());
        btnNext.setOnAction(e -> moveNext());
        btnClose.setOnAction(e -> hide());

        searchField.textProperty().addListener((obs, old, val) -> performSearch(val));

        // Modificare il documento sposta tutto: senza questo, saltare al risultato
        // successivo puntava oltre la fine del testo e sollevava un'eccezione.
        editorPane.getCodeArea().textProperty().addListener((obs, old, val) -> stale = true);
        searchField.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ENTER) {
                if (e.isShiftDown()) movePrev();
                else moveNext();
            }
        });

        getChildren().addAll(
            new Label("🔍  "),
            searchField,
            btnPrev, btnNext,
            countLabel,
            btnClose
        );

        setSpacing(6);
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
            stale = false;
            countLabel.setText("");
            clearHighlight();
            return;
        }

        recompute();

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
    private void recompute() {
        occurrences.clear();
        stale = false;
        if (lastQuery == null || lastQuery.isBlank()) return;

        // Confronto sul testo originale: `toLowerCase()` di una copia può
        // cambiare lunghezza (es. "İ" → "i̇") e spostare tutti gli offset.
        String text = editorPane.getText();
        String q = lastQuery;
        for (int idx = 0; idx + q.length() <= text.length(); ) {
            if (text.regionMatches(true, idx, q, 0, q.length())) {
                occurrences.add(idx);
                idx += q.length();
            } else {
                idx++;
            }
        }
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
        int end = Math.min(pos + lastQuery.length(), area.getLength());
        area.selectRange(pos, end);
        area.requestFollowCaret();
        countLabel.setText((idx + 1) + "/" + occurrences.size());
    }

    private void clearHighlight() {
        editorPane.getCodeArea().deselect();
    }
}
