package it.touchinformatica.xmleditor.view;

import it.touchinformatica.xmleditor.service.TableExport;
import it.touchinformatica.xmleditor.service.XmlTable;
import it.touchinformatica.xmleditor.service.XmlTable.Row;
import it.touchinformatica.xmleditor.util.I18n;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.collections.FXCollections;
import javafx.collections.transformation.FilteredList;
import javafx.collections.transformation.SortedList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.input.*;
import javafx.scene.layout.*;
import javafx.stage.*;

import java.io.File;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

/** Le righe mantengono la loro identità XML attraverso filtri e ordinamento. */
public final class XmlTableWindow {
    private final Stage stage = new Stage();
    private final TableView<Row> table = new TableView<>();
    private final ComboBox<XmlTable.Group> groups = new ComboBox<>();
    private final ComboBox<String> column = new ComboBox<>();
    private final TextField query = new TextField();
    private final Label status = new Label();
    private final Button apply = new Button(I18n.t("grid.apply"));
    private final Button xlsx = new Button("Excel (.xlsx)…");
    private final Button csv = new Button("CSV…");
    private final BorderPane root = new BorderPane(table);
    private final XmlTable model;
    private FilteredList<Row> filtered;
    private SortedList<Row> sorted;
    private int total;
    private boolean busy;

    public XmlTableWindow(Window owner, XmlTable model, Predicate<String> accept) {
        this.model = model;
        stage.initOwner(owner);
        stage.initModality(Modality.WINDOW_MODAL);
        stage.setTitle(I18n.t("grid.title"));
        groups.getItems().setAll(model.groups());
        groups.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(groups, Priority.ALWAYS);
        query.setPromptText(I18n.t("grid.filter"));
        HBox.setHgrow(query, Priority.ALWAYS);
        column.setPrefWidth(215);
        var clear = new Button("×");
        clear.setOnAction(e -> query.clear());
        var paths = bar(new Label(I18n.t("grid.rows")), groups, xlsx, csv);
        var filters = bar(column, query, clear);
        root.setTop(new VBox(9, paths, filters));
        BorderPane.setMargin(table, new Insets(12, 0, 12, 0));
        var cancel = new Button(I18n.t("dialog.cancel"));
        cancel.setOnAction(e -> close());
        var space = new Region();
        HBox.setHgrow(space, Priority.ALWAYS);
        root.setBottom(bar(status, space, cancel, apply));
        root.setPadding(new Insets(14));
        table.setEditable(true);
        table.getSelectionModel().setCellSelectionEnabled(true);
        table.setPlaceholder(new Label(I18n.t("grid.empty")));
        table.setFixedCellSize(31);
        table.setOnKeyPressed(e -> {
            if (table.getEditingCell() != null) return;
            if (e.getCode() == KeyCode.C && e.isShortcutDown()) {
                var pos = table.getFocusModel().getFocusedCell();
                if (pos.getRow() < 0 || pos.getColumn() < 0) return;
                var item = pos.getTableColumn().getCellData(pos.getRow());
                if (item != null) {
                    var data = new ClipboardContent();
                    data.putString(item.toString());
                    Clipboard.getSystemClipboard().setContent(data);
                    e.consume();
                }
            }
        });
        column.setOnAction(e -> filter());
        query.textProperty().addListener((o, old, text) -> filter());
        groups.valueProperty().addListener((o, old, group) -> load(group));
        xlsx.setOnAction(e -> export("xlsx"));
        csv.setOnAction(e -> export("csv"));
        apply.setDisable(true);
        apply.setOnAction(e -> {
            try {
                if (accept.test(model.apply())) stage.close();
                else error(I18n.t("grid.stale"));
            } catch (IllegalArgumentException ex) { error(ex.getMessage()); }
        });
        stage.setOnCloseRequest(e -> { e.consume(); close(); });
        stage.setScene(new Scene(root, 990, 615));
        MainStage.inheritTheme(owner, stage);
        stage.setMinWidth(690);
        stage.setMinHeight(350);
        stage.show();
        groups.getSelectionModel().selectFirst();
    }

    private static HBox bar(javafx.scene.Node... nodes) {
        var bar = new HBox(9, nodes);
        bar.setAlignment(Pos.CENTER_LEFT);
        return bar;
    }

    private void close() {
        if (busy) return;
        if (model.changeCount() > 0) {
            var alert = new Alert(Alert.AlertType.CONFIRMATION, I18n.t("grid.discard"), ButtonType.YES, ButtonType.NO);
            alert.initOwner(stage);
            alert.setHeaderText(null);
            if (alert.showAndWait().orElse(ButtonType.NO) != ButtonType.YES) return;
        }
        stage.close();
    }

    private void error(String message) {
        var alert = new Alert(Alert.AlertType.ERROR, message);
        alert.initOwner(stage);
        alert.setHeaderText(I18n.t("grid.title"));
        alert.showAndWait();
    }

    private void busy(boolean value) {
        busy = value;
        root.setDisable(value);
        if (value) status.setText("…");
    }

    private void load(XmlTable.Group group) {
        if (group == null || busy) return;
        busy(true);
        if (sorted != null) sorted.comparatorProperty().unbind();
        filtered = null;
        table.setItems(FXCollections.observableArrayList());
        table.getColumns().clear();
        query.clear();
        column.getItems().setAll(I18n.t("grid.all"));
        column.getSelectionModel().selectFirst();
        Thread.ofVirtual().start(() -> {
            try {
                XmlTable.Sheet sheet = model.sheet(group);
                Platform.runLater(() -> display(sheet));
            } catch (RuntimeException e) {
                Platform.runLater(() -> {
                    busy(false);
                    csv.setDisable(true);
                    xlsx.setDisable(true);
                    status.setText(e instanceof IllegalArgumentException ? I18n.t("grid.wide") : e.toString());
                });
            }
        });
    }

