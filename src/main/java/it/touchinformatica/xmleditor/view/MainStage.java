package it.touchinformatica.xmleditor.view;

import it.touchinformatica.xmleditor.controller.MainController;
import it.touchinformatica.xmleditor.service.XmlService;
import it.touchinformatica.xmleditor.util.AppInfo;
import it.touchinformatica.xmleditor.util.SessionManager;
import it.touchinformatica.xmleditor.util.I18n;
import it.touchinformatica.xmleditor.util.UpdateChecker;
import it.touchinformatica.xmleditor.util.UsageStats;
import it.touchinformatica.xmleditor.util.RecentFilesManager;
import it.touchinformatica.xmleditor.util.XsdFolderManager;
import javafx.application.Platform;
import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.Dragboard;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.VBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.stage.DirectoryChooser;
import javafx.event.Event;
import javafx.stage.FileChooser;
import javafx.stage.Stage;

import java.io.File;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.prefs.Preferences;

/**
 * MainStage — finestra principale con TabPane.
 * Gestisce creazione/chiusura tab e delega le operazioni alla sessione attiva.
 */
public class MainStage {

    private final Stage            stage;
    private final XmlService       xmlService;
    private final RecentFilesManager recentMgr;
    private final XsdFolderManager xsdFolderMgr;
    private final TabPane          tabPane;
    private final StatusBar        statusBar;
    private final javafx.application.HostServices hostServices;

    private static final Preferences PREFS = Preferences.userNodeForPackage(MainStage.class);
    private static final String PREF_DARK_THEME = "dark_theme";
    private static final String BASE_CSS = "/it/touchinformatica/xmleditor/css/editor.css";
    private static final String DARK_CSS = "/it/touchinformatica/xmleditor/css/editor-dark.css";

    private Menu menuRecenti;
    private CheckMenuItem miWrap;   // stato globale, va riallineato al tab attivo
    private BorderPane root;        // serve per rifare menu e toolbar al cambio lingua
    private boolean darkTheme = PREFS.getBoolean(PREF_DARK_THEME, false);
    private boolean sessionRestoring;
    private final RecentFilesManager projects = RecentFilesManager.projects();
    private final WorkspacePane workspace = new WorkspacePane(this::openWorkspaceFile, this::closeFolder);
    private final SplitPane workbench = new SplitPane();
    private final Tab home = new Tab();
    private CheckMenuItem miDark;
    private final java.util.EnumMap<Panel, CheckMenuItem> panels = new java.util.EnumMap<>(Panel.class);

    private enum Panel {
        FILES("work.files", Icons.FOLDER, "Ctrl+B"),
        TREE("panel.tree", Icons.TREE, "Ctrl+Shift+B"),
        LOG("panel.log", Icons.LOG, "Ctrl+J"),
        PROBLEMS("panel.problems", Icons.ISSUES, "Ctrl+Shift+J");
        final String key, icon, shortcut;
        Panel(String key, String icon, String shortcut) {
            this.key = key; this.icon = icon; this.shortcut = shortcut;
        }
    }

    public MainStage(Stage stage) {
        this(stage, List.of(), null);
    }

    public MainStage(Stage stage, List<Path> initialFiles) {
        this(stage, initialFiles, null);
    }

    public MainStage(Stage stage, List<Path> initialFiles, javafx.application.HostServices hostServices) {
        this.stage         = stage;
        this.hostServices  = hostServices;
        this.xmlService    = new XmlService();
        this.recentMgr     = new RecentFilesManager();
        this.xsdFolderMgr  = new XsdFolderManager();
        this.statusBar     = new StatusBar();
        this.tabPane       = new TabPane();

        tabPane.setTabClosingPolicy(TabPane.TabClosingPolicy.ALL_TABS);
        tabPane.getStyleClass().add("documents");
        home.setGraphic(Icons.of(Icons.HOME));

        // Un unico listener per la finestra: registrarne uno per ogni tab creato
        // ne lasciava in giro anche dopo la chiusura del tab.
        tabPane.getSelectionModel().selectedItemProperty().addListener((obs, old, sel) -> {
            if (sel == null) return;
            if (sel == home) {
                refreshHome();
                statusBar.setStatus(I18n.t("status.ready"));
            }
            updateWindowTitle(sel.getText());
            if (sel.getUserData() instanceof EditorSession s) {
                if (miWrap != null) miWrap.setSelected(s.getEditorPane().isWordWrap());
                s.getController().refreshStatus();
            }
        });

        tabPane.getTabs().addListener((javafx.collections.ListChangeListener<Tab>) change -> {
            while (change.next()) {
                for (Tab removed : change.getRemoved()) {
                    if (removed.getUserData() instanceof EditorSession s) s.dispose();
                }
            }
            home.setClosable(tabPane.getTabs().size() > 1);
            if (tabPane.getTabs().isEmpty()) Platform.runLater(() -> {
                if (tabPane.getTabs().isEmpty()) showHome();
            });
            saveSessionPaths();
        });

        buildScene();
        setupAccelerators();
        String last = PREFS.get("workspace.folder", "");
        if (!last.isEmpty() && Files.isDirectory(Path.of(last))) {
            workspace.setFolder(Path.of(last));
            setExplorerVisible(panels.get(Panel.FILES).isSelected());
        } else {
            panels.get(Panel.FILES).setSelected(false);
        }

        List<Path> toOpen = initialFiles;
        if (toOpen.isEmpty()) {
            toOpen = SessionManager.load();
            sessionRestoring = !toOpen.isEmpty();
        }
        if (toOpen.isEmpty()) {
            showHome();
        } else {
            for (Path p : toOpen) {
                EditorSession s = newTab();
                s.openPath(p);
            }
        }
        sessionRestoring = false;
        saveSessionPaths();
    }

    // ──────────────────────────────────────────────
    // GESTIONE TAB
    // ──────────────────────────────────────────────

    private void showHome() {
        home.setText(I18n.t("work.home"));
        if (!tabPane.getTabs().contains(home)) tabPane.getTabs().addFirst(home);
        tabPane.getSelectionModel().select(home);
    }

    static void inheritTheme(javafx.stage.Window owner, Stage child) {
        if (owner == null || owner.getScene() == null) return;
        var source = owner.getScene().getStylesheets();
        var target = child.getScene().getStylesheets();
        javafx.beans.binding.Bindings.bindContent(target, source);
        child.addEventHandler(javafx.stage.WindowEvent.WINDOW_HIDDEN,
            e -> javafx.beans.binding.Bindings.unbindContent(target, source));
    }

    private void refreshHome() {
        home.setText(I18n.t("work.home"));
        home.setContent(new StartPage(this::newTab, this::openFile, this::chooseFolder,
            projects.getRecentFiles(), recentMgr.getRecentFiles(), this::openFolder, this::openWorkspaceFile,
            () -> { projects.clear(); refreshHome(); }));
    }

