package it.touchinformatica.xmleditor.view;

import it.touchinformatica.xmleditor.controller.MainController;
import it.touchinformatica.xmleditor.service.XmlService;
import it.touchinformatica.xmleditor.util.I18n;
import it.touchinformatica.xmleditor.util.RecentFilesManager;
import it.touchinformatica.xmleditor.util.XsdFolderManager;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.Tab;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.nio.file.Path;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * EditorSession — un singolo tab completamente autonomo.
 * Contiene: EditorPane, SearchBar, TreePane, LogPane, MainController.
 */
public class EditorSession {

    private final Tab            tab;
    private final EditorPane     editorPane;
    private final SearchBar      searchBar;
    private final TreePane       treePane;
    private final LogPane        logPane;
    private final ProblemsPane   problemsPane;
    private final HBox           breadcrumbBar;
    private final MainController controller;

    public EditorSession(XmlService xmlService,
                         RecentFilesManager recentMgr,
                         XsdFolderManager xsdFolderMgr,
                         Consumer<List<Path>> refreshRecentMenu,
                         StatusBar sharedStatusBar,
                         Consumer<String> openTextInNewTab,
                         BiConsumer<Path, Integer> openFileAtLineInNewTab) {

        this.editorPane    = new EditorPane();
        this.treePane      = new TreePane();
        this.logPane       = new LogPane();
        this.problemsPane  = new ProblemsPane();
        this.searchBar     = new SearchBar(editorPane);
        this.breadcrumbBar = new HBox(4);
        breadcrumbBar.setPadding(new Insets(2, 8, 4, 8));
        breadcrumbBar.getStyleClass().add("breadcrumb-bar");
        breadcrumbBar.setVisible(false);
        breadcrumbBar.setManaged(false);

        this.controller = new MainController(
            xmlService,
            recentMgr,
            xsdFolderMgr,
            editorPane,
            treePane,
            logPane,
            problemsPane,
            sharedStatusBar,
            refreshRecentMenu,
            this::updateTabTitle,
            openTextInNewTab,
            openFileAtLineInNewTab,
            this::updateBreadcrumb
        );
        this.controller.setSearchBar(searchBar);

        // Layout interno al tab
        //   ┌────────────────────────────────────────┐
        //   │  searchBar (nascosta di default)       │
        //   ├───────────┬────────────────────────────┤
        //   │ treePane  │  editorPane                │
        //   │           ├────────────────────────────┤
        //   │           │  logPane                   │
        //   └───────────┴────────────────────────────┘

        javafx.scene.control.SplitPane bottomSplit = new javafx.scene.control.SplitPane();
        bottomSplit.setOrientation(Orientation.HORIZONTAL);
        bottomSplit.getItems().addAll(logPane, problemsPane);
        bottomSplit.setDividerPositions(0.55);

        javafx.scene.control.SplitPane vertSplit = new javafx.scene.control.SplitPane();
        vertSplit.setOrientation(Orientation.VERTICAL);
        vertSplit.getItems().addAll(editorPane, bottomSplit);
        vertSplit.setDividerPositions(0.75);

        javafx.scene.control.SplitPane horzSplit = new javafx.scene.control.SplitPane();
        horzSplit.getItems().addAll(treePane, vertSplit);
        horzSplit.setDividerPositions(0.22);

        BorderPane content = new BorderPane();
        content.setTop(new VBox(searchBar, breadcrumbBar));
        content.setCenter(horzSplit);

        // Tab
        this.tab = new Tab();
        this.tab.setContent(content);
        this.tab.setUserData(this);   // ← fondamentale per activeSession()
        updateTabTitle(I18n.t("doc.untitled"));

        // Asterisco nel titolo quando modificato
        editorPane.modifiedProperty().addListener((obs, old, modified) -> {
            String current = tab.getText();
            if (modified && !current.startsWith("*")) {
                tab.setText("* " + current);
            } else if (!modified && current.startsWith("* ")) {
                tab.setText(current.substring(2));
            }
        });

        // Conferma chiusura tab se modificato
        tab.setOnCloseRequest(e -> {
            controller.saveCurrentPosition();
            if (!controller.confirmDiscardChanges()) e.consume();
        });
    }

    // ──────────────────────────────────────────────
    // HELPERS
    // ──────────────────────────────────────────────

    /** Aggiorna il breadcrumb dell’elemento corrente; ogni segmento è cliccabile. */
    private void updateBreadcrumb(List<EditorPane.BreadcrumbSegment> segments) {
        breadcrumbBar.getChildren().clear();
        if (segments == null || segments.isEmpty()) {
            breadcrumbBar.setVisible(false);
            breadcrumbBar.setManaged(false);
            return;
        }
        for (int i = 0; i < segments.size(); i++) {
            EditorPane.BreadcrumbSegment segment = segments.get(i);
            Hyperlink link = new Hyperlink(segment.name());
            link.getStyleClass().add("breadcrumb-segment");
            link.setOnAction(e -> editorPane.goToOffset(segment.offset()));
            breadcrumbBar.getChildren().add(link);
            if (i + 1 < segments.size()) {
                breadcrumbBar.getChildren().add(new Label("›"));
            }
        }
        breadcrumbBar.setVisible(true);
        breadcrumbBar.setManaged(true);
    }

    private void updateTabTitle(String fileName) {
        // L'asterisco delle modifiche non salvate va conservato: chi riscrive il
        // titolo (salvataggio, cambio lingua) non deve farlo sparire
        tab.setText(editorPane.isModified() ? "* " + fileName : fileName);
    }

    // ──────────────────────────────────────────────
    // API PUBBLICA
    // ──────────────────────────────────────────────

    public Tab            getTab()        { return tab; }
    public EditorPane     getEditorPane() { return editorPane; }
    public MainController getController() { return controller; }
    public boolean        isModified()    { return editorPane.isModified(); }

    public void saveCurrentPosition()    { controller.saveCurrentPosition(); }

    /** Rilascia le risorse del tab (thread del syntax highlighting, operazioni in volo). */
    public void dispose() { controller.dispose(); editorPane.dispose(); }

    /** Ricarica i testi del tab dopo un cambio di lingua. */
    public void applyLanguage() {
        treePane.applyLanguage();
        logPane.applyLanguage();
        problemsPane.applyLanguage();
        searchBar.applyLanguage();
        controller.applyLanguage();
    }

    public boolean openPath(Path path) { return controller.openPath(path); }

    public boolean openPathAtLine(Path path, int line) { return controller.openPath(path, line); }

    public Path getCurrentPath() { return controller.getCurrentPath(); }

    public ProblemsPane getProblemsPane() { return problemsPane; }
}
