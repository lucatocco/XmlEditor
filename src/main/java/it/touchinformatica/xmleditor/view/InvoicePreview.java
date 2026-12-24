package it.touchinformatica.xmleditor.view;

import it.touchinformatica.xmleditor.service.InvoicePdf;
import it.touchinformatica.xmleditor.util.I18n;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.image.*;
import javafx.scene.layout.*;
import javafx.stage.*;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.printing.PDFPrintable;
import org.apache.pdfbox.printing.Scaling;
import org.apache.pdfbox.rendering.PDFRenderer;

import java.awt.EventQueue;
import java.awt.print.PrinterJob;
import java.io.*;
import java.nio.file.Path;
import java.util.Locale;

/** Un singolo snapshot PDF, anche se il documento viene modificato dopo l'apertura. */
public final class InvoicePreview {
    private final Stage stage = new Stage();
    private final ImageView image = new ImageView();
    private final ScrollPane scroll = new ScrollPane();
    private final Label status = new Label();
    private final Button back = new Button("‹");
    private final Button forward = new Button("›");
    private final Button print = new Button(I18n.t("invoice.print"));
    private final Button export = new Button(I18n.t("invoice.pdf"));
    private final byte[] bytes;
    private final String filename;
    private int index;

    public InvoicePreview(Window owner, byte[] bytes, Path source) {
        this.bytes = bytes;
        filename = source == null ? "Fattura.pdf"
            : source.getFileName().toString().replaceFirst("(?i)(\\.xml)?(\\.p7m)?$", "") + ".pdf";
        stage.initOwner(owner);
        stage.setTitle(I18n.t("invoice.preview") + " — " + filename);
        back.setOnAction(e -> showPage(index - 1));
        forward.setOnAction(e -> showPage(index + 1));
        print.setOnAction(e -> print());
        export.setOnAction(e -> export());
        var zoom = new Slider(0.6, 2, 1);
        zoom.setPrefWidth(115);
        image.setPreserveRatio(true);
        image.fitWidthProperty().bind(zoom.valueProperty().multiply(740));
        StackPane paper = new StackPane(image);
        paper.setAlignment(Pos.TOP_CENTER);
        paper.setStyle("-fx-background-color: #dce2e7; -fx-padding: 18;");
        scroll.setContent(paper);
        scroll.viewportBoundsProperty().addListener((obs, old, bounds) ->
            paper.setMinWidth(bounds.getWidth()));
        scroll.setPannable(true);
        var spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        var toolbar = new ToolBar(back, status, forward, new Separator(), new Label("−"), zoom,
            new Label("+"), spacer, print, export);
        var root = new BorderPane(scroll, toolbar, null, null, null);
        stage.setScene(new Scene(root, 850, 790));
        MainStage.inheritTheme(owner, stage);
        stage.setMinWidth(620);
        stage.show();
        showPage(0);
    }

    private void showPage(int page) {
        back.setDisable(true);
        forward.setDisable(true);
        status.setText("…");
        Thread.ofVirtual().start(() -> {
            try (var doc = Loader.loadPDF(bytes)) {
                int pages = doc.getNumberOfPages();
                var bitmap = new PDFRenderer(doc).renderImageWithDPI(page, 150);
                int w = bitmap.getWidth(), h = bitmap.getHeight();
                int[] pixels = bitmap.getRGB(0, 0, w, h, null, 0, w);
                Platform.runLater(() -> {
                    if (!stage.isShowing()) return;
                    WritableImage result = new WritableImage(w, h);
                    result.getPixelWriter().setPixels(0, 0, w, h, PixelFormat.getIntArgbInstance(), pixels, 0, w);
                    image.setImage(result);
                    scroll.setVvalue(0);
                    index = page;
                    status.setText((index + 1) + " / " + pages);
                    back.setDisable(index == 0);
                    forward.setDisable(index + 1 == pages);
                });
            } catch (Exception ex) { error(ex); }
        });
    }

    private void export() {
        var chooser = new FileChooser();
        chooser.setTitle(I18n.t("invoice.pdf"));
        chooser.setInitialFileName(filename);
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("PDF", "*.pdf"));
        File selected = chooser.showSaveDialog(stage);
        if (selected == null) return;
        if (!selected.getName().toLowerCase(Locale.ROOT).endsWith(".pdf")) {
            error(new IOException("*.pdf"));
            return;
        }
        export.setDisable(true);
        Thread.ofVirtual().start(() -> {
            try {
                InvoicePdf.save(bytes, selected.toPath());
                Platform.runLater(() -> stage.setTitle(I18n.t("log.saved", selected)));
            } catch (IOException ex) { error(ex); }
            finally { Platform.runLater(() -> export.setDisable(false)); }
        });
    }

    private void print() {
        print.setDisable(true);
        Thread.ofPlatform().name("invoice-printer").start(() -> {
            try (var doc = Loader.loadPDF(bytes)) {
                var job = PrinterJob.getPrinterJob();
                job.setJobName(filename);
                job.setPrintable(new PDFPrintable(doc, Scaling.SHRINK_TO_FIT));
                var accepted = new java.util.concurrent.FutureTask<Boolean>(job::printDialog);
                EventQueue.invokeLater(accepted);
                if (accepted.get()) job.print();
            } catch (Exception ex) { error(ex); }
            finally { Platform.runLater(() -> print.setDisable(false)); }
        });
    }

    private void error(Exception ex) {
        Platform.runLater(() -> {
            if (!stage.isShowing()) return;
            var alert = new Alert(Alert.AlertType.ERROR, ex.toString());
            alert.initOwner(stage);
            alert.setHeaderText(I18n.t("invoice.preview"));
            alert.showAndWait();
        });
    }
}