    private boolean selectOpen(Path path) {
        Path target = path.toAbsolutePath().normalize();
        for (Tab tab : tabPane.getTabs()) {
            if (!(tab.getUserData() instanceof EditorSession session)) continue;
            Path file = session.getController().sessionPath();
            if (file != null && target.equals(file.toAbsolutePath().normalize())) {
                tabPane.getSelectionModel().select(tab);
                session.getEditorPane().getCodeArea().requestFocus();
                return true;
            }
        }
        return false;
    }

    void openWorkspaceFile(Path file) {
        if (selectOpen(file)) return;
        EditorSession session = activeSession();
        if (session == null || session.getController().sessionPath() != null || session.isModified()
                || !session.getEditorPane().getText().isEmpty()) session = newTab();
        session.openPath(file);
        saveSessionPaths();
    }

    private void chooseFolder() {
        var picker = new DirectoryChooser();
        picker.setTitle(I18n.t("work.open"));
        if (workspace.folder() != null && Files.isDirectory(workspace.folder()))
            picker.setInitialDirectory(workspace.folder().toFile());
        File selected = picker.showDialog(stage);
        if (selected != null) openFolder(selected.toPath());
    }

    void openFolder(Path path) {
        Path folder;
        try {
            folder = path.toRealPath();
            if (!Files.isDirectory(folder)) throw new java.io.IOException(path.toString());
        } catch (java.io.IOException | SecurityException ex) {
            statusBar.setStatus(I18n.t("log.openError", ex.getMessage()));
            if (home.isSelected()) refreshHome();
            return;
        }
        projects.add(folder);
        PREFS.put("workspace.folder", folder.toString());
        workspace.setFolder(folder);
        setExplorerVisible(true);
        if (home.isSelected()) refreshHome();
    }

    private void closeFolder() {
        setExplorerVisible(false);
        workspace.setFolder(null);
        PREFS.remove("workspace.folder");
    }

    private void rememberWidth() {
        if (workbench.getItems().contains(workspace) && workspace.getWidth() > 0)
            PREFS.putDouble("workspace.width", workspace.getWidth());
    }

    private void setExplorerVisible(boolean visible) {
        if (visible && !workbench.getItems().contains(workspace)) {
            workbench.getItems().addFirst(workspace);
            double desired = PREFS.getDouble("workspace.width", 260);
            Runnable restore = () -> {
                if (workbench.getWidth() > 0 && workbench.getItems().contains(workspace))
                    workbench.setDividerPositions(Math.clamp(desired / workbench.getWidth(), .1, .6));
            };
            if (workbench.getWidth() > 0) restore.run();
            else Platform.runLater(restore);
        } else if (!visible) {
            rememberWidth();
            workbench.getItems().remove(workspace);
        }
        panels.get(Panel.FILES).setSelected(visible);
        PREFS.putBoolean(Panel.FILES.key, visible);
    }

    private void changePanel(Panel panel, boolean selected) {
        if (panel == Panel.FILES) {
            if (selected && workspace.folder() == null) {
                panels.get(panel).setSelected(false);
                chooseFolder();
            } else setExplorerVisible(selected);
            return;
        }
        PREFS.putBoolean(panel.key, selected);
        for (Tab tab : tabPane.getTabs())
            if (tab.getUserData() instanceof EditorSession session) applyPanels(session);
    }

    private void applyPanels(EditorSession session) {
        session.setPanels(panels.get(Panel.TREE).isSelected(), panels.get(Panel.LOG).isSelected(),
            panels.get(Panel.PROBLEMS).isSelected());
    }

    private VBox activityBar() {
        var start = toolBtn(Icons.HOME, "", this::showHome, I18n.t("work.home"));
        var rail = new VBox(6, start);
        rail.getStyleClass().add("activity-bar");
        for (Panel panel : Panel.values()) {
            var menu = panels.get(panel);
            var button = new ToggleButton("", Icons.of(panel.icon));
            button.setId(panel.name().toLowerCase(java.util.Locale.ROOT) + "-toggle");
            button.setAccessibleText(menu.getText());
            button.setTooltip(new Tooltip(menu.getText() + "  " + panel.shortcut));
            button.selectedProperty().bindBidirectional(menu.selectedProperty());
            button.setOnAction(e -> changePanel(panel, button.isSelected()));
            if (panel != Panel.FILES) button.disableProperty().bind(home.selectedProperty());
            rail.getChildren().add(button);
        }
        var spacer = new Region();
        VBox.setVgrow(spacer, Priority.ALWAYS);
        var theme = new ToggleButton("", Icons.of(Icons.THEME));
        theme.setAccessibleText(miDark.getText());
        theme.setTooltip(new Tooltip(miDark.getText()));
        theme.selectedProperty().bindBidirectional(miDark.selectedProperty());
        theme.setOnAction(e -> setDarkTheme(theme.isSelected()));
        rail.getChildren().addAll(spacer, theme);
        return rail;
    }

    /** Crea un nuovo tab vuoto e lo seleziona */
    public EditorSession newTab() {
        boolean replaceStart = tabPane.getTabs().size() == 1 && tabPane.getTabs().contains(home);
        EditorSession session = new EditorSession(
            xmlService, recentMgr, xsdFolderMgr, this::onFilesChanged, statusBar,
            this::openTextInNewTab, this::openFileAtLineInNewTab
        );
        applyPanels(session);
        tabPane.getTabs().add(session.getTab());
        tabPane.getSelectionModel().select(session.getTab());
        if (replaceStart) tabPane.getTabs().remove(home);

        // Il titolo del tab cambia con l'asterisco delle modifiche: questo listener
        // vive quanto il tab, quindi non serve rimuoverlo.
        session.getTab().textProperty().addListener((obs, old, text) -> {
            if (tabPane.getSelectionModel().getSelectedItem() == session.getTab())
                updateWindowTitle(text);
        });

        // Il nuovo tab eredita l'impostazione di a capo automatico attualmente scelta
        if (miWrap != null) session.getEditorPane().setWordWrap(miWrap.isSelected());

        updateWindowTitle(session.getTab().getText());
        return session;
    }

    private void onFilesChanged(List<Path> recents) {
        refreshRecentMenu(recents);
        if (home.isSelected()) refreshHome();
        saveSessionPaths();
    }

    private void saveSessionPaths() {
        if (sessionRestoring) return;
        List<Path> open = new ArrayList<>();
        for (Tab tab : tabPane.getTabs()) {
            if (tab.getUserData() instanceof EditorSession s && s.getController().sessionPath() != null) {
                open.add(s.getController().sessionPath());
            }
        }
        SessionManager.save(open);
    }

    /** Apre un testo generato (esempi, conversioni) in una nuova scheda. */
    public void openTextInNewTab(String text) {
        EditorSession s = newTab();
        s.getEditorPane().setText(text);
    }

    public void openFileAtLineInNewTab(Path path, Integer line) {
        EditorSession s = newTab();
        s.openPathAtLine(path, line == null ? 0 : line);
    }

    private void applyZoom(double delta) {
        double target = EditorPane.getSharedFontSize() + delta;
        for (Tab tab : tabPane.getTabs()) {
            if (tab.getUserData() instanceof EditorSession s) {
                s.getEditorPane().setFontSize(target, true);
            }
        }
    }

