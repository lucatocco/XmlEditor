package it.touchinformatica.xmleditor.view;

import it.touchinformatica.xmleditor.util.I18n;
import javafx.application.Platform;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;

public class StatusBar extends HBox {

    private final Label label;
    private final Button cancelButton;

    public StatusBar() {
        label = new Label(I18n.t("status.ready"));
        label.getStyleClass().add("status-label");
        HBox.setHgrow(label, Priority.ALWAYS);

        cancelButton = new Button(I18n.t("dialog.cancel"));
        cancelButton.setVisible(false);
        cancelButton.setManaged(false);

        getChildren().addAll(label, cancelButton);
        getStyleClass().add("status-bar");
    }

    public void setStatus(String msg) {
        Platform.runLater(() -> label.setText(msg));
    }

    /** Mostra il pulsante Annulla per l’operazione lunga in corso. */
    public void showCancel(Runnable onCancel) {
        Platform.runLater(() -> {
            cancelButton.setOnAction(e -> onCancel.run());
            cancelButton.setVisible(true);
            cancelButton.setManaged(true);
        });
    }

    public void hideCancel() {
        Platform.runLater(() -> {
            cancelButton.setOnAction(null);
            cancelButton.setVisible(false);
            cancelButton.setManaged(false);
        });
    }

    public void applyLanguage() {
        Platform.runLater(() -> cancelButton.setText(I18n.t("dialog.cancel")));
    }
}
