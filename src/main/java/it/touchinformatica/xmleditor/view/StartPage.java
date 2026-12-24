package it.touchinformatica.xmleditor.view;

import it.touchinformatica.xmleditor.util.AppInfo;
import it.touchinformatica.xmleditor.util.I18n;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

/** Pagina iniziale senza documento fittizio né cronologia di modifica. */
final class StartPage extends ScrollPane {
    StartPage(Runnable create, Runnable browse, Runnable folder, List<Path> projects, List<Path> files,
              Consumer<Path> openProject, Consumer<Path> openFile, Runnable clearProjects) {
        getStyleClass().add("start-page");
        setFitToWidth(true);
        setFitToHeight(true);
        var mark = new StackPane(Icons.of(Icons.CODE));
        mark.getStyleClass().add("brand-mark");
        var product = new Label(AppInfo.name());
        product.getStyleClass().add("product");
        var version = new Label("v" + AppInfo.version());
        version.getStyleClass().add("version");
        var heading = new HBox(14, mark, product, version);
        heading.setAlignment(Pos.CENTER_LEFT);
        var actions = new TilePane(12, 12,
            action("menu.file.newDocument", Icons.NEW_TAB, "Ctrl+T", create),
            action("toolbar.open", Icons.SCHEMA, "Ctrl+O", browse),
            action("work.open", Icons.FOLDER, "Ctrl+Shift+O", folder));
        actions.setPrefColumns(3);
        var columns = new GridPane();
        columns.setHgap(32);
        for (int i = 0; i < 2; i++) {
            var column = new ColumnConstraints();
            column.setPercentWidth(50);
            columns.getColumnConstraints().add(column);
        }
        columns.add(recent("work.projects", projects, Icons.FOLDER, openProject, clearProjects), 0, 0);
        columns.add(recent("menu.file.recent", files, Icons.SCHEMA, openFile, null), 1, 0);
        var hint = new Label(I18n.t("work.drop"));
        hint.getStyleClass().add("start-hint");
        hint.setWrapText(true);
        var content = new VBox(26, heading, actions, columns, hint);
        content.setMaxSize(830, USE_PREF_SIZE);
        var center = new StackPane(content);
        center.setPadding(new Insets(36));
        setContent(center);
    }

    private static Button action(String key, String icon, String shortcut, Runnable run) {
        var title = new Label(I18n.t(key));
        var keys = new Label(shortcut);
        keys.getStyleClass().add("muted");
        var graphic = new HBox(12, Icons.of(icon), new VBox(4, title, keys));
        graphic.setAlignment(Pos.CENTER_LEFT);
        var button = new Button("", graphic);
        button.setPrefWidth(265);
        button.setAccessibleText(title.getText());
        button.getStyleClass().add("start-action");
        button.setOnAction(e -> run.run());
        return button;
    }

    private static VBox recent(String key, List<Path> paths, String icon, Consumer<Path> open, Runnable clear) {
        var heading = new Label(I18n.t(key));
        heading.getStyleClass().add("recent-title");
        var header = new HBox(8, heading);
        header.setAlignment(Pos.CENTER_LEFT);
        if (clear != null && !paths.isEmpty()) {
            var link = new Hyperlink(I18n.t("menu.file.recent.clear"));
            link.setOnAction(e -> clear.run());
            header.getChildren().add(link);
        }
        var box = new VBox(4, header);
        box.setAlignment(Pos.TOP_LEFT);
        box.setMinWidth(0);
        if (paths.isEmpty()) {
            var empty = new Label(I18n.t("menu.file.recent.none"));
            empty.getStyleClass().add("muted");
            box.getChildren().add(empty);
        }
        for (var path : paths) {
            var name = new Label(path.getFileName() == null ? path.toString() : path.getFileName().toString());
            var parent = new Label(path.getParent() == null ? "" : path.getParent().toString());
            parent.getStyleClass().add("muted");
            parent.setTextOverrun(OverrunStyle.LEADING_ELLIPSIS);
            var text = new VBox(3, name, parent);
            text.setMinWidth(0);
            var row = new HBox(12, Icons.of(icon), text);
            row.setAlignment(Pos.CENTER_LEFT);
            row.setMinWidth(0);
            var button = new Button("", row);
            button.setAccessibleText(path.toString());
            button.setTooltip(new Tooltip(path.toString()));
            button.setMinWidth(0);
            button.setMaxWidth(Double.MAX_VALUE);
            button.getStyleClass().add("recent-entry");
            button.setOnAction(e -> open.accept(path));
            box.getChildren().add(button);
        }
        return box;
    }
}
