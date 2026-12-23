package it.touchinformatica.xmleditor.view;

import it.touchinformatica.xmleditor.service.XmlService;
import it.touchinformatica.xmleditor.service.ValidationAdvice;
import javafx.scene.control.Tooltip;
import it.touchinformatica.xmleditor.util.I18n;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.util.List;
import java.util.function.Consumer;

/**
 * Elenco dei problemi di validazione del documento corrente.
 * Un clic su un problema del documento sposta il cursore alla sua riga;
 * i problemi dello schema restano solo informativi (le loro righe sono
 * nei file XSD, non in questo documento).
 */
public class ProblemsPane extends VBox {

    public record ProblemRow(XmlService.ValidationError error, String schemaName) {}

    private final Label title;
    private final ListView<ProblemRow> list;
    private Consumer<XmlService.ValidationError> onProblemSelected;

    public ProblemsPane() {
        title = new Label(I18n.t("panel.problems"));
        title.getStyleClass().add("panel-title");

        list = new ListView<>();
        list.getStyleClass().add("problems-list");
        list.setCellFactory(lv -> new ListCell<>() {
            @Override
            protected void updateItem(ProblemRow item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                    setTooltip(null);
                } else {
                    XmlService.ValidationError e = item.error();
                    String symbol = switch (e.severity()) {
                        case FATAL -> "✖";
                        case ERROR -> "✖";
                        case WARNING -> "⚠";
                    };
                    String where = item.schemaName() != null
                        ? item.schemaName() + (e.line() > 0 ? ":" + e.line() : "")
                        : I18n.t("log.validationError", severityLabel(e.severity()),
                            e.line(), e.column(), "").trim();
                    setText(symbol + " " + where + "  " + ValidationAdvice.summary(e.message()));
                    var tooltip = new Tooltip(ValidationAdvice.details(e.message()));
                    tooltip.setWrapText(true);
                    tooltip.setMaxWidth(620);
                    setTooltip(tooltip);
                }
            }
        });
        list.getSelectionModel().selectedItemProperty().addListener((obs, old, row) -> {
            if (row != null && row.error().schemaFile() == null
                    && row.error().line() > 0 && onProblemSelected != null) {
                onProblemSelected.accept(row.error());
            }
        });
        VBox.setVgrow(list, Priority.ALWAYS);
        getChildren().addAll(title, list);
        getStyleClass().add("problems-pane");
    }

    public void setProblems(List<ProblemRow> problems) {
        list.getItems().setAll(problems);
    }

    public void clear() {
        list.getItems().clear();
    }

    public void setOnProblemSelected(Consumer<XmlService.ValidationError> handler) {
        this.onProblemSelected = handler;
    }

    public void applyLanguage() {
        title.setText(I18n.t("panel.problems"));
        list.refresh();
    }

    private static String severityLabel(XmlService.Severity severity) {
        return I18n.t(switch (severity) {
            case WARNING -> "error.warning";
            case ERROR -> "error.error";
            case FATAL -> "error.fatal";
        });
    }
}
