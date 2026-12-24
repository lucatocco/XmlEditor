package it.touchinformatica.xmleditor.view;

import it.touchinformatica.xmleditor.service.SchemaExplorer;
import it.touchinformatica.xmleditor.service.SchemaExplorer.Entry;
import it.touchinformatica.xmleditor.util.I18n;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.util.*;

/** Albero delle dichiarazioni, con collegamenti ai tipi e cronologia. */
public final class SchemaWindow {
    private final Map<Entry, TreeItem<Entry>> items = new LinkedHashMap<>();
    private final Deque<TreeItem<Entry>> history = new ArrayDeque<>();
    private final TreeView<Entry> tree = new TreeView<>(new TreeItem<>());
    private final Button back = new Button("←");
    private final Label matches = new Label();
    private final TextField search = new TextField();
    private List<TreeItem<Entry>> results = List.of();
    private int index;

    public SchemaWindow(Window owner, SchemaExplorer model) {
        Stage stage = new Stage();
        stage.initOwner(owner);
        stage.setTitle(I18n.t("explorer.title") + " — " + model.roots().getFirst());
        tree.setShowRoot(false);
        tree.getRoot().setExpanded(true);
        for (Entry file : model.roots()) tree.getRoot().getChildren().add(branch(file));
        var details = new TextArea();
        details.setWrapText(true);
        details.setEditable(false);
        var links = new FlowPane(6, 4);
        var scroll = new ScrollPane(links);
        scroll.setFitToWidth(true);
        scroll.setMaxHeight(115);
        scroll.managedProperty().bind(scroll.visibleProperty());
        var right = new BorderPane(details, scroll, null, null, null);
        tree.getSelectionModel().selectedItemProperty().addListener((o, old, selected) -> {
            if (selected == null || selected.getValue() == null) return;
            Entry entry = selected.getValue();
            details.setText(entry.details());
            links.getChildren().clear();
            model.links(entry).forEach((label, target) -> {
                var link = new Hyperlink(label);
                link.setOnAction(e -> go(items.get(target), true));
                links.getChildren().add(link);
            });
            scroll.setVisible(!links.getChildren().isEmpty());
        });
        back.setAccessibleText(I18n.t("explorer.back"));
        back.setTooltip(new Tooltip(I18n.t("explorer.back")));
        back.setDisable(true);
        back.setOnAction(e -> go(history.pop(), false));
        search.setPromptText(I18n.t("explorer.search"));
        HBox.setHgrow(search, Priority.ALWAYS);
        var next = new Button("↓");
        var prev = new Button("↑");
        next.setOnAction(e -> find(1));
        prev.setOnAction(e -> find(-1));
        search.setOnAction(e -> find(1));
        search.textProperty().addListener((o, old, value) -> {
            String query = value.strip().toLowerCase(Locale.ROOT);
            results = query.isEmpty() ? List.of() : items.values().stream()
                .filter(item -> item.getValue().toString().toLowerCase(Locale.ROOT).contains(query)).toList();
            index = -1;
            matches.setText(query.isEmpty() ? "" : "0 / " + results.size());
            find(1);
        });
        var split = new SplitPane(tree, right);
        split.setDividerPositions(0.55);
        var root = new VBox(10, new HBox(8, back, search, matches, prev, next), split);
        VBox.setVgrow(split, Priority.ALWAYS);
        root.setPadding(new Insets(12));
        if (!model.unavailable().isEmpty()) {
            var warnings = new TextArea(String.join("\n", model.unavailable()));
            warnings.setEditable(false);
            warnings.setPrefRowCount(3);
            var pane = new TitledPane(I18n.t("explorer.skipped") + " (" + model.unavailable().size() + ")", warnings);
            pane.setExpanded(false);
            root.getChildren().add(pane);
        }
        stage.setScene(new Scene(root, 940, 620));
        MainStage.inheritTheme(owner, stage);
        go(tree.getRoot().getChildren().getFirst(), false);
        stage.show();
    }

    private TreeItem<Entry> branch(Entry entry) {
        var item = new TreeItem<>(entry);
        items.put(entry, item);
        for (Entry child : entry.children()) item.getChildren().add(branch(child));
        return item;
    }

    private void find(int direction) {
        if (results.isEmpty()) return;
        index = Math.floorMod(index + direction, results.size());
        matches.setText((index + 1) + " / " + results.size());
        go(results.get(index), false);
    }

    private void go(TreeItem<Entry> item, boolean remember) {
        var current = tree.getSelectionModel().getSelectedItem();
        if (remember && current != null && item != current) history.push(current);
        back.setDisable(history.isEmpty());
        for (var parent = item; parent != null; parent = parent.getParent()) parent.setExpanded(true);
        tree.getSelectionModel().select(item);
        tree.scrollTo(tree.getRow(item));
    }
}