    private void resetZoom() {
        for (Tab tab : tabPane.getTabs()) {
            if (tab.getUserData() instanceof EditorSession s) {
                s.getEditorPane().setFontSize(13.0, true);
            }
        }
    }

    private void setDarkTheme(boolean enabled) {
        darkTheme = enabled;
        miDark.setSelected(enabled);
        PREFS.putBoolean(PREF_DARK_THEME, enabled);
        var sheets = stage.getScene().getStylesheets();
        String darkUrl = getClass().getResource(DARK_CSS).toExternalForm();
        if (enabled) {
            if (!sheets.contains(darkUrl)) sheets.add(darkUrl);
        } else {
            sheets.remove(darkUrl);
        }
    }

    /** Ritorna la sessione del tab attivo, o null se non c'è nessun tab */
    public EditorSession activeSession() {
        Tab selected = tabPane.getSelectionModel().getSelectedItem();
        if (selected == null) return null;
        Object ud = selected.getUserData();
        return ud instanceof EditorSession s ? s : null;
    }

    /**
     * Apre un file:
     * - Se il tab corrente è vuoto e non modificato → apre lì
     * - Se il tab corrente ha modifiche → chiede nuovo tab o sostituire
     * - Altrimenti apre nel tab corrente
     */
    public void openFile() {
        FileChooser fc = new FileChooser();
        fc.setTitle(I18n.t("filechooser.open"));
        fc.getExtensionFilters().addAll(
            new FileChooser.ExtensionFilter(I18n.t("filter.xmlXsdTxt") + " / XSLT / Schematron / P7M",
                "*.xml", "*.xsd", "*.txt", "*.xsl", "*.xslt", "*.sch", "*.p7m", "*.P7M"),
            new FileChooser.ExtensionFilter(I18n.t("filter.allFiles"), "*.*")
        );
        List<File> files = fc.showOpenMultipleDialog(stage);
        if (files == null || files.isEmpty()) return;
        openFiles(files);
    }

    /**
     * Apre più file: il primo secondo la logica del tab corrente, gli altri
     * ciascuno in un tab nuovo. Condivisa fra il selettore e il trascinamento.
     */
    private void openFiles(List<File> files) {
        files.stream().filter(File::isDirectory).findFirst().ifPresent(f -> openFolder(f.toPath()));
        List<Path> paths = files.stream()
            .filter(File::isFile)
            .map(File::toPath)
            .toList();
        if (paths.isEmpty()) return;

        for (int i = 0; i < paths.size(); i++) {
            if (i == 0) {
                // Se l'utente annulla il primo file non aprire a tradimento gli altri.
                if (!openPathIntelligent(paths.get(i))) break;
            } else {
                openWorkspaceFile(paths.get(i));
            }
        }
    }

