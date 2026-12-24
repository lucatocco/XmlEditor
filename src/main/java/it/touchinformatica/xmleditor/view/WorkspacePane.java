package it.touchinformatica.xmleditor.view;

import it.touchinformatica.xmleditor.util.I18n;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.*;
import javafx.util.Duration;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;

/** Un progetto è una cartella locale: nessun file di configurazione nel progetto. */
final class WorkspacePane extends VBox {
    record Entry(Path path, boolean directory) {
        String name() { return path.getFileName() == null ? path.toString() : path.getFileName().toString(); }
    }
    private static final Comparator<Entry> ORDER = Comparator.comparing(Entry::directory).reversed()
        .thenComparing(Entry::name, String.CASE_INSENSITIVE_ORDER).thenComparing(Entry::name);
    private final TreeView<Entry> tree = new TreeView<>();
    private final TextField search = new TextField();
    private final Label title = new Label();
    private final Label info = new Label();
    private final Button refresh = new Button("", Icons.of(Icons.REFRESH));
    private final Button close = new Button("", Icons.of(Icons.CLOSE));
    private final PauseTransition debounce = new PauseTransition(Duration.millis(230));
    private final Consumer<Path> open;
    private Path folder;
    private long generation;
    private Thread searchTask;

    WorkspacePane(Consumer<Path> open, Runnable onClose) {
        this.open = open;
        getStyleClass().add("workspace");
        setMinWidth(225);
        setPrefWidth(260);
        title.getStyleClass().add("panel-title");
        title.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(title, Priority.ALWAYS);
        var header = new HBox(2, title, refresh, close);
        header.setAlignment(Pos.CENTER_LEFT);
        for (Button b : List.of(refresh, close)) b.getStyleClass().add("toolbar-btn");
        refresh.setOnAction(e -> reload());
        close.setOnAction(e -> onClose.run());
        search.textProperty().addListener((o, a, b) -> {
            cancel();
            debounce.playFromStart();
        });
        debounce.setOnFinished(e -> reload());
        tree.setFixedCellSize(29);
        tree.setCellFactory(view -> new TreeCell<>() {
            @Override protected void updateItem(Entry entry, boolean empty) {
                super.updateItem(entry, empty);
                if (empty || entry == null) {
                    setText(null); setGraphic(null); setTooltip(null);
                    return;
                }
                setText(tree.isShowRoot() || folder == null ? entry.name() : folder.relativize(entry.path()).toString());
                setGraphic(Icons.of(entry.directory() ? Icons.FOLDER : Icons.SCHEMA));
                setTooltip(new Tooltip(entry.path().toString()));
            }
        });
        tree.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2 && e.getButton() == MouseButton.PRIMARY
                    && e.getTarget() instanceof javafx.scene.Node node) {
                while (node != null && !(node instanceof TreeCell<?>)) node = node.getParent();
                if (node instanceof TreeCell<?> c && c.getItem() instanceof Entry item && !item.directory())
                    open.accept(item.path());
            }
        });
        tree.setOnKeyPressed(e -> {
            if (e.getCode() != KeyCode.ENTER) return;
            var item = tree.getSelectionModel().getSelectedItem();
            if (item == null || item.getValue() == null) return;
            if (item.getValue().directory()) item.setExpanded(!item.isExpanded());
            else open.accept(item.getValue().path());
            e.consume();
        });
        info.getStyleClass().add("workspace-info");
        info.managedProperty().bind(info.visibleProperty());
        info.setVisible(false);
        VBox.setVgrow(tree, Priority.ALWAYS);
        getChildren().addAll(header, search, info, tree);
        applyLanguage();
    }

    void applyLanguage() {
        title.setText(I18n.t("work.files"));
        title.setTooltip(new Tooltip(title.getText()));
        search.setPromptText(I18n.t("work.search"));
        refresh.setTooltip(new Tooltip(I18n.t("work.refresh")));
        close.setTooltip(new Tooltip(I18n.t("work.close")));
    }

    Path folder() { return folder; }

    void setFolder(Path path) {
        folder = path;
        search.clear();
        reload();
    }

    private void cancel() {
        generation++;
        debounce.stop();
        if (searchTask != null) searchTask.interrupt();
    }

    private void reload() {
        cancel();
        info.setVisible(false);
        tree.setRoot(null);
        if (folder == null) return;
        String term = search.getText().strip().toLowerCase(Locale.ROOT);
        tree.setShowRoot(term.isEmpty());
        TreeItem<Entry> root = new TreeItem<>(new Entry(folder, true));
        tree.setRoot(root);
        root.setExpanded(true);
        searchTask = load(root, term);
    }

    private Thread load(TreeItem<Entry> parent, String term) {
        long token = generation;
        Path base = parent.getValue().path();
        return Thread.ofVirtual().start(() -> {
            try {
                List<Entry> entries = list(base, term);
                Platform.runLater(() -> {
                    if (token != generation) return;
                    parent.getChildren().setAll(entries.stream().limit(term.isEmpty() ? Long.MAX_VALUE : 300)
                        .map(this::branch).toList());
                    if (!term.isEmpty() || parent == tree.getRoot() && entries.isEmpty()) {
                        info.setTooltip(null);
                        info.setText(entries.isEmpty() ? I18n.t("search.noResults")
                            : entries.size() > 300 ? "300+" : String.valueOf(entries.size()));
                        info.setVisible(true);
                    }
                });
            } catch (IOException | java.io.UncheckedIOException | SecurityException ex) {
                Platform.runLater(() -> {
                    if (token != generation) return;
                    parent.getChildren().clear();
                    info.setText(I18n.t("log.openError", ex.getMessage()));
                    info.setTooltip(new Tooltip(info.getText()));
                    info.setVisible(true);
                });
            }
        });
    }

    private TreeItem<Entry> branch(Entry entry) {
        TreeItem<Entry> item = new TreeItem<>(entry);
        if (entry.directory()) {
            item.getChildren().add(new TreeItem<>());
            item.expandedProperty().addListener((o, was, expanded) -> {
                if (expanded && item.getChildren().size() == 1 && item.getChildren().getFirst().getValue() == null)
                    load(item, "");
            });
        }
        return item;
    }

    static List<Entry> list(Path base, String term) throws IOException {
        List<Entry> entries = new ArrayList<>();
        boolean recursive = !term.isEmpty();
        Files.walkFileTree(base, EnumSet.noneOf(FileVisitOption.class), recursive ? Integer.MAX_VALUE : 1,
            new SimpleFileVisitor<>() {
                @Override public FileVisitResult preVisitDirectory(Path dir, java.nio.file.attribute.BasicFileAttributes attrs) {
                    return Thread.currentThread().isInterrupted() ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
                }
                @Override public FileVisitResult visitFile(Path file, java.nio.file.attribute.BasicFileAttributes attrs) {
                    if (Thread.currentThread().isInterrupted()) return FileVisitResult.TERMINATE;
                    if (attrs.isDirectory() || attrs.isRegularFile()
                            && file.getFileName().toString().toLowerCase(Locale.ROOT).contains(term))
                        entries.add(new Entry(file, attrs.isDirectory()));
                    return recursive && entries.size() > 300 ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
                }
                @Override public FileVisitResult visitFileFailed(Path file, IOException error) throws IOException {
                    if (file.equals(base)) throw error;
                    return FileVisitResult.CONTINUE;
                }
            });
        entries.sort(ORDER);
        return entries;
    }
}