    private void display(XmlTable.Sheet sheet) {
        column.getItems().addAll(sheet.columns());
        var number = new TableColumn<Row, Integer>("#");
        number.setCellValueFactory(c -> new ReadOnlyObjectWrapper<>(c.getValue().number()));
        number.setPrefWidth(68);
        number.setEditable(false);
        number.setReorderable(false);
        table.getColumns().add(number);
        for (String key : sheet.columns()) {
            var col = new TableColumn<Row, String>(key);
            col.setCellValueFactory(c -> new ReadOnlyObjectWrapper<>(c.getValue().value(key)));
            col.setComparator(XmlTable::compare);
            col.setPrefWidth(Math.clamp(key.length() * 9 + 45, 145, 325));
            col.setCellFactory(c -> new ValueCell(key));
            table.getColumns().add(col);
        }
        total = sheet.rows().size();
        filtered = new FilteredList<>(FXCollections.observableArrayList(sheet.rows()));
        sorted = new SortedList<>(filtered);
        sorted.comparatorProperty().bind(table.comparatorProperty());
        table.setItems(sorted);
        busy(false);
        filter();
    }

    private void filter() {
        if (filtered == null) return;
        String col = column.getSelectionModel().getSelectedIndex() > 0 ? column.getValue() : null;
        String term = query.getText().toLowerCase(Locale.ROOT);
        filtered.setPredicate(row -> row.matches(col, term));
        status.setText(I18n.t("grid.count", filtered.size(), total, model.changeCount()));
        apply.setDisable(model.changeCount() == 0);
        csv.setDisable(filtered.isEmpty());
        xlsx.setDisable(filtered.isEmpty());
    }

    private void export(String format) {
        FileChooser chooser = new FileChooser();
        chooser.setInitialFileName("XML." + format);
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter(format.toUpperCase(Locale.ROOT), "*." + format));
        File file = chooser.showSaveDialog(stage);
        if (file == null) return;
        if (!file.getName().toLowerCase(Locale.ROOT).endsWith("." + format)) { error("*." + format); return; }
        var columns = table.getColumns().stream().skip(1).map(TableColumn::getText).toList();
        var rows = List.copyOf(sorted);
        busy(true);
        Thread.ofVirtual().start(() -> {
            try {
                TableExport.save(file.toPath(), columns, rows);
                Platform.runLater(() -> status.setText(I18n.t("log.saved", file.getName())));
            } catch (Exception e) {
                Platform.runLater(() -> { filter(); error(e.getMessage()); });
            } finally { Platform.runLater(() -> busy(false)); }
        });
    }

    private final class ValueCell extends TableCell<Row, String> {
        private final String key;
        private XmlTable.Cell editing;
        private TextField field;

        ValueCell(String key) { this.key = key; }

        private XmlTable.Cell cell() {
            Row row = getTableRow() == null ? null : getTableRow().getItem();
            return row == null ? null : row.cells().get(key);
        }

        @Override protected void updateItem(String value, boolean empty) {
            super.updateItem(value, empty);
            if (isEditing()) return;
            XmlTable.Cell cell = empty ? null : cell();
            setGraphic(null);
            String display = cell == null ? "—" : cell.value();
            if (display.length() > 1024) display = display.substring(0, 1024) + "…";
            setText(empty ? null : display.replace('\n', ' '));
            setStyle(cell == null || !cell.editable() ? "-fx-opacity: 0.55;"
                : cell.changed() ? "-fx-font-weight: bold; -fx-border-color: #168879;" : "");
        }

        @Override public void startEdit() {
            XmlTable.Cell target = cell();
            if (target == null || !target.editable()) return;
            super.startEdit();
            if (!isEditing()) return;
            editing = target;
            if (target.value().length() > 1024 || target.value().matches("(?s).*[\\r\\n\\t].*")) {
                var dialog = new Dialog<String>();
                dialog.initOwner(stage);
                dialog.setTitle(key);
                var area = new TextArea(target.value());
                dialog.getDialogPane().setContent(area);
                dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
                dialog.setResultConverter(b -> b == ButtonType.OK ? area.getText() : null);
                dialog.showAndWait().ifPresentOrElse(this::finish, this::cancelEdit);
                return;
            }
            field = new TextField(target.value());
            field.setOnAction(e -> finish(field.getText()));
            field.setOnKeyPressed(e -> {
                if (e.getCode() == KeyCode.ESCAPE) { cancelEdit(); e.consume(); }
            });
            field.focusedProperty().addListener((o, old, focused) -> {
                if (!focused && editing != null) finish(field.getText());
            });
            setText(null);
            setGraphic(field);
            field.requestFocus();
            field.selectAll();
        }

        private void finish(String value) {
            if (editing == null) return;
            var target = editing;
            editing = null;
            try {
                target.set(value);
                super.commitEdit(value);
                setGraphic(null);
                setText(value);
                table.refresh();
                filter();
            } catch (IllegalArgumentException ex) {
                cancelEdit();
                error(ex.getMessage());
            }
        }

        @Override public void cancelEdit() {
            editing = null;
            super.cancelEdit();
            setGraphic(null);
            setText(getItem());
        }
    }
}