    /** @return false se l'utente ha annullato l'apertura */
    private boolean openPathIntelligent(Path path) {
        if (selectOpen(path)) return true;
        EditorSession current = getOrCreateActiveSession();

        boolean isEmpty    = current.getController().sessionPath() == null && current.getEditorPane().getText().isEmpty();
        boolean isModified = current.isModified();

        if (!isEmpty && isModified) {
            // Chiedi: nuovo tab o sostituire?
            Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
            alert.setTitle(I18n.t("dialog.open.title"));
            alert.setHeaderText(I18n.t("dialog.open.header"));
            alert.setContentText(I18n.t("dialog.open.content"));
            ButtonType btnNuovo     = new ButtonType(I18n.t("dialog.open.newTab"));
            ButtonType btnSostituisci = new ButtonType(I18n.t("dialog.open.replace"));
            ButtonType btnAnnulla   = new ButtonType(I18n.t("dialog.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
            alert.getButtonTypes().setAll(btnNuovo, btnSostituisci, btnAnnulla);

            Optional<ButtonType> result = alert.showAndWait();
            if (result.isEmpty() || result.get() == btnAnnulla) return false;

            if (result.get() == btnNuovo) {
                EditorSession s = newTab();
                s.openPath(path);
            } else {
                // L'utente ha appena scelto "Sostituisci": non chiedere una
                // seconda volta di confermare le modifiche.
                current.getController().openPathUnchecked(path);
            }
        } else if (!isEmpty && !isModified) {
            // Tab occupato ma salvato → nuovo tab
            EditorSession s = newTab();
            s.openPath(path);
        } else {
            // Tab vuoto → apri qui (false se l'utente annulla la conferma modifiche)
            return current.openPath(path);
        }
        return true;
    }

    public void openPathFromRecent(Path path) {
        openPathIntelligent(path);
    }

    private EditorSession getOrCreateActiveSession() {
        EditorSession s = activeSession();
        return s != null ? s : newTab();
    }

    /** Chiude il tab attivo (con conferma se modificato) */
    public void closeCurrentTab() {
        Tab selected = tabPane.getSelectionModel().getSelectedItem();
        if (selected == null || !selected.isClosable()) return;
        Object ud = selected.getUserData();
        if (ud instanceof EditorSession s) {
            s.saveCurrentPosition();
            if (s.isModified() && !s.getController().confirmDiscardChanges()) return;
        }
        tabPane.getTabs().remove(selected);
    }

    // ──────────────────────────────────────────────
    // DELEGA ALL'ACTIVE SESSION
    // ──────────────────────────────────────────────

    private void withActive(java.util.function.Consumer<EditorSession> action) {
        EditorSession s = getOrCreateActiveSession();
        action.accept(s);
    }

    // ──────────────────────────────────────────────
    // SCENE
    // ──────────────────────────────────────────────

    private void buildScene() {
        MenuBar menuBar = buildMenuBar();
        ToolBar toolBar = buildToolBar();

        root = new BorderPane();
        root.setTop(new VBox(menuBar, toolBar));
        workbench.getItems().add(tabPane);
        SplitPane.setResizableWithParent(workspace, false);
        root.setLeft(activityBar());
        root.setCenter(workbench);
        root.setBottom(statusBar);

        Scene scene = new Scene(root, 1400, 900);
        scene.getStylesheets().add(getClass().getResource(BASE_CSS).toExternalForm());
        if (darkTheme) scene.getStylesheets().add(getClass().getResource(DARK_CSS).toExternalForm());

        setupDragAndDrop(scene, root);

        stage.setScene(scene);
        stage.setTitle("XmlEditor — Touch Informatica");

        stage.setOnCloseRequest(e -> {
            rememberWidth();
            for (Tab tab : tabPane.getTabs()) {
                Object ud = tab.getUserData();
                if (ud instanceof EditorSession s) {
                    s.saveCurrentPosition();
                    if (s.isModified()) {
                        tabPane.getSelectionModel().select(tab);
                        if (!s.getController().confirmDiscardChanges()) {
                            e.consume();
                            return;
                        }
                    }
                }
            }
        });
    }

    /**
     * Apertura dei file trascinati sulla finestra.
     *
     * <p>Registrato sulla scena e non sull'editor: così funziona anche sull'albero,
     * sul log e sulla barra dei tab, cioè ovunque uno se lo aspetti. Il trascinamento
     * di testo dentro l'editor continua a funzionare, perché riguarda un altro tipo
     * di contenuto del dragboard.</p>
     */
    private void setupDragAndDrop(Scene scene, Node highlightTarget) {
        scene.setOnDragOver(event -> {
            if (event.getDragboard().hasFiles()) {
                event.acceptTransferModes(TransferMode.COPY);
                highlightTarget.getStyleClass().add("drag-over");
            }
            event.consume();
        });

        scene.setOnDragExited(event -> {
            highlightTarget.getStyleClass().remove("drag-over");
            event.consume();
        });

        scene.setOnDragDropped(event -> {
            highlightTarget.getStyleClass().remove("drag-over");
            Dragboard board = event.getDragboard();
            boolean hasFiles = board.hasFiles();
            if (hasFiles) openFiles(board.getFiles());
            event.setDropCompleted(hasFiles);
            event.consume();
        });
    }

    // ──────────────────────────────────────────────
    // MENU BAR
    // ──────────────────────────────────────────────

    private MenuBar buildMenuBar() {
        // ── File ──
        MenuItem miNuovoTab = menuItem(I18n.t("menu.file.newTab"), "Ctrl+T",           () -> newTab());
        MenuItem miNuovo    = menuItem(I18n.t("menu.file.newDocument"), "Ctrl+N",           () -> withActive(s -> s.getController().newFile()));
        MenuItem miApri     = menuItem(I18n.t("menu.file.open"), "Ctrl+O",           this::openFile);
        MenuItem miSalva    = menuItem(I18n.t("menu.file.save"), "Ctrl+S",           () -> withActive(s -> s.getController().saveFile()));
        MenuItem miSalvaAs  = menuItem(I18n.t("menu.file.saveAs"), "Ctrl+Shift+S",     () -> withActive(s -> s.getController().saveFileAs()));
        menuRecenti         = new Menu(I18n.t("menu.file.recent"));
        MenuItem miChiudiTab= menuItem(I18n.t("menu.file.closeTab"), "Ctrl+W",           this::closeCurrentTab);
        MenuItem miEsci     = menuItem(I18n.t("menu.file.exit"), "Alt+F4",           () -> stage.fireEvent(new javafx.stage.WindowEvent(stage, javafx.stage.WindowEvent.WINDOW_CLOSE_REQUEST)));

        Menu menuFile = new Menu(I18n.t("menu.file"));
        menuFile.getItems().addAll(
            menuItem(I18n.t("work.home"), null, this::showHome),
            miNuovoTab, miNuovo, miApri,
            menuItem(I18n.t("work.open"), "Ctrl+Shift+O", this::chooseFolder),
            menuItem(I18n.t("work.close"), null, this::closeFolder), new SeparatorMenuItem(),
            miSalva, miSalvaAs, new SeparatorMenuItem(),
            menuRecenti, new SeparatorMenuItem(),
            miChiudiTab, miEsci
        );

        // ── Modifica ──
        MenuItem miUndo     = menuItem(I18n.t("menu.edit.undo"), "Ctrl+Z",           () -> withActive(s -> s.getEditorPane().undo()));
        MenuItem miRedo     = menuItem(I18n.t("menu.edit.redo"), "Ctrl+Shift+Z",     () -> withActive(s -> s.getEditorPane().redo()));
        MenuItem miTaglia   = menuItem(I18n.t("menu.edit.cut"), "Ctrl+X",           () -> withActive(s -> s.getEditorPane().cut()));
        MenuItem miCopia    = menuItem(I18n.t("menu.edit.copy"), "Ctrl+C",           () -> withActive(s -> s.getEditorPane().copy()));
        MenuItem miIncolla  = menuItem(I18n.t("menu.edit.paste"), "Ctrl+V",           () -> withActive(s -> s.getEditorPane().paste()));
        MenuItem miSelTutto = menuItem(I18n.t("menu.edit.selectAll"), "Ctrl+A",           () -> withActive(s -> s.getEditorPane().selectAll()));
        MenuItem miVaiRiga  = menuItem(I18n.t("menu.edit.goToLine"), "Ctrl+G",           () -> withActive(s -> s.getController().showGoToLine()));
        MenuItem miCerca    = menuItem(I18n.t("menu.edit.find"), "Ctrl+F",           () -> withActive(s -> s.getController().toggleSearch()));
        MenuItem miSostituisci = menuItem(I18n.t("menu.edit.replace"), "Ctrl+H",      () -> withActive(s -> s.getController().toggleReplace()));
        MenuItem miMatchTag = menuItem(I18n.t("menu.edit.matchingTag"), "Ctrl+Shift+M", () -> withActive(s -> s.getController().selectMatchingTag()));
        MenuItem miFormatSel = menuItem(I18n.t("menu.edit.formatSelection"), "Ctrl+Shift+F", () -> withActive(s -> s.getController().formatSelection()));
        MenuItem miComplete = menuItem(I18n.t("menu.edit.complete"), "Ctrl+Space", () -> withActive(s -> s.getController().requestCompletion()));

        Menu menuModifica = new Menu(I18n.t("menu.edit"));
        menuModifica.getItems().addAll(
            miUndo, miRedo, new SeparatorMenuItem(),
            miTaglia, miCopia, miIncolla, new SeparatorMenuItem(),
            miSelTutto, new SeparatorMenuItem(),
            miCerca, miSostituisci, miVaiRiga, miMatchTag, miFormatSel, miComplete,
            new SeparatorMenuItem(),
            menuItem(I18n.t("edit.duplicate"), "Ctrl+D", () -> withActive(s -> s.getEditorPane().editLines(0))),
            menuItem(I18n.t("edit.up"), "Alt+Up", () -> withActive(s -> s.getEditorPane().editLines(-1))),
            menuItem(I18n.t("edit.down"), "Alt+Down", () -> withActive(s -> s.getEditorPane().editLines(1))),
            menuItem(I18n.t("edit.comment"), "Ctrl+Slash", () -> withActive(s -> s.getEditorPane().toggleComment())),
            menuItem(I18n.t("edit.rename"), "F2", () -> withActive(s -> s.getEditorPane().renameTag())),
            menuItem(I18n.t("edit.occurrences"), "Ctrl+Shift+L", () -> withActive(s -> s.getEditorPane().selectOccurrences())),
            menuItem(I18n.t("edit.fold"), "Ctrl+Shift+Open Bracket", () -> withActive(s -> s.getEditorPane().toggleFold())),
            menuItem(I18n.t("edit.expand"), "Ctrl+Shift+Close Bracket", () -> withActive(s -> s.getEditorPane().unfoldAll()))
        );

        // ── Visualizza ──
        MenuItem miTabPrev  = menuItem(I18n.t("menu.view.prevTab"), "Ctrl+Shift+Tab",   this::selectPrevTab);
        MenuItem miTabNext  = menuItem(I18n.t("menu.view.nextTab"), "Ctrl+Tab",         this::selectNextTab);
        miWrap = new CheckMenuItem(I18n.t("menu.view.wordWrap"));
        EditorSession activeForWrap = activeSession();
        if (activeForWrap != null) miWrap.setSelected(activeForWrap.getEditorPane().isWordWrap());
        miWrap.setOnAction(e -> withActive(s -> s.getEditorPane().setWordWrap(miWrap.isSelected())));

        CheckMenuItem miLive = new CheckMenuItem(I18n.t("menu.view.liveValidation"));
        miLive.setSelected(MainController.isLiveValidationEnabled());
        miLive.setOnAction(e -> {
            MainController.setLiveValidationEnabled(miLive.isSelected());
            if (miLive.isSelected()) withActive(s -> s.getController().runLiveValidation());
        });
        MenuItem miZoomIn = menuItem(I18n.t("menu.view.zoomIn"), "Ctrl+PLUS", () -> applyZoom(1.0));
        MenuItem miZoomOut = menuItem(I18n.t("menu.view.zoomOut"), "Ctrl+MINUS", () -> applyZoom(-1.0));
        MenuItem miZoomReset = menuItem(I18n.t("menu.view.zoomReset"), "Ctrl+0", this::resetZoom);

        Menu menuEncoding = new Menu(I18n.t("menu.view.encoding"));
        for (String enc : List.of("UTF-8", "ISO-8859-1", "UTF-16", "Windows-1252")) {
            MenuItem mi = new MenuItem(enc);
            mi.setOnAction(e -> withActive(s -> s.getController().reloadWithEncoding(enc)));
            menuEncoding.getItems().add(mi);
        }

        Menu menuVisualizza = new Menu(I18n.t("menu.view"));
        for (Panel panel : Panel.values()) {
            var item = new CheckMenuItem(I18n.t(panel.key));
            item.setAccelerator(KeyCombination.keyCombination(panel.shortcut));
            item.setSelected(PREFS.getBoolean(panel.key, true));
            item.setOnAction(e -> changePanel(panel, item.isSelected()));
            panels.put(panel, item);
            menuVisualizza.getItems().add(item);
        }
        menuVisualizza.getItems().add(new SeparatorMenuItem());
        menuVisualizza.getItems().addAll(miTabPrev, miTabNext, new SeparatorMenuItem(),
            miWrap, miLive, new SeparatorMenuItem(), miZoomIn, miZoomOut, miZoomReset,
            new SeparatorMenuItem(), menuEncoding);

        // ── XML ──
        MenuItem miPretty     = menuItem(I18n.t("menu.xml.prettyPrint"), "Ctrl+P",  () -> withActive(s -> s.getController().prettyPrint()));
        MenuItem miMinify     = menuItem(I18n.t("menu.xml.minify"), "Ctrl+Shift+P", () -> withActive(s -> s.getController().minify()));
        MenuItem miSortAttrs  = menuItem(I18n.t("menu.xml.sortAttributes"), null, () -> withActive(s -> s.getController().sortAttributes()));
        MenuItem miXsdFolder  = menuItem(I18n.t("menu.xml.setXsdFolder"), null, () -> withActive(s -> s.getController().setXsdFolder()));
        MenuItem miXsd        = menuItem(I18n.t("menu.xml.loadXsd"), null, () -> withActive(s -> s.getController().loadXsd()));
        MenuItem miLoadUrl    = menuItem(I18n.t("menu.xml.loadFromUrl"), null, () -> withActive(s -> s.getController().loadSchemaFromUrl()));
        MenuItem miPreview = menuItem(I18n.t("invoice.preview"), null, () -> withActive(s -> s.getController().previewInvoice()));
        MenuItem miAttachments = menuItem(I18n.t("invoice.attachments"), null, () -> withActive(s -> s.getController().saveAttachment()));
        MenuItem miValida     = menuItem(I18n.t("menu.xml.validate"), "Ctrl+E",  () -> withActive(s -> s.getController().validate()));
        MenuItem miXsdInfo    = menuItem(I18n.t("menu.xml.xsdFolderInfo"), null, this::showXsdFolderInfo);
        MenuItem miXPath      = menuItem(I18n.t("menu.xml.xPath"), null, () -> withActive(s -> s.getController().showXPathDialog()));
        MenuItem miXslt       = menuItem(I18n.t("menu.xml.xslt"), null, () -> withActive(s -> s.getController().showXsltDialog()));
        MenuItem miCancelOp   = menuItem(I18n.t("menu.xml.cancelOperation"), "Esc", () -> withActive(s -> s.getController().cancelRunningOperation()));
        MenuItem miDiff       = menuItem(I18n.t("menu.xml.diff"), null, () -> withActive(s -> s.getController().compareWithFile()));
        MenuItem miDiffFolder = menuItem(I18n.t("menu.xml.diffFolder"), null, () -> withActive(s -> s.getController().compareFolders()));
        MenuItem miBatch      = menuItem(I18n.t("menu.xml.batchValidate"), null, () -> withActive(s -> s.getController().batchValidateFolder()));
        MenuItem miSearchFiles = menuItem(I18n.t("menu.xml.searchFiles"), null, () -> withActive(s -> s.getController().searchInFiles()));
        MenuItem miSample     = menuItem(I18n.t("menu.xml.sampleFromXsd"), null, () -> withActive(s -> s.getController().generateSampleFromXsd()));
        MenuItem miInfer      = menuItem(I18n.t("menu.xml.inferXsd"), null, () -> withActive(s -> s.getController().inferXsdFromDocument()));

        Menu menuConvert = new Menu(I18n.t("menu.xml.convert"));
        menuConvert.getItems().addAll(
            menuItem(I18n.t("menu.xml.toJson"), null, () -> withActive(s -> s.getController().convertToJson())),
            menuItem(I18n.t("menu.xml.fromJson"), null, () -> withActive(s -> s.getController().convertFromJson())),
            menuItem(I18n.t("menu.xml.toCsv"), null, () -> withActive(s -> s.getController().convertToCsv())),
            menuItem(I18n.t("menu.xml.fromCsv"), null, () -> withActive(s -> s.getController().convertCsvToXml()))
        );

        Menu menuXml = new Menu(I18n.t("menu.xml"));
        menuXml.getItems().addAll(
            miPretty, miMinify, miSortAttrs,
            new SeparatorMenuItem(),
            miXsdFolder, miXsdInfo,
            new SeparatorMenuItem(),
            miXsd, miLoadUrl,
            menuItem(I18n.t("explorer.title"), "Ctrl+Shift+X", () -> withActive(s -> s.getController().exploreSchema())),
            miValida, miBatch, new SeparatorMenuItem(), miPreview, miAttachments,
            new SeparatorMenuItem(),
            miXPath, miXslt, miDiff, miDiffFolder, miSearchFiles, miSample, miInfer,
            new SeparatorMenuItem(),
            menuItem(I18n.t("grid.title"), "Ctrl+Shift+T", () -> withActive(s -> s.getController().showTable())),
            menuConvert,
            miCancelOp
        );

        MenuItem miUpdate = menuItem(I18n.t("menu.help.checkUpdates"), null, this::checkForUpdatesManually);
        MenuItem miAbout  = menuItem(I18n.t("menu.help.about"), null, this::showAbout);
        Menu menuAiuto = new Menu(I18n.t("menu.help"));
        menuAiuto.getItems().addAll(miUpdate, new SeparatorMenuItem(), miAbout);

        refreshRecentMenu(recentMgr.getRecentFiles());
        updateXsdFolderStatus();
        MenuBar bar = new MenuBar(menuFile, menuModifica, menuVisualizza, menuXml, buildSettingsMenu(), menuAiuto);
        menuModifica.getItems().addFirst(menuItem(I18n.t("edit.palette"), "Ctrl+Shift+K", () -> palette(bar)));
        return bar;
    }

    private void palette(MenuBar bar) {
        Dialog<MenuItem> dialog = new Dialog<>();
        dialog.initOwner(stage);
        dialog.setTitle(I18n.t("edit.palette"));
        var field = new TextField();
        var results = new ListView<MenuItem>();
        var commands = bar.getMenus().stream().flatMap(menu -> menu.getItems().stream())
            .filter(item -> item.getOnAction() != null && item.isVisible() && !item.isDisable()
                && !(item instanceof CheckMenuItem) && !I18n.t("edit.palette").equals(item.getText())).toList();
        results.setCellFactory(list -> new ListCell<>() {
            @Override protected void updateItem(MenuItem item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty ? null : item.getParentMenu().getText() + "  ›  " + item.getText()
                    + (item.getAccelerator() == null ? "" : "    " + item.getAccelerator().getDisplayText()));
            }
        });
        Runnable filter = () -> {
            String term = field.getText().strip().toLowerCase(java.util.Locale.ROOT);
            results.getItems().setAll(commands.stream().filter(item ->
                item.getText().toLowerCase(java.util.Locale.ROOT).contains(term)).toList());
            results.getSelectionModel().selectFirst();
        };
        field.textProperty().addListener((o, a, b) -> filter.run());
        filter.run();
        field.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.DOWN) { results.requestFocus(); e.consume(); }
        });
        var pane = dialog.getDialogPane();
        pane.setContent(new VBox(8, field, results));
        pane.setPrefWidth(530);
        pane.getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        dialog.setResultConverter(button -> button == ButtonType.OK ? results.getSelectionModel().getSelectedItem() : null);
        results.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2) ((Button) pane.lookupButton(ButtonType.OK)).fire();
        });
        dialog.setOnShown(e -> field.requestFocus());
        dialog.showAndWait().ifPresent(MenuItem::fire);
    }

    // ──────────────────────────────────────────────
    // AGGIORNAMENTI
    // ──────────────────────────────────────────────

    /**
     * Controllo silenzioso all'avvio: parla solo se c'è davvero una versione nuova.
     * Al più una volta al giorno, e solo se l'utente non l'ha disattivato.
     */
    private void checkForUpdatesAtStartup() {
        if (!UpdateChecker.isAutoCheckEnabled() || !UpdateChecker.shouldCheckToday()) return;
        Thread.ofVirtual().start(() ->
            UpdateChecker.findNewerRelease().ifPresent(release ->
                Platform.runLater(() -> showUpdateDialog(release))));
    }

    /**
     * Controllo richiesto dal menu: qui l'esito va mostrato sempre, anche quando
     * non c'è niente di nuovo o la rete manca.
     */
    private void checkForUpdatesManually() {
        statusBar.setStatus(I18n.t("update.checking"));
        Thread.ofVirtual().start(() -> {
            var latest = UpdateChecker.fetchLatest();
            // Qualunque cosa accada, la barra di stato non resta su "Controllo…"
            Platform.runLater(() -> {
                statusBar.setStatus(I18n.t("status.ready"));
                if (latest.isEmpty()) {
                    Alert a = new Alert(Alert.AlertType.WARNING);
                    a.setTitle(I18n.t("update.failed.title"));
                    a.setHeaderText(I18n.t("update.failed.header"));
                    a.setContentText(I18n.t("update.failed.content"));
                    a.showAndWait();
                } else if (UpdateChecker.compareVersions(latest.get().version(), AppInfo.version()) > 0) {
                    showUpdateDialog(latest.get());
                } else {
                    Alert a = new Alert(Alert.AlertType.INFORMATION);
                    a.setTitle(I18n.t("update.upToDate.title"));
                    a.setHeaderText(I18n.t("update.upToDate.header"));
                    a.setContentText(I18n.t("update.upToDate.content", AppInfo.version()));
                    a.showAndWait();
                }
            });
        });
    }

    /** Mostra la nuova versione con le sue note e il collegamento al download. */
    private void showUpdateDialog(UpdateChecker.Release release) {
        Alert alert = new Alert(Alert.AlertType.INFORMATION);
        alert.initOwner(stage);
        alert.setTitle(I18n.t("update.available.title"));
        alert.setHeaderText(I18n.t("update.available.header", release.name(), AppInfo.version()));

        if (!release.notes().isBlank()) {
            TextArea notes = new TextArea(release.notes());
            notes.setEditable(false);
            notes.setWrapText(true);
            notes.setPrefRowCount(10);
            alert.getDialogPane().setContent(notes);
            alert.getDialogPane().setPrefWidth(620);
        }

        ButtonType btnDownload = new ButtonType(I18n.t("update.available.download"));
        ButtonType btnLater    = new ButtonType(I18n.t("update.available.later"), ButtonBar.ButtonData.CANCEL_CLOSE);
        alert.getButtonTypes().setAll(btnDownload, btnLater);

        alert.showAndWait().ifPresent(choice -> {
            if (choice == btnDownload && hostServices != null) {
                hostServices.showDocument(release.pageUrl());
            }
        });
    }

    /** Menu Impostazioni: lingua e controllo aggiornamenti. */
    private Menu buildSettingsMenu() {
        Menu menuLingua = new Menu(I18n.t("menu.settings.language"));
        ToggleGroup gruppo = new ToggleGroup();
        for (I18n.Language lang : I18n.AVAILABLE) {
            RadioMenuItem item = new RadioMenuItem(lang.label());
            item.setToggleGroup(gruppo);
            item.setSelected(lang.code().equals(I18n.getLanguage()));
            item.setOnAction(e -> changeLanguage(lang.code()));
            menuLingua.getItems().add(item);
        }
        CheckMenuItem miAutoUpdate = new CheckMenuItem(I18n.t("menu.settings.autoUpdate"));
        miAutoUpdate.setSelected(UpdateChecker.isAutoCheckEnabled());
        miAutoUpdate.setOnAction(e -> UpdateChecker.setAutoCheckEnabled(miAutoUpdate.isSelected()));
        miDark = new CheckMenuItem(I18n.t("menu.settings.darkTheme"));
        miDark.setSelected(darkTheme);
        miDark.setOnAction(e -> setDarkTheme(miDark.isSelected()));

        Menu menuSettings = new Menu(I18n.t("menu.settings"));
        var stats = new CheckMenuItem(I18n.t("usage.title"));
        stats.setSelected(UsageStats.enabled());
        stats.setOnAction(e -> {
            if (stats.isSelected()) {
                var prompt = new Alert(Alert.AlertType.CONFIRMATION, I18n.t("usage.details"),
                    ButtonType.CANCEL, ButtonType.OK);
                prompt.initOwner(stage);
                prompt.setHeaderText(I18n.t("usage.title"));
                stats.setSelected(prompt.showAndWait().orElse(ButtonType.CANCEL) == ButtonType.OK);
            }
            UsageStats.setEnabled(stats.isSelected());
        });
        menuSettings.getItems().addAll(menuLingua, new SeparatorMenuItem(), miDark, miAutoUpdate, stats);
        return menuSettings;
    }

    /** Cambia lingua e aggiorna subito l'interfaccia, senza riavviare. */
    private void changeLanguage(String code) {
        if (!I18n.setLanguage(code)) return;
        applyLanguage();
    }

    private void applyLanguage() {
        // Menu e toolbar si ricostruiscono da zero: è più semplice e sicuro che
        // rincorrere ogni etichetta, e la scena resta la stessa.
        root.setTop(new VBox(buildMenuBar(), buildToolBar()));
        panels.get(Panel.FILES).setSelected(workbench.getItems().contains(workspace));
        root.setLeft(activityBar());
        workspace.applyLanguage();
        refreshHome();
        setupAccelerators();
        statusBar.applyLanguage();

        for (Tab tab : tabPane.getTabs()) {
            if (tab.getUserData() instanceof EditorSession s) s.applyLanguage();
        }
        Tab selected = tabPane.getSelectionModel().getSelectedItem();
        if (selected != null) {
            updateWindowTitle(selected.getText());
            // Ogni sessione ha aggiornato la status bar condivisa: l'ultima
            // vince, quindi a fine giro va rinfrescata quella del tab attivo.
            if (selected.getUserData() instanceof EditorSession s) s.getController().refreshStatus();
        }
    }

    // ──────────────────────────────────────────────
    // TOOLBAR
    // ──────────────────────────────────────────────

    private ToolBar buildToolBar() {
        ToolBar bar = new ToolBar(
            toolBtn(Icons.NEW_TAB, I18n.t("toolbar.newTab"), this::newTab, I18n.t("tooltip.newTab")),
            toolBtn(Icons.OPEN, I18n.t("toolbar.open"), this::openFile, I18n.t("tooltip.open")),
            toolBtn(Icons.FOLDER, "", this::chooseFolder, I18n.t("work.open") + "  Ctrl+Shift+O"),
            toolBtn(Icons.SAVE, I18n.t("toolbar.save"), () -> withActive(s -> s.getController().saveFile()), I18n.t("tooltip.save")),
            new Separator(Orientation.VERTICAL),
            toolBtn(Icons.UNDO, "", () -> withActive(s -> s.getEditorPane().undo()), I18n.t("tooltip.undo")),
            toolBtn(Icons.REDO, "", () -> withActive(s -> s.getEditorPane().redo()), I18n.t("tooltip.redo")),
            new Separator(Orientation.VERTICAL),
            toolBtn(Icons.FORMAT, I18n.t("toolbar.prettyPrint"), () -> withActive(s -> s.getController().prettyPrint()), I18n.t("tooltip.prettyPrint")),
            toolBtn(Icons.SCHEMA, "", () -> withActive(s -> s.getController().loadXsd()), I18n.t("filechooser.loadXsd")),
            toolBtn(Icons.VALIDATE, I18n.t("toolbar.validate"), () -> withActive(s -> s.getController().validate()), I18n.t("tooltip.validate")),
            toolBtn(Icons.GRID, "", () -> withActive(s -> s.getController().showTable()), I18n.t("grid.title")),
            new Separator(Orientation.VERTICAL),
            toolBtn(Icons.FIND, I18n.t("toolbar.find"), () -> withActive(s -> s.getController().toggleSearch()), I18n.t("tooltip.find")),
            toolBtn(Icons.LINE, I18n.t("toolbar.line"), () -> withActive(s -> s.getController().showGoToLine()), I18n.t("tooltip.goToLine"))
        );
        bar.getStyleClass().add("main-toolbar");
        return bar;
    }

    private Button toolBtn(String iconPath, String text, Runnable action, String tooltip) {
        Button b = new Button(text, Icons.of(iconPath));
        b.setAccessibleText(tooltip);
        if (Icons.VALIDATE.equals(iconPath)) b.getStyleClass().add("primary-action");
        b.setTooltip(new Tooltip(tooltip));
        b.setOnAction(e -> action.run());
        b.getStyleClass().add("toolbar-btn");
        return b;
    }

    // ──────────────────────────────────────────────
    // NAVIGAZIONE TAB
    // ──────────────────────────────────────────────

    private void selectNextTab() {
        int count = tabPane.getTabs().size();
        if (count == 0) return;
        int idx = tabPane.getSelectionModel().getSelectedIndex();
        tabPane.getSelectionModel().select((idx + 1) % count);
    }

    private void selectPrevTab() {
        int count = tabPane.getTabs().size();
        if (count == 0) return;
        int idx = tabPane.getSelectionModel().getSelectedIndex();
        tabPane.getSelectionModel().select((idx - 1 + count) % count);
    }

    // ──────────────────────────────────────────────
    // ACCELERATORI
    // ──────────────────────────────────────────────

    private void setupAccelerators() {
        var acc = stage.getScene().getAccelerators();
        acc.put(new KeyCodeCombination(KeyCode.T, KeyCombination.CONTROL_DOWN),                             () -> newTab());
        acc.put(new KeyCodeCombination(KeyCode.W, KeyCombination.CONTROL_DOWN),                             this::closeCurrentTab);
        acc.put(new KeyCodeCombination(KeyCode.N, KeyCombination.CONTROL_DOWN),                             () -> withActive(s -> s.getController().newFile()));
        acc.put(new KeyCodeCombination(KeyCode.O, KeyCombination.CONTROL_DOWN),                             this::openFile);
        acc.put(new KeyCodeCombination(KeyCode.S, KeyCombination.CONTROL_DOWN),                             () -> withActive(s -> s.getController().saveFile()));
        acc.put(new KeyCodeCombination(KeyCode.S, KeyCombination.CONTROL_DOWN, KeyCombination.SHIFT_DOWN),  () -> withActive(s -> s.getController().saveFileAs()));
        acc.put(new KeyCodeCombination(KeyCode.P, KeyCombination.CONTROL_DOWN),                             () -> withActive(s -> s.getController().prettyPrint()));
        acc.put(new KeyCodeCombination(KeyCode.E, KeyCombination.CONTROL_DOWN),                             () -> withActive(s -> s.getController().validate()));
        acc.put(new KeyCodeCombination(KeyCode.F, KeyCombination.CONTROL_DOWN),                             () -> withActive(s -> s.getController().toggleSearch()));
        acc.put(new KeyCodeCombination(KeyCode.H, KeyCombination.CONTROL_DOWN),                             () -> withActive(s -> s.getController().toggleReplace()));
        acc.put(new KeyCodeCombination(KeyCode.M, KeyCombination.CONTROL_DOWN, KeyCombination.SHIFT_DOWN), () -> withActive(s -> s.getController().selectMatchingTag()));
        acc.put(new KeyCodeCombination(KeyCode.F, KeyCombination.CONTROL_DOWN, KeyCombination.SHIFT_DOWN), () -> withActive(s -> s.getController().formatSelection()));
        acc.put(new KeyCodeCombination(KeyCode.SPACE, KeyCombination.CONTROL_DOWN), () -> withActive(s -> s.getController().requestCompletion()));
        acc.put(new KeyCodeCombination(KeyCode.P, KeyCombination.CONTROL_DOWN, KeyCombination.SHIFT_DOWN), () -> withActive(s -> s.getController().minify()));
        acc.put(new KeyCodeCombination(KeyCode.EQUALS, KeyCombination.CONTROL_DOWN),                        () -> applyZoom(1.0));
        acc.put(new KeyCodeCombination(KeyCode.ADD, KeyCombination.CONTROL_DOWN),                           () -> applyZoom(1.0));
        acc.put(new KeyCodeCombination(KeyCode.MINUS, KeyCombination.CONTROL_DOWN),                         () -> applyZoom(-1.0));
        acc.put(new KeyCodeCombination(KeyCode.SUBTRACT, KeyCombination.CONTROL_DOWN),                      () -> applyZoom(-1.0));
        acc.put(new KeyCodeCombination(KeyCode.DIGIT0, KeyCombination.CONTROL_DOWN),                        this::resetZoom);
        acc.put(new KeyCodeCombination(KeyCode.G, KeyCombination.CONTROL_DOWN),                             () -> withActive(s -> s.getController().showGoToLine()));
        acc.put(new KeyCodeCombination(KeyCode.A, KeyCombination.CONTROL_DOWN),                             () -> withActive(s -> s.getEditorPane().selectAll()));
        acc.put(new KeyCodeCombination(KeyCode.ESCAPE), () -> {
            if (activeSession() != null) activeSession().getController().cancelRunningOperation();
        });
        acc.put(new KeyCodeCombination(KeyCode.TAB, KeyCombination.CONTROL_DOWN),                           this::selectNextTab);
        acc.put(new KeyCodeCombination(KeyCode.TAB, KeyCombination.CONTROL_DOWN, KeyCombination.SHIFT_DOWN),this::selectPrevTab);
    }

    // ──────────────────────────────────────────────
    // XSD FOLDER INFO
    // ──────────────────────────────────────────────

    private void showXsdFolderInfo() {
        if (!xsdFolderMgr.isConfigured()) {
            Alert a = new Alert(Alert.AlertType.INFORMATION);
            a.setTitle(I18n.t("dialog.xsdFolder.title"));
            a.setHeaderText(I18n.t("dialog.xsdFolder.noneHeader"));
            a.setContentText(I18n.t("dialog.xsdFolder.noneContent"));
            a.showAndWait();
            return;
        }
        var schemas = xsdFolderMgr.listAvailableSchemas();
        String list = schemas.isEmpty()
            ? I18n.t("dialog.xsdFolder.empty")
            : schemas.stream()
                .map(p -> "  • " + p.getFileName())
                .reduce("", (a, b) -> a + "\n" + b);

        Alert a = new Alert(Alert.AlertType.INFORMATION);
        a.setTitle(I18n.t("dialog.xsdFolder.title"));
        a.setHeaderText(I18n.t("dialog.xsdFolder.header", xsdFolderMgr.getXsdFolder().orElseThrow()));
        a.setContentText(I18n.t("dialog.xsdFolder.content", schemas.size()) + list);
        a.getDialogPane().setPrefWidth(520);
        a.showAndWait();
    }

    private void showAbout() {
        javafx.scene.control.Label lDev     = new javafx.scene.control.Label(I18n.t("dialog.about.developer"));
        javafx.scene.control.Label lAzienda = new javafx.scene.control.Label(I18n.t("dialog.about.company"));
        javafx.scene.control.Label lSito    = new javafx.scene.control.Label(I18n.t("dialog.about.website"));
        javafx.scene.control.Hyperlink link = new javafx.scene.control.Hyperlink("www.touchinformatica.it");
        link.setOnAction(e -> {
            if (hostServices != null)
                hostServices.showDocument("https://www.touchinformatica.it");
        });
        javafx.scene.layout.HBox siteRow = new javafx.scene.layout.HBox(lSito, link);
        siteRow.setAlignment(javafx.geometry.Pos.CENTER_LEFT);

        javafx.scene.layout.VBox content = new javafx.scene.layout.VBox(6, lDev, lAzienda, siteRow);
        content.setPadding(new javafx.geometry.Insets(10, 0, 0, 0));

        Dialog<Void> dlg = new Dialog<>();
        dlg.setTitle(I18n.t("dialog.about.title"));
        dlg.setHeaderText(AppInfo.nameAndVersion());
        dlg.getDialogPane().setContent(content);
        dlg.getDialogPane().setPrefWidth(380);
        dlg.getDialogPane().getButtonTypes().add(ButtonType.OK);
        dlg.showAndWait();
    }

    private void updateXsdFolderStatus() {
        xsdFolderMgr.getXsdFolder().ifPresent(f -> {
            int n = xsdFolderMgr.listAvailableSchemas().size();
            statusBar.setStatus(I18n.t("status.xsdFolder", f.getFileName(), n));
        });
    }

    // ──────────────────────────────────────────────
    // FILE RECENTI
    // ──────────────────────────────────────────────

    public void refreshRecentMenu(List<Path> recents) {
        if (menuRecenti == null) return;
        menuRecenti.getItems().clear();
        if (recents.isEmpty()) {
            menuRecenti.getItems().add(new MenuItem(I18n.t("menu.file.recent.none")));
            return;
        }
        for (Path p : recents) {
            MenuItem mi = new MenuItem(p.getFileName() + "   " + p.getParent());
            mi.setOnAction(e -> openPathFromRecent(p));
            menuRecenti.getItems().add(mi);
        }
        menuRecenti.getItems().add(new SeparatorMenuItem());
        MenuItem clear = new MenuItem(I18n.t("menu.file.recent.clear"));
        clear.setOnAction(e -> { recentMgr.clear(); onFilesChanged(List.of()); });
        menuRecenti.getItems().add(clear);
    }

    // ──────────────────────────────────────────────
    // HELPERS
    // ──────────────────────────────────────────────

    private void updateWindowTitle(String tabTitle) {
        String clean = tabTitle.startsWith("* ") ? tabTitle.substring(2) : tabTitle;
        stage.setTitle("XmlEditor — " + clean);
    }

    private MenuItem menuItem(String label, String accel, Runnable action) {
        MenuItem mi = new MenuItem(label);
        if (accel != null) mi.setAccelerator(KeyCombination.keyCombination(accel));
        mi.setOnAction(e -> action.run());
        return mi;
    }

    public void show() {
        stage.show();
        UsageStats.onLaunch();
        checkForUpdatesAtStartup();
    }
}
