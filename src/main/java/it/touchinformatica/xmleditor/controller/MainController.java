package it.touchinformatica.xmleditor.controller;

import it.touchinformatica.xmleditor.model.XmlDocument;
import it.touchinformatica.xmleditor.service.BatchValidationService;
import it.touchinformatica.xmleditor.service.FileSearchService;
import it.touchinformatica.xmleditor.service.OperationCancelledException;
import it.touchinformatica.xmleditor.service.RemoteSchemaService;
import it.touchinformatica.xmleditor.service.SchemaCatalog;
import it.touchinformatica.xmleditor.service.InvoiceService;
import it.touchinformatica.xmleditor.service.InvoicePdf;
import it.touchinformatica.xmleditor.service.XmlTable;
import it.touchinformatica.xmleditor.service.ValidationAdvice;
import it.touchinformatica.xmleditor.service.SchemaExplorer;
import it.touchinformatica.xmleditor.service.XmlConversionService;
import it.touchinformatica.xmleditor.service.XmlDiffService;
import it.touchinformatica.xmleditor.service.XmlService;
import it.touchinformatica.xmleditor.service.XPathService;
import it.touchinformatica.xmleditor.service.XsltService;
import it.touchinformatica.xmleditor.service.XsdInferenceService;
import it.touchinformatica.xmleditor.service.XsdSampleGenerator;
import it.touchinformatica.xmleditor.util.DraftStore;
import it.touchinformatica.xmleditor.util.I18n;
import it.touchinformatica.xmleditor.util.LastPositionManager;
import it.touchinformatica.xmleditor.util.RecentFilesManager;
import it.touchinformatica.xmleditor.util.SecureXmlParsing;
import it.touchinformatica.xmleditor.util.XsdFolderManager;
import it.touchinformatica.xmleditor.view.*;
import javafx.animation.KeyFrame;
import javafx.animation.PauseTransition;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.geometry.Point2D;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;
import javafx.stage.Popup;
import javafx.stage.PopupWindow;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.util.Duration;

import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.helpers.DefaultHandler;

import java.io.*;
import java.net.URI;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.prefs.Preferences;

/**
 * Controller per una singola EditorSession (un tab).
 * Non ha più riferimento allo Stage — gestisce solo la propria sessione.
 */
public class MainController {

    private final XmlService           xmlService;
    private final RecentFilesManager   recentMgr;
    private final LastPositionManager  lastPosMgr;
    private final EditorPane           editorPane;
    private final TreePane             treePane;
    private final LogPane              logPane;
    private final ProblemsPane         problemsPane;
    private final StatusBar            statusBar;
    private final Consumer<List<Path>> refreshRecentMenu;
    private final Consumer<String>     updateTabTitle;
    private final Consumer<String>     openTextInNewTab;
    private final BiConsumer<Path, Integer> openFileAtLineInNewTab;
    private final Consumer<List<EditorPane.BreadcrumbSegment>> breadcrumbConsumer;
    private final XsdFolderManager     xsdFolderMgr;

    /** Oltre questa dimensione albero, bozze e validazione live sono disattivati:
     *  il layout di una riga sola da decine di MB alloca GB di array glifi. */
    private static final int MAX_LIVE_TREE_CHARS = 5_000_000;

    private final PauseTransition treeDebounce = new PauseTransition(Duration.millis(700));
    private final PauseTransition validationDebounce = new PauseTransition(Duration.millis(1200));
    private final PauseTransition draftDebounce = new PauseTransition(Duration.millis(1000));
    private final PauseTransition breadcrumbDebounce = new PauseTransition(Duration.millis(250));
    private final Timeline externalWatch;

    private static final Preferences PREFS = Preferences.userNodeForPackage(MainController.class);
    private static final String PREF_LIVE_VALIDATION = "live_validation";
    private static volatile boolean liveValidationEnabled =
        PREFS.getBoolean(PREF_LIVE_VALIDATION, false);

    public static boolean isLiveValidationEnabled() { return liveValidationEnabled; }

    public static void setLiveValidationEnabled(boolean enabled) {
        liveValidationEnabled = enabled;
        PREFS.putBoolean(PREF_LIVE_VALIDATION, enabled);
    }

    /** Impronta (dimensione+mtime) dell’ultima versione nota del file aperto. */
    private volatile String observedFileStamp;
    private volatile String notifiedExternalStamp;

    private final Object saveLock = new Object();
    /** Ultima versione del testo scritta: le scritture più vecchie non devono vincere. */
    private volatile long saveVersion;

    /** Scarta i risultati di aperture/importazioni iniziate prima dell'ultima. */
    private final AtomicLong openGeneration = new AtomicLong();
    private Path openingPath;

    /** Identità della scheda durante la lettura, mai usata come destinazione di salvataggio. */
    public Path sessionPath() { return openingPath == null ? getCurrentPath() : openingPath; }
    private final AtomicLong xsdInstallGeneration = new AtomicLong();
    /** Schema scelto mentre la sua copia nella cartella è ancora in corso. */
    private volatile Path pendingXsdPath;
    /** Token dell’operazione lunga corrente (pretty print, batch, ricerca…): null se nessuna. */
    private volatile AtomicBoolean runningOperationCancel;
    private final AtomicLong completionGeneration = new AtomicLong();
    private PopupWindow completionPopup;
    private volatile boolean disposed;

    private XmlDocument currentDoc;
    private Path        currentXsdPath;
    private SearchBar   searchBar;   // creata lazily e iniettata nell'EditorPane parent

    public MainController(XmlService xmlService,
                          RecentFilesManager recentMgr,
                          XsdFolderManager xsdFolderMgr,
                          EditorPane editorPane,
                          TreePane treePane,
                          LogPane logPane,
                          ProblemsPane problemsPane,
                          StatusBar statusBar,
                          Consumer<List<Path>> refreshRecentMenu,
                          Consumer<String> updateTabTitle,
                          Consumer<String> openTextInNewTab,
                          BiConsumer<Path, Integer> openFileAtLineInNewTab,
                          Consumer<List<EditorPane.BreadcrumbSegment>> breadcrumbConsumer) {
        this.xmlService        = xmlService;
        this.recentMgr         = recentMgr;
        this.lastPosMgr        = new LastPositionManager();
        this.xsdFolderMgr      = xsdFolderMgr;
        this.editorPane        = editorPane;
        this.treePane          = treePane;
        this.logPane           = logPane;
        this.problemsPane      = problemsPane;
        this.statusBar         = statusBar;
        this.refreshRecentMenu = refreshRecentMenu;
        this.updateTabTitle    = updateTabTitle;
        this.openTextInNewTab  = openTextInNewTab;
        this.openFileAtLineInNewTab = openFileAtLineInNewTab;
        this.breadcrumbConsumer = breadcrumbConsumer;

        treePane.setOnNodeSelected(node -> editorPane.selectTagAt(node.line(), node.column()));
        treePane.setOnCopyXPath(xpath -> copyToClipboard(xpath));
        treePane.setOnCopySubtree(node -> {
            String subtree = editorPane.extractElementAt(node.line(), node.column());
            if (subtree != null) copyToClipboard(subtree);
        });
        problemsPane.setOnProblemSelected(err -> editorPane.goToLine(err.line()));
        editorPane.setCompletionCallback(this::showCompletionPopup);

        // Statusbar: riga:colonna in tempo reale
        editorPane.getCodeArea().caretPositionProperty().addListener((obs, old, pos) -> {
            refreshStatus();
            breadcrumbDebounce.playFromStart();
        });

        // L'albero seguiva solo apertura e pretty print, così dopo qualche modifica
        // i nodi puntavano a righe sbagliate. Ora si ricostruisce a pausa di battitura:
        // PauseTransition vive sul thread FX, quindi non aggiunge thread da chiudere.
        treeDebounce.setOnFinished(e -> {
            if (disposed) return;
            String text = editorPane.getText();
            if (text.length() <= MAX_LIVE_TREE_CHARS) rebuildTree(text);
        });
        validationDebounce.setOnFinished(e -> {
            if (!disposed && liveValidationEnabled) validateLive();
        });
        draftDebounce.setOnFinished(e -> {
            if (!disposed) saveDraftAsync();
        });
        breadcrumbDebounce.setOnFinished(e -> {
            if (disposed || breadcrumbConsumer == null) return;
            breadcrumbConsumer.accept(editorPane.getBreadcrumbSegmentsAtCaret());
        });
        editorPane.getCodeArea().textProperty().addListener((obs, old, val) -> {
            treeDebounce.playFromStart();
            if (liveValidationEnabled) validationDebounce.playFromStart();
            draftDebounce.playFromStart();
        });

        externalWatch = new Timeline(new KeyFrame(Duration.seconds(5), e -> checkExternalChange()));
        externalWatch.setCycleCount(Timeline.INDEFINITE);
        externalWatch.play();
    }

    public Path getCurrentPath() {
        return currentDoc != null ? currentDoc.getFilePath() : null;
    }

    /** Registra un nuovo token di cancellazione e mostra il pulsante Annulla. */
    private AtomicBoolean beginOperation() {
        AtomicBoolean cancel = new AtomicBoolean(false);
        runningOperationCancel = cancel;
        statusBar.showCancel(this::cancelRunningOperation);
        return cancel;
    }

    private void endOperation(AtomicBoolean cancel) {
        if (runningOperationCancel == cancel) {
            runningOperationCancel = null;
            statusBar.hideCancel();
        }
    }

    /** Annulla l’operazione lunga corrente di questa scheda, se presente. */
    public void cancelRunningOperation() {
        AtomicBoolean cancel = runningOperationCancel;
        if (cancel != null && !cancel.get()) {
            cancel.set(true);
            logPane.log(I18n.t("log.operationCancelling"), "warn");
        }
    }

    private void copyToClipboard(String text) {
        ClipboardContent content = new ClipboardContent();
        content.putString(text);
        Clipboard.getSystemClipboard().setContent(content);
        logPane.log(I18n.t("log.copiedToClipboard"), "ok");
    }

    /** Aggiorna la statusbar con la posizione del caret; da richiamare anche al cambio tab. */
    public void refreshStatus() {
        int para = editorPane.getCodeArea().getCurrentParagraph();
        int col  = editorPane.getCodeArea().getCaretColumn();
        int tot  = editorPane.getLineCount();
        statusBar.setStatus(I18n.t("status.caret", para + 1, col + 1, tot,
            editorPane.getEncoding(), editorPane.getLineEnding()));
    }

    /** Ricarica i testi dipendenti dalla lingua dopo un cambio. */
    public void applyLanguage() {
        if (currentDoc == null || currentDoc.getFilePath() == null) {
            updateTabTitle.accept(I18n.t("doc.untitled"));
        }
        refreshStatus();
    }

    /** Invalida i risultati in volo quando il tab viene chiuso. */
    public void dispose() {
        disposed = true;
        AtomicBoolean cancel = runningOperationCancel;
        if (cancel != null) cancel.set(true);
        runningOperationCancel = null;
        statusBar.hideCancel();
        completionGeneration.incrementAndGet();
        Platform.runLater(this::hideCompletionPopup);
        openGeneration.incrementAndGet();
        xsdInstallGeneration.incrementAndGet();
        pendingXsdPath = null;
        treeDebounce.stop();
        validationDebounce.stop();
        draftDebounce.stop();
        breadcrumbDebounce.stop();
        externalWatch.stop();
    }

    /** Finestra a cui agganciare i dialoghi, così non finiscono dietro l'applicazione. */
    private Window owner() {
        return editorPane.getScene() != null ? editorPane.getScene().getWindow() : null;
    }

    // ──────────────────────────────────────────────
    // SEARCH BAR (lazy, integrata nel layout del tab)
    // ──────────────────────────────────────────────

    public void setSearchBar(SearchBar sb) { this.searchBar = sb; }

    public void toggleSearch() {
        if (searchBar != null) searchBar.toggleVisible();
    }

    public void toggleReplace() {
        if (searchBar != null) searchBar.showReplace();
    }

    /** Seleziona l’elemento attorno al caret (Ctrl+Shift+M). */
    public void selectMatchingTag() {
        editorPane.selectMatchingTag();
    }

    /** Richiede il completamento schema al caret (Ctrl+Space). */
    public void requestCompletion() {
        editorPane.requestCompletion();
    }

    private void showCompletionPopup(EditorPane.CompletionContext ctx) {
        if (disposed || ctx == null || ctx.kind() == EditorPane.CompletionKind.NONE) return;
        Path schema = pendingXsdPath != null ? pendingXsdPath : currentXsdPath;
        if (ctx.kind() != EditorPane.CompletionKind.CLOSING_TAG && schema == null) return;

        long gen = completionGeneration.incrementAndGet();
        String capturedText = editorPane.getText();
        int capturedCaret = editorPane.getCodeArea().getCaretPosition();
        Thread.ofVirtual().start(() -> {
            List<it.touchinformatica.xmleditor.service.SchemaCompletionService.Suggestion> suggestions;
            try {
                var service = new it.touchinformatica.xmleditor.service.SchemaCompletionService();
                suggestions = switch (ctx.kind()) {
                    case CHILD_ELEMENT -> service.childElementSuggestions(
                        schema, ctx.currentElement(), ctx.partial());
                    case ATTRIBUTE_NAME -> service.attributeSuggestions(
                        schema, ctx.currentElement(), ctx.partial());
                    case ATTRIBUTE_VALUE -> service.attributeValueSuggestions(
                        schema, ctx.currentElement(), ctx.currentAttribute(), ctx.partial());
                    case CLOSING_TAG -> it.touchinformatica.xmleditor.service.SchemaCompletionService
                        .closingSuggestions(ctx.ancestorNames(), ctx.partial());
                    case NONE -> List.of();
                };
            } catch (Exception e) {
                Platform.runLater(() -> {
                    if (!disposed && gen == completionGeneration.get()) hideCompletionPopup();
                });
                return;
            }
            List<it.touchinformatica.xmleditor.service.SchemaCompletionService.Suggestion> found =
                suggestions;
            Platform.runLater(() -> {
                if (disposed || gen != completionGeneration.get()) return;
                if (!editorPane.getText().equals(capturedText)
                        || editorPane.getCodeArea().getCaretPosition() != capturedCaret) return;
                if (found.isEmpty()) {
                    hideCompletionPopup();
                    return;
                }
                showCompletionList(ctx, found);
            });
        });
    }

    private void showCompletionList(EditorPane.CompletionContext ctx,
                                    List<it.touchinformatica.xmleditor.service.SchemaCompletionService.Suggestion> suggestions) {
        hideCompletionPopup();
        Point2D position = editorPane.getCaretScreenPosition();
        Window window = editorPane.getScene() != null ? editorPane.getScene().getWindow() : null;
        if (position == null || window == null) return;

        ListView<it.touchinformatica.xmleditor.service.SchemaCompletionService.Suggestion> list =
            new ListView<>();
        list.getItems().setAll(suggestions);
        list.setPrefWidth(340);
        list.setPrefHeight(Math.min(260, Math.max(64, suggestions.size() * 26 + 4)));
        list.setCellFactory(lv -> new ListCell<>() {
            @Override
            protected void updateItem(
                    it.touchinformatica.xmleditor.service.SchemaCompletionService.Suggestion item,
                    boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                } else {
                    setText(item.detail() == null || item.detail().isBlank()
                        ? item.text() : item.text() + "  —  " + item.detail());
                }
            }
        });
        list.getSelectionModel().selectFirst();

        Popup popup = new Popup();
        popup.setAutoHide(true);
        popup.getContent().add(list);
        completionPopup = popup;

        Runnable apply = () -> {
            var selected = list.getSelectionModel().getSelectedItem();
            if (selected == null) return;
            hideCompletionPopup();
            editorPane.applyCompletion(ctx.replaceStart(), ctx.replaceEnd(), selected.text());
            editorPane.getCodeArea().requestFocus();
        };
        list.setOnMouseClicked(e -> {
            if (e.getClickCount() == 1) apply.run();
        });
        list.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ENTER) {
                apply.run();
                e.consume();
            }
        });

        popup.show(window, position.getX(), position.getY() + 4);
        list.requestFocus();
    }

    private void hideCompletionPopup() {
        if (completionPopup != null) {
            completionPopup.hide();
            completionPopup = null;
        }
    }

    // ──────────────────────────────────────────────
    // NUOVO
    // ──────────────────────────────────────────────

    public void newFile() {
        if (!confirmDiscardChanges()) return;
        openGeneration.incrementAndGet();          // annulla aperture in corso
        openingPath = null;
        xsdInstallGeneration.incrementAndGet();
        pendingXsdPath = null;
        editorPane.newDocument();
        treePane.clear();
        problemsPane.clear();
        observedFileStamp = null;
        notifiedExternalStamp = null;
        currentDoc = null;
        currentXsdPath = null;   // uno schema caricato a mano vale solo per il documento precedente
        updateTabTitle.accept(I18n.t("doc.untitled"));
        refreshRecentMenu.accept(recentMgr.getRecentFiles());
        logPane.log(I18n.t("log.newDocument"), "info");
        statusBar.setStatus(I18n.t("status.ready"));
    }

    // ──────────────────────────────────────────────
    // APRI
    // ──────────────────────────────────────────────

    /** Apre il file rilevandone l'encoding dal BOM o dalla dichiarazione XML. */
    public boolean openPath(Path path) {
        return openPath(path, null, true, 0);
    }

    /** Apre il file e porta il cursore alla riga indicata (risultati di ricerca/batch). */
    public boolean openPath(Path path, int initialLine) {
        return openPath(path, null, true, initialLine);
    }

    /**
     * @param charset encoding da usare, oppure null per rilevarlo dal file.
     *                Un file non leggibile con l'encoding richiesto viene riletto
     *                in ISO-8859-1, che accetta qualunque byte, con un avviso:
     *                meglio aprirlo con gli accenti sbagliati che non aprirlo.
     */
    public boolean openPath(Path path, Charset charset) {
        return openPath(path, charset, true, 0);
    }

    /** Solo per chi ha già chiesto all'utente se sostituire il documento corrente. */
    public boolean openPathUnchecked(Path path) {
        return openPath(path, null, false, 0);
    }

    private boolean openPath(Path path, Charset charset, boolean confirm, int initialLine) {
        // Anche un chiamante esterno non può più sovrascrivere modifiche non salvate.
        if (confirm && !confirmDiscardChanges()) return false;
        if (currentDoc != null && currentDoc.getFilePath() != null) {
            lastPosMgr.savePosition(currentDoc.getFilePath(),
                editorPane.getCodeArea().getCurrentParagraph() + 1);
        }
        currentXsdPath = null;   // uno schema caricato a mano è legato al documento precedente
        pendingXsdPath = null;
        xsdInstallGeneration.incrementAndGet();
        long token = openGeneration.incrementAndGet();
        openingPath = path;
        String baseline = editorPane.getText();
        statusBar.setStatus(I18n.t("log.loading", path.getFileName()));
        Thread.ofVirtual().start(() -> {
            try {
                String size = humanSize(Files.size(path));
                byte[] embedded = InvoiceService.isEnvelope(path) ? InvoiceService.extractXml(path) : null;
                Charset requested = charset != null ? charset : embedded == null ? detectCharset(path)
                    : detectCharset(embedded, Math.min(1024, embedded.length));

                String raw;
                String warning = null;
                try {
                    raw = embedded == null ? Files.readString(path, requested)
                        : requested.newDecoder().decode(java.nio.ByteBuffer.wrap(embedded)).toString();
                } catch (CharacterCodingException e) {
                    warning = I18n.t("log.encodingFallback", requested.name());
                    requested = StandardCharsets.ISO_8859_1;
                    raw = embedded == null ? Files.readString(path, requested) : new String(embedded, requested);
                }

                final Charset used = requested;
                final String note = warning;
                final boolean hadBom = raw.startsWith("\uFEFF");
                String withoutBom = stripLeadingBom(raw);
                String le = detectLineEnding(withoutBom);
                String normalized = normalizeLineEndings(withoutBom);
                // Righe lunghissime (file minificati da decine di MB): spezzare
                // ai confini tra tag, altrimenti il layout dell'editor usa GB.
                String content = EditorPane.hasLongLine(normalized)
                    ? EditorPane.splitLongLines(normalized) : normalized;
                final boolean longLinesSplit = !content.equals(normalized);
                final boolean hugeLine = EditorPane.hasHugeLine(content);
                Platform.runLater(() -> {
                    if (disposed || token != openGeneration.get()) return;
                    openingPath = null;
                    if (!editorPane.getText().equals(baseline)) {
                        // L'utente ha digitato nel documento vecchio mentre
                        // questo veniva letto: non sovrascrivere quelle modifiche.
                        logPane.log(I18n.t("log.openSuperseded"), "warn");
                        refreshRecentMenu.accept(recentMgr.getRecentFiles());
                        statusBar.setStatus(I18n.t("status.ready"));
                        return;
                    }
                    currentDoc = new XmlDocument(path);
                    editorPane.setText(content);
                    editorPane.setBom(hadBom);
                    editorPane.setEncoding(used.name());
                    editorPane.setLineEnding(le);
                    problemsPane.clear();
                    observedFileStamp = fileStamp(path);
                    notifiedExternalStamp = null;
                    updateTabTitle.accept(path.getFileName().toString());
                    statusBar.setStatus(I18n.t("log.opened", path.getFileName(), size, used.name(), le));
                    logPane.log(I18n.t("log.loaded", path, size, used.name(), le), "ok");
                    if (embedded != null) logPane.log(I18n.t("invoice.unsigned"), "warn");
                    if (note != null) logPane.log(note, "warn");
                    if (longLinesSplit) logPane.log(I18n.t("log.longLinesSplit"), "warn");
                    if (hugeLine) {
                        editorPane.setWordWrap(true);
                        logPane.log(I18n.t("log.hugeLineWarning"), "warn");
                    }
                    recentMgr.add(path);
                    refreshRecentMenu.accept(recentMgr.getRecentFiles());
                    rebuildTree(content);
                    autoSelectSchemaAsync(content, path, token);
                    if (initialLine > 0) {
                        editorPane.goToLine(initialLine);
                    } else {
                        int savedLine = lastPosMgr.loadPosition(path);
                        if (savedLine > 1) editorPane.goToLine(savedLine);
                    }
                    restoreDraftIfPresent(path, token);
                });
            } catch (IOException e) {
                Platform.runLater(() -> {
                    if (!disposed && token == openGeneration.get()) {
                        openingPath = null;
                        refreshRecentMenu.accept(recentMgr.getRecentFiles());
                        logPane.log(I18n.t("log.openError", e.getMessage()), "error");
                        statusBar.setStatus(I18n.t("log.openError", e.getMessage()));
                    }
                });
            }
        });
        return true;
    }

    private static String fileStamp(Path path) {
        try {
            BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class);
            return attrs.size() + ":" + attrs.lastModifiedTime().toMillis();
        } catch (IOException e) {
            return null;
        }
    }

    private static long fileMtimeMillis(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException e) {
            return 0L;
        }
    }

    /** Salva in background la bozza del documento corrente, se modificato. */
    private void saveDraftAsync() {
        Path target = getCurrentPath();
        if (target == null || !editorPane.isModified()) return;
        String content = editorPane.getText();
        if (content.length() > MAX_LIVE_TREE_CHARS) return;   // niente bozze da decine di MB
        String encoding = editorPane.getEncoding();
        String lineEnding = editorPane.getLineEnding();
        long sourceModified = fileMtimeMillis(target);
        Thread.ofVirtual().start(() -> {
            try {
                DraftStore.save(target, content, encoding, lineEnding, sourceModified);
            } catch (IOException ignored) {
                // La bozza è unExtra di sicurezza: un suo fallimento non deve disturbare.
            }
        });
    }

    /** Se esiste una bozza più nuova del file, propone di ripristinarla. */
    private void restoreDraftIfPresent(Path path, long token) {
        Thread.ofVirtual().start(() -> {
            try {
                if (Files.size(path) > MAX_LIVE_TREE_CHARS) return;
            } catch (IOException e) {
                return;
            }
            var loaded = DraftStore.load(path);
            if (loaded.isEmpty()) return;
            DraftStore.Draft draft = loaded.get();
            Platform.runLater(() -> {
                if (disposed || token != openGeneration.get()) return;
                if (!path.equals(getCurrentPath())) return;
                long sourceModified = fileMtimeMillis(path);
                boolean differs = !draft.content().equals(editorPane.getText());
                if (!differs) {
                    Thread.ofVirtual().start(() -> DraftStore.delete(path));
                    return;
                }
                if (draft.draftModifiedMillis() <= sourceModified) return;

                Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
                alert.initOwner(owner());
                alert.setTitle(I18n.t("dialog.draft.title"));
                alert.setHeaderText(I18n.t("dialog.draft.header", path.getFileName()));
                alert.setContentText(I18n.t("dialog.draft.content"));
                ButtonType btnRestore = new ButtonType(I18n.t("dialog.draft.restore"));
                ButtonType btnDiscard = new ButtonType(I18n.t("dialog.draft.discard"),
                    ButtonBar.ButtonData.OK_DONE);
                alert.getButtonTypes().setAll(btnRestore, btnDiscard);
                var choice = alert.showAndWait();
                if (choice.isPresent() && choice.get() == btnRestore) {
                    editorPane.setEncoding(draft.encoding());
                    editorPane.setLineEnding(draft.lineEnding());
                    editorPane.replaceText(draft.content());
                    logPane.log(I18n.t("log.draftRestored"), "ok");
                } else if (choice.isPresent() && choice.get() == btnDiscard) {
                    Thread.ofVirtual().start(() -> DraftStore.delete(path));
                    logPane.log(I18n.t("log.draftDiscarded"), "warn");
                }
            });
        });
    }

    /** Polling leggero: se il file aperto cambia su disco, lo segnala una sola volta. */
    private void checkExternalChange() {
        if (disposed) return;
        Path path = getCurrentPath();
        if (path == null) return;
        String stamp = fileStamp(path);
        if (stamp == null || stamp.equals(observedFileStamp) || stamp.equals(notifiedExternalStamp)) return;
        notifiedExternalStamp = stamp;

        Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
        alert.initOwner(owner());
        alert.setTitle(I18n.t("dialog.externalChanged.title"));
        alert.setHeaderText(I18n.t("dialog.externalChanged.header", path.getFileName()));
        alert.setContentText(I18n.t("dialog.externalChanged.content"));
        ButtonType btnReload = new ButtonType(I18n.t("dialog.externalChanged.reload"));
        ButtonType btnKeep = new ButtonType(I18n.t("dialog.externalChanged.keep"),
            ButtonBar.ButtonData.CANCEL_CLOSE);
        alert.getButtonTypes().setAll(btnReload, btnKeep);
        var choice = alert.showAndWait();
        if (choice.isPresent() && choice.get() == btnReload) {
            openPath(path);
        } else {
            observedFileStamp = stamp;   // accetta la versione esterna come base
            logPane.log(I18n.t("log.externalChangedKept", path.getFileName()), "warn");
        }
    }

    /** Popola il pannello Problemi con l’esito di una validazione. */
    private void showValidationProblems(XmlService.ValidationResult result) {
        List<ProblemsPane.ProblemRow> rows = result.errors().stream()
            .map(e -> new ProblemsPane.ProblemRow(e, e.schemaFile()))
            .toList();
        problemsPane.setProblems(rows);
    }

    /** Esegue subito la validazione live, se è abilitata (usato dal menu). */
    public void runLiveValidation() {
        if (liveValidationEnabled) validateLive();
    }

    /** Validazione a pausa di battitura (solo se abilitata nelle impostazioni). */
    private void validateLive() {
        Path schema = pendingXsdPath != null ? pendingXsdPath : currentXsdPath;
        if (schema == null) {
            problemsPane.clear();
            return;
        }
        String content = editorPane.getText();
        if (content.length() > MAX_LIVE_TREE_CHARS) {
            problemsPane.clear();
            return;
        }
        Thread.ofVirtual().start(() -> {
            XmlService.ValidationResult result;
            try {
                result = xmlService.validate(content, schema);
            } catch (RuntimeException e) {
                return;
            }
            Platform.runLater(() -> {
                if (disposed || !liveValidationEnabled) return;
                if (!editorPane.getText().equals(content)) return;
                showValidationProblems(result);
                if (result.valid()) {
                    statusBar.setStatus(I18n.t("status.validationOk"));
                } else if (!result.schemaBroken()) {
                    long n = result.errors().stream()
                        .filter(e -> e.severity() != XmlService.Severity.WARNING).count();
                    statusBar.setStatus(I18n.t("status.validationFailed", n));
                } else {
                    statusBar.setStatus(I18n.t("status.schemaInvalid"));
                }
            });
        });
    }

    public void saveCurrentPosition() {
        if (currentDoc != null && currentDoc.getFilePath() != null) {
            lastPosMgr.savePosition(currentDoc.getFilePath(),
                editorPane.getCodeArea().getCurrentParagraph() + 1);
        }
    }

    // ──────────────────────────────────────────────
    // SALVA
    // ──────────────────────────────────────────────

    /** @return false se l'utente ha annullato la scelta del file */
    public boolean saveFile() { return saveFile(false); }

    /** @return false se l'utente ha annullato la scelta del file */
    public boolean saveFileAs() { return saveFileAs(false); }

    /**
     * Salva attendendo la fine della scrittura.
     * Da usare quando subito dopo l'applicazione chiude o ricarica il file:
     * la variante asincrona verrebbe interrotta dalla fine della JVM.
     *
     * @return true se il file è stato scritto davvero
     */
    public boolean saveFileBlocking() { return saveFile(true); }

    private boolean saveFile(boolean blocking) {
        if (currentDoc == null || currentDoc.getFilePath() == null
                || InvoiceService.isEnvelope(currentDoc.getFilePath())) return saveFileAs(blocking);
        return writeToDisk(currentDoc.getFilePath(), blocking);
    }

    private boolean saveFileAs(boolean blocking) {
        FileChooser fc = new FileChooser();
        fc.setTitle(I18n.t("filechooser.save"));
        fc.getExtensionFilters().add(new FileChooser.ExtensionFilter(I18n.t("filter.xml"), "*.xml"));
        File file = fc.showSaveDialog(owner());
        if (file == null) return false;
        return writeToDisk(file.toPath(), blocking);
    }

    /**
     * @param blocking se true scrive sul thread chiamante e riporta l'esito reale;
     *                 se false scrive in background e riporta solo che è partita
     */
    private boolean writeToDisk(Path path, boolean blocking) {
        if (InvoiceService.isEnvelope(path)) {
            logPane.log(I18n.t("invoice.unsigned"), "warn");
            return false;
        }
        String content  = withBomForSave(
            restoreLineEndings(editorPane.getText(), editorPane.getLineEnding()), editorPane.hasBom());
        Charset charset = editorPane.getCharset();
        long version;
        synchronized (saveLock) { version = ++saveVersion; }

        if (blocking) {
            try {
                synchronized (saveLock) { writeAtomically(path, content, charset); }
                observedFileStamp = fileStamp(path);
                onSaved(path, content, version);
                return true;
            } catch (IOException e) {
                logPane.log(I18n.t("log.saveError", e.getMessage()), "error");
                return false;
            }
        }

        Thread.ofVirtual().start(() -> {
            try {
                synchronized (saveLock) {
                    // Due Ctrl+S ravvicinati con una modifica in mezzo: la
                    // scrittura vecchia non deve sovrascrivere quella nuova.
                    if (version != saveVersion) return;
                    writeAtomically(path, content, charset);
                }
                observedFileStamp = fileStamp(path);
                Platform.runLater(() -> onSaved(path, content, version));
            } catch (IOException e) {
                Platform.runLater(() -> logPane.log(I18n.t("log.saveError", e.getMessage()), "error"));
            }
        });
        return true;
    }

    /** Aggiornamenti di stato e interfaccia dopo un salvataggio riuscito. */
    private void onSaved(Path path, String content, long version) {
        if (version != saveVersion || disposed) return;
        if (currentDoc == null) currentDoc = new XmlDocument(path);
        else currentDoc.setFilePath(path);
        // Non azzerare il dirty flag se nel frattempo l'utente ha modificato il
        // testo: quelle modifiche non sono nel file appena scritto.
        boolean unchanged = stripLeadingBom(content).equals(stripLeadingBom(
            restoreLineEndings(editorPane.getText(), editorPane.getLineEnding())));
        if (unchanged) editorPane.markSaved();
        Thread.ofVirtual().start(() -> DraftStore.delete(path));
        updateTabTitle.accept(path.getFileName().toString());
        statusBar.setStatus(I18n.t("log.saved", path));
        logPane.log(I18n.t("log.saved", path), "ok");
        recentMgr.add(path);
        refreshRecentMenu.accept(recentMgr.getRecentFiles());
    }

    /**
     * Scrive su un file temporaneo nella stessa cartella e poi lo sposta sul posto.
     * Scrivere direttamente sul file di destinazione lo troncherebbe subito: se la
     * scrittura si interrompe a metà, l'originale è perso.
     */
    static void writeAtomically(Path path, String content, Charset charset) throws IOException {
        Path target = resolveForWrite(path);
        Path dir = target.getParent();
        if (dir == null) throw new IOException("Missing parent directory for " + target);
        Path tmp;
        try {
            tmp = Files.createTempFile(dir, ".xmleditor-", ".tmp");
        } catch (IOException e) {
            // Cartella non scrivibile: meglio il salvataggio diretto che nessun salvataggio.
            // Files.writeString segue un eventuale symlink, a differenza del move.
            Files.writeString(target, content, charset);
            return;
        }
        try {
            // Il temporaneo nasce 0600: senza questo il file salvato perderebbe
            // i permessi che aveva prima.
            preservePosixPermissions(target, tmp);
            Files.writeString(tmp, content, charset);
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /** Se il path è un symlink si scrive sul suo target, lasciando il link intatto. */
    private static Path resolveForWrite(Path path) throws IOException {
        Path absolute = path.toAbsolutePath().normalize();
        if (!Files.isSymbolicLink(absolute)) return absolute;
        try {
            return absolute.toRealPath();
        } catch (IOException e) {
            Path link = Files.readSymbolicLink(absolute);
            Path parent = absolute.getParent();
            Path resolved = link.isAbsolute() || parent == null ? link : parent.resolve(link);
            return resolved.normalize();
        }
    }

    private static void preservePosixPermissions(Path target, Path tmp) throws IOException {
        if (!Files.isRegularFile(target)) return;
        try {
            Files.setPosixFilePermissions(tmp, Files.getPosixFilePermissions(target));
        } catch (UnsupportedOperationException ignored) {
            // Filesystem senza viste POSIX (tipicamente Windows): niente da preservare qui.
        }
    }

    // ──────────────────────────────────────────────
    // PRETTY PRINT
    // ──────────────────────────────────────────────

    /**
     * Formatta per l’UI: sopra la soglia usa file temporanei e streaming
     * (input/output su disco), sotto usa il percorso in memoria con fallback
     * tollerante incorporato in `XmlService.format`.
     */
    private XmlService.FormatResult formatForUi(String content, Charset charset,
                                                BooleanSupplier cancelled) throws Exception {
        if (content.length() <= MAX_LIVE_TREE_CHARS) {
            return xmlService.format(content, charset, cancelled);
        }
        Path input = null;
        Path output = null;
        try {
            input = Files.createTempFile("xmleditor-pretty-in-", ".xml");
            output = Files.createTempFile("xmleditor-pretty-out-", ".xml");
            Files.writeString(input, content, charset);
            xmlService.prettyPrint(input, charset, output, charset, cancelled);
            return new XmlService.FormatResult(Files.readString(output, charset), null);
        } catch (SAXParseException malformed) {
            // Fallback tollerante (testo già in memoria): stesso contratto di format().
            return xmlService.format(content, charset, cancelled);
        } finally {
            if (input != null) {
                try { Files.deleteIfExists(input); } catch (IOException ignored) { }
            }
            if (output != null) {
                try { Files.deleteIfExists(output); } catch (IOException ignored) { }
            }
        }
    }

    public void prettyPrint() {
        String  content = editorPane.getText();
        Charset charset = editorPane.getCharset();
        AtomicBoolean cancel = beginOperation();
        statusBar.setStatus(I18n.t("log.prettyPrinting"));
        Thread.ofVirtual().start(() -> {
            try {
                XmlService.FormatResult result = formatForUi(content, charset, cancel::get);
                Platform.runLater(() -> {
                    if (disposed) return;
                    if (!editorPane.getText().equals(content)) {
                        // Testo cambiato durante la formattazione: non perdere modifiche.
                        logPane.log(I18n.t("log.prettyPrintStale"), "warn");
                        statusBar.setStatus(I18n.t("status.ready"));
                        return;
                    }
                    // replaceText e non setText: il pretty print resta annullabile
                    // e il documento risulta modificato finché non lo salvi
                    editorPane.replaceText(result.text());
                    if (result.wellFormed()) {
                        statusBar.setStatus(I18n.t("log.prettyPrintDone"));
                        logPane.log(I18n.t("log.prettyPrintDone"), "ok");
                    } else {
                        // Formattato lo stesso: si porta il cursore sull'errore da correggere
                        SAXParseException err = result.error();
                        logPane.log(I18n.t("log.prettyPrintMalformed",
                            String.valueOf(err.getLineNumber()),
                            String.valueOf(err.getColumnNumber()), err.getMessage()), "warn");
                        statusBar.setStatus(I18n.t("status.prettyPrintMalformed"));
                        if (err.getLineNumber() > 0) editorPane.goToLine(err.getLineNumber());
                    }
                    rebuildTree(result.text());
                });
            } catch (OperationCancelledException e) {
                Platform.runLater(() -> {
                    if (disposed) return;
                    logPane.log(I18n.t("log.operationCancelled"), "warn");
                    statusBar.setStatus(I18n.t("status.ready"));
                });
            } catch (Exception e) {
                Platform.runLater(() -> {
                    if (disposed) return;
                    logPane.log(I18n.t("log.xmlError", e.getMessage()), "error");
                    statusBar.setStatus(I18n.t("log.prettyPrintFailed"));
                });
            } catch (StackOverflowError e) {
                // Un documento troppo annidato non deve lasciare l'UI appesa.
                Platform.runLater(() -> {
                    if (disposed) return;
                    logPane.log(I18n.t("log.xmlError", e.getMessage()), "error");
                    statusBar.setStatus(I18n.t("log.prettyPrintFailed"));
                });
            } finally {
                endOperation(cancel);
            }
        });
    }

    // ──────────────────────────────────────────────
    // STRUMENTI XML
    // ──────────────────────────────────────────────

    private interface TextTransform {
        String apply(String text) throws Exception;
    }

    /** Applica una trasformazione in background e apre il risultato in una nuova scheda. */
    private void openTransformed(String input, TextTransform transform, String successKey) {
        if (disposed) return;
        if (input.length() > MAX_LIVE_TREE_CHARS) {
            logPane.log(I18n.t("log.toolTooLarge"), "warn");
            statusBar.setStatus(I18n.t("status.ready"));
            return;
        }
        AtomicBoolean cancel = beginOperation();
        Thread.ofVirtual().start(() -> {
            try {
                String output = transform.apply(input);
                if (cancel.get()) throw new OperationCancelledException();
                Platform.runLater(() -> {
                    if (disposed) return;
                    if (openTextInNewTab != null) openTextInNewTab.accept(output);
                    logPane.log(I18n.t(successKey), "ok");
                });
            } catch (OperationCancelledException e) {
                Platform.runLater(() -> {
                    if (!disposed) logPane.log(I18n.t("log.operationCancelled"), "warn");
                });
            } catch (Exception e) {
                Platform.runLater(() -> {
                    if (!disposed) logPane.log(I18n.t("log.xmlError", e.getMessage()), "error");
                });
            } finally {
                endOperation(cancel);
            }
        });
    }

    public void minify() {
        String content = editorPane.getText();
        if (content.length() > MAX_LIVE_TREE_CHARS) {
            logPane.log(I18n.t("log.toolTooLarge"), "warn");
            statusBar.setStatus(I18n.t("status.ready"));
            return;
        }
        Charset charset = editorPane.getCharset();
        AtomicBoolean cancel = beginOperation();
        statusBar.setStatus(I18n.t("log.minifying"));
        Thread.ofVirtual().start(() -> {
            try {
                String result = xmlService.minify(content, charset);
                if (cancel.get()) throw new OperationCancelledException();
                Platform.runLater(() -> {
                    if (disposed) return;
                    if (!editorPane.getText().equals(content)) {
                        logPane.log(I18n.t("log.prettyPrintStale"), "warn");
                        statusBar.setStatus(I18n.t("status.ready"));
                        return;
                    }
                    editorPane.replaceText(result);
                    logPane.log(I18n.t("log.minifyDone"), "ok");
                    statusBar.setStatus(I18n.t("status.ready"));
                    rebuildTree(result);
                });
            } catch (OperationCancelledException e) {
                Platform.runLater(() -> {
                    if (disposed) return;
                    logPane.log(I18n.t("log.operationCancelled"), "warn");
                    statusBar.setStatus(I18n.t("status.ready"));
                });
            } catch (Exception e) {
                Platform.runLater(() -> {
                    if (disposed) return;
                    logPane.log(I18n.t("log.minifyFailed", e.getMessage()), "error");
                    statusBar.setStatus(I18n.t("status.ready"));
                });
            } finally {
                endOperation(cancel);
            }
        });
    }

    private interface FragmentTransform {
        String apply(String fragment, boolean wholeDocument) throws Exception;
    }

    /** Formatta solo la selezione corrente, conservando la sua indentazione di partenza. */
    public void formatSelection() {
        Charset charset = editorPane.getCharset();
        transformSelection((fragment, wholeDocument) -> {
            if (wholeDocument) {
                return xmlService.format(fragment, charset, runningOperationCancel::get).text();
            }
            var result = xmlService.format("<root>" + fragment + "</root>", charset,
                runningOperationCancel::get);
            return stripWrapperRoot(result.text());
        }, "log.formatSelectionDone");
    }

    private void transformSelection(FragmentTransform transform, String successKey) {
        String fullText = editorPane.getText();
        int start = editorPane.getSelectionStart();
        int end = editorPane.getSelectionEnd();
        if (end <= start) {
            logPane.log(I18n.t("log.noSelection"), "warn");
            statusBar.setStatus(I18n.t("status.ready"));
            return;
        }
        String fragment = fullText.substring(start, end);
        if (fragment.length() > MAX_LIVE_TREE_CHARS) {
            logPane.log(I18n.t("log.toolTooLarge"), "warn");
            statusBar.setStatus(I18n.t("status.ready"));
            return;
        }
        boolean wholeDocument = start == 0 && end == fullText.length();
        String baseIndent = baseIndentOf(fullText, start);
        AtomicBoolean cancel = beginOperation();
        Thread.ofVirtual().start(() -> {
            try {
                String transformed = transform.apply(fragment, wholeDocument);
                if (cancel.get()) throw new OperationCancelledException();
                String replacement = wholeDocument ? transformed : addBaseIndent(transformed, baseIndent);
                Platform.runLater(() -> {
                    if (disposed) return;
                    if (!editorPane.getText().equals(fullText)
                            || !editorPane.getSelectedText().equals(fragment)) {
                        logPane.log(I18n.t("log.prettyPrintStale"), "warn");
                        statusBar.setStatus(I18n.t("status.ready"));
                        return;
                    }
                    editorPane.replaceRange(start, end, replacement);
                    logPane.log(I18n.t(successKey), "ok");
                    rebuildTree(editorPane.getText());
                });
            } catch (OperationCancelledException e) {
                Platform.runLater(() -> {
                    if (disposed) return;
                    logPane.log(I18n.t("log.operationCancelled"), "warn");
                    statusBar.setStatus(I18n.t("status.ready"));
                });
            } catch (Exception e) {
                Platform.runLater(() -> {
                    if (disposed) return;
                    logPane.log(I18n.t("log.xmlError", e.getMessage()), "error");
                    statusBar.setStatus(I18n.t("status.ready"));
                });
            } finally {
                endOperation(cancel);
            }
        });
    }

    /** Rimuove dichiarazione e radice fittizia dal risultato di `format()` su un frammento. */
    static String stripWrapperRoot(String formatted) {
        if (formatted == null) return "";
        String s = formatted.strip();
        if (s.startsWith("<?xml")) {
            int end = s.indexOf("?>");
            if (end >= 0) s = s.substring(end + 2).stripLeading();
        }
        if (!s.startsWith("<root")) return s;
        int start = s.indexOf('>');
        int end = s.lastIndexOf("</root>");
        if (start < 0 || end <= start) return s;
        String inner = s.substring(start + 1, end);
        String[] lines = inner.split("\n", -1);
        int from = 0;
        int to = lines.length;
        while (from < to && lines[from].isBlank()) from++;
        while (to > from && lines[to - 1].isBlank()) to--;
        List<String> kept = new ArrayList<>();
        for (int i = from; i < to; i++) {
            String line = lines[i];
            kept.add(line.startsWith(XmlService.INDENT_UNIT)
                ? line.substring(XmlService.INDENT_UNIT.length()) : line);
        }
        return String.join("\n", kept);
    }

    private static String baseIndentOf(String text, int offset) {
        int lineStart = text.lastIndexOf('\n', Math.max(0, offset - 1)) + 1;
        String prefix = text.substring(lineStart, Math.min(offset, text.length()));
        return prefix.isBlank() ? prefix : "";
    }

    static String addBaseIndent(String text, String baseIndent) {
        if (baseIndent == null || baseIndent.isEmpty() || text == null || text.isEmpty()) return text;
        String[] lines = text.split("\n", -1);
        StringBuilder sb = new StringBuilder(text.length() + baseIndent.length() * lines.length);
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) {
                sb.append('\n');
                if (!lines[i].isEmpty()) sb.append(baseIndent);
            }
            sb.append(lines[i]);
        }
        return sb.toString();
    }

    /** Ordina gli attributi di ogni elemento nel documento corrente. */
    public void sortAttributes() {
        String content = editorPane.getText();
        if (content.length() > MAX_LIVE_TREE_CHARS) {
            logPane.log(I18n.t("log.toolTooLarge"), "warn");
            statusBar.setStatus(I18n.t("status.ready"));
            return;
        }
        Charset charset = editorPane.getCharset();
        AtomicBoolean cancel = beginOperation();
        statusBar.setStatus(I18n.t("log.sortingAttributes"));
        Thread.ofVirtual().start(() -> {
            try {
                String result = xmlService.sortAttributes(content, charset, cancel::get);
                Platform.runLater(() -> {
                    if (disposed) return;
                    if (!editorPane.getText().equals(content)) {
                        logPane.log(I18n.t("log.prettyPrintStale"), "warn");
                        statusBar.setStatus(I18n.t("status.ready"));
                        return;
                    }
                    editorPane.replaceText(result);
                    logPane.log(I18n.t("log.sortAttributesDone"), "ok");
                    statusBar.setStatus(I18n.t("status.ready"));
                    rebuildTree(result);
                });
            } catch (OperationCancelledException e) {
                Platform.runLater(() -> {
                    if (disposed) return;
                    logPane.log(I18n.t("log.operationCancelled"), "warn");
                    statusBar.setStatus(I18n.t("status.ready"));
                });
            } catch (Exception e) {
                Platform.runLater(() -> {
                    if (disposed) return;
                    logPane.log(I18n.t("log.sortAttributesFailed", e.getMessage()), "error");
                    statusBar.setStatus(I18n.t("status.ready"));
                });
            } finally {
                endOperation(cancel);
            }
        });
    }

    public void convertCsvToXml() {
        String csv = editorPane.getText();
        if (csv.length() > MAX_LIVE_TREE_CHARS) {
            logPane.log(I18n.t("log.toolTooLarge"), "warn");
            statusBar.setStatus(I18n.t("status.ready"));
            return;
        }

        Dialog<Void> dialog = new Dialog<>();
        dialog.initOwner(owner());
        dialog.setTitle(I18n.t("csv.title"));
        dialog.setHeaderText(I18n.t("csv.header"));

        TextField rootField = new TextField("root");
        TextField rowField = new TextField("row");
        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(8);
        grid.add(new Label(I18n.t("csv.rootElement")), 0, 0);
        grid.add(rootField, 1, 0);
        grid.add(new Label(I18n.t("csv.rowElement")), 0, 1);
        grid.add(rowField, 1, 1);
        Button btnRun = new Button(I18n.t("csv.run"));
        VBox content = new VBox(8, grid, btnRun);
        dialog.getDialogPane().setContent(content);
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);

        btnRun.setOnAction(e -> {
            String root = rootField.getText() == null || rootField.getText().isBlank()
                ? "root" : rootField.getText().trim();
            String row = rowField.getText() == null || rowField.getText().isBlank()
                ? "row" : rowField.getText().trim();
            AtomicBoolean cancel = beginOperation();
            btnRun.setDisable(true);
            Thread.ofVirtual().start(() -> {
                try {
                    String output = new XmlConversionService().csvToXml(csv, root, row);
                    if (cancel.get()) throw new OperationCancelledException();
                    Platform.runLater(() -> {
                        if (disposed) return;
                        if (openTextInNewTab != null) openTextInNewTab.accept(output);
                        logPane.log(I18n.t("log.xmlFromCsvConverted"), "ok");
                        dialog.close();
                    });
                } catch (OperationCancelledException ex) {
                    Platform.runLater(() -> {
                        if (disposed) return;
                        logPane.log(I18n.t("log.operationCancelled"), "warn");
                        btnRun.setDisable(false);
                    });
                } catch (Exception ex) {
                    Platform.runLater(() -> {
                        if (disposed) return;
                        logPane.log(I18n.t("csv.failed", ex.getMessage()), "error");
                        btnRun.setDisable(false);
                    });
                } finally {
                    endOperation(cancel);
                }
            });
        });
        dialog.show();
    }

    public void exploreSchema() {
        Path current = getCurrentPath();
        boolean editing = isXsd(current);
        Path schema = editing ? current : pendingXsdPath != null ? pendingXsdPath : currentXsdPath;
        if (!isXsd(schema)) {
            FileChooser chooser = new FileChooser();
            chooser.setTitle(I18n.t("explorer.title"));
            chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter(I18n.t("filter.xsd"), "*.xsd", "*.XSD"));
            xsdFolderMgr.getXsdFolder().filter(Files::isDirectory).ifPresent(p -> chooser.setInitialDirectory(p.toFile()));
            File file = chooser.showOpenDialog(owner());
            if (file == null) return;
            schema = file.toPath();
        }
        Path source = schema;
        String buffer = editing ? editorPane.getText() : null;
        long token = openGeneration.get();
        Thread.ofVirtual().start(() -> {
            try {
                var model = new SchemaExplorer(source, buffer);
                Platform.runLater(() -> {
                    if (!disposed && token == openGeneration.get()) new SchemaWindow(owner(), model);
                });
            } catch (Exception ex) {
                Platform.runLater(() -> {
                    if (!disposed && token == openGeneration.get())
                        logPane.log(I18n.t("log.openError", ex.getMessage()), "error");
                });
            }
        });
    }

    private static boolean isXsd(Path path) {
        return path != null && path.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".xsd");
    }

    public void generateSampleFromXsd() {
        Path schema = pendingXsdPath != null ? pendingXsdPath : currentXsdPath;
        if (schema == null) {
            logPane.log(I18n.t("log.noSchema"), "warn");
            loadXsd();
            return;
        }
        Thread.ofVirtual().start(() -> {
            try {
                String sample = new XsdSampleGenerator().generate(schema);
                Platform.runLater(() -> {
                    if (disposed) return;
                    if (openTextInNewTab != null) openTextInNewTab.accept(sample);
                    logPane.log(I18n.t("log.sampleGenerated", schema.getFileName()), "ok");
                });
            } catch (Exception e) {
                Platform.runLater(() -> {
                    if (!disposed) logPane.log(I18n.t("log.xmlError", e.getMessage()), "error");
                });
            }
        });
    }

    public void inferXsdFromDocument() {
        openTransformed(editorPane.getText(),
            text -> new XsdInferenceService().infer(text), "log.xsdInferred");
    }

    public void convertToJson() {
        openTransformed(editorPane.getText(),
            text -> new XmlConversionService().xmlToJson(text), "log.jsonConverted");
    }

    public void convertFromJson() {
        openTransformed(editorPane.getText(),
            text -> new XmlConversionService().jsonToXml(text), "log.xmlConverted");
    }

    public void convertToCsv() {
        openTransformed(editorPane.getText(),
            text -> new XmlConversionService().xmlToCsv(text), "log.csvConverted");
    }

    public void showXsltDialog() {
        FileChooser fc = new FileChooser();
        fc.setTitle(I18n.t("filechooser.loadXslt"));
        fc.getExtensionFilters().addAll(
            new FileChooser.ExtensionFilter(I18n.t("filter.xslt"), "*.xsl", "*.xslt"),
            new FileChooser.ExtensionFilter(I18n.t("filter.allFiles"), "*.*"));
        if (getCurrentPath() != null && getCurrentPath().getParent() != null) {
            fc.setInitialDirectory(getCurrentPath().getParent().toFile());
        }
        java.io.File chosen = fc.showOpenDialog(owner());
        if (chosen == null) return;
        Path stylesheet = chosen.toPath();

        Dialog<Void> dialog = new Dialog<>();
        dialog.initOwner(owner());
        dialog.setTitle(I18n.t("xslt.title"));
        dialog.setHeaderText(I18n.t("xslt.header", stylesheet.getFileName()));

        TextArea paramsArea = new TextArea();
        paramsArea.setPromptText(I18n.t("xslt.paramsPrompt"));
        paramsArea.setPrefRowCount(4);
        Label paramsLabel = new Label(I18n.t("xslt.params"));
        Button btnRun = new Button(I18n.t("xslt.run"));
        VBox content = new VBox(8, paramsLabel, paramsArea, btnRun);
        dialog.getDialogPane().setContent(content);
        dialog.getDialogPane().setPrefWidth(560);
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);

        btnRun.setOnAction(e -> {
            Map<String, String> params = new LinkedHashMap<>();
            for (String rawLine : paramsArea.getText().split("\\R")) {
                String line = rawLine.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                int eq = line.indexOf('=');
                String name = eq > 0 ? line.substring(0, eq).trim() : "";
                if (eq < 0 || !name.matches("[A-Za-z_][A-Za-z0-9_.\\-]*")) {
                    logPane.log(I18n.t("xslt.invalidParams", rawLine), "error");
                    return;
                }
                params.put(name, line.substring(eq + 1));
            }

            String xml = editorPane.getText();
            Charset charset = editorPane.getCharset();
            AtomicBoolean cancel = beginOperation();
            btnRun.setDisable(true);
            statusBar.setStatus(I18n.t("log.xsltRunning"));
            Thread.ofVirtual().start(() -> {
                try {
                    String output = runXslt(xml, charset, stylesheet, params, cancel::get);
                    if (cancel.get()) throw new OperationCancelledException();
                    Platform.runLater(() -> {
                        if (disposed) return;
                        if (openTextInNewTab != null) openTextInNewTab.accept(output);
                        logPane.log(I18n.t("xslt.done"), "ok");
                        statusBar.setStatus(I18n.t("status.ready"));
                        dialog.close();
                    });
                } catch (OperationCancelledException ex) {
                    Platform.runLater(() -> {
                        if (disposed) return;
                        logPane.log(I18n.t("log.operationCancelled"), "warn");
                        statusBar.setStatus(I18n.t("status.ready"));
                        btnRun.setDisable(false);
                    });
                } catch (Exception ex) {
                    Platform.runLater(() -> {
                        if (disposed) return;
                        logPane.log(I18n.t("xslt.failed", ex.getMessage()), "error");
                        statusBar.setStatus(I18n.t("status.ready"));
                        btnRun.setDisable(false);
                    });
                } finally {
                    endOperation(cancel);
                }
            });
        });
        dialog.show();
    }

    private String runXslt(String xml, Charset charset, Path stylesheet,
                           Map<String, String> params, BooleanSupplier cancelled) throws Exception {
        XsltService service = new XsltService();
        if (xml.length() <= MAX_LIVE_TREE_CHARS) {
            return service.transform(xml, stylesheet, params, cancelled);
        }
        Path input = null;
        Path output = null;
        try {
            input = Files.createTempFile("xmleditor-xslt-in-", ".xml");
            output = Files.createTempFile("xmleditor-xslt-out-", ".xml");
            Files.writeString(input, xml, charset);
            service.transform(input, stylesheet, output, params, cancelled);
            return Files.readString(output, StandardCharsets.UTF_8);
        } catch (SAXParseException malformed) {
            throw malformed;
        } finally {
            if (input != null) {
                try { Files.deleteIfExists(input); } catch (IOException ignored) { }
            }
            if (output != null) {
                try { Files.deleteIfExists(output); } catch (IOException ignored) { }
            }
        }
    }

    public void showXPathDialog() {
        Dialog<Void> dialog = new Dialog<>();
        dialog.initOwner(owner());
        dialog.setTitle(I18n.t("xpath.title"));
        dialog.setHeaderText(I18n.t("xpath.header"));

        TextField expression = new TextField();
        expression.setPromptText(I18n.t("xpath.prompt"));
        Button btnRun = new Button(I18n.t("xpath.run"));
        Button btnCopy = new Button(I18n.t("dialog.copy"));
        ListView<String> results = new ListView<>();
        VBox.setVgrow(results, Priority.ALWAYS);
        HBox controls = new HBox(8, expression, btnRun, btnCopy);
        HBox.setHgrow(expression, Priority.ALWAYS);
        VBox content = new VBox(8, controls, results);
        dialog.getDialogPane().setContent(content);
        dialog.getDialogPane().setPrefWidth(700);
        dialog.getDialogPane().setPrefHeight(420);
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);

        AtomicLong queryGeneration = new AtomicLong();
        Runnable runQuery = () -> {
            long generation = queryGeneration.incrementAndGet();
            String query = expression.getText() == null ? "" : expression.getText().trim();
            if (query.isBlank()) return;
            String xml = editorPane.getText();
            if (xml.length() > MAX_LIVE_TREE_CHARS) {
                results.getItems().setAll(I18n.t("log.toolTooLarge"));
                logPane.log(I18n.t("log.toolTooLarge"), "warn");
                return;
            }
            Thread.ofVirtual().start(() -> {
                try {
                    var found = new XPathService().evaluate(xml, query).stream()
                        .map(r -> r.path() + "  =  " + r.value()).toList();
                    Platform.runLater(() -> {
                        if (disposed || generation != queryGeneration.get()) return;
                        if (found.isEmpty()) {
                            results.getItems().setAll(I18n.t("search.noResults"));
                        } else {
                            results.getItems().setAll(found);
                        }
                    });
                } catch (Exception e) {
                    Platform.runLater(() -> {
                        if (disposed || generation != queryGeneration.get()) return;
                        results.getItems().setAll(I18n.t("xpath.invalid", e.getMessage()));
                    });
                }
            });
        };
        btnRun.setOnAction(e -> runQuery.run());
        expression.setOnAction(e -> runQuery.run());
        btnCopy.setOnAction(e -> {
            String selected = results.getSelectionModel().getSelectedItem();
            if (selected != null) copyToClipboard(selected);
        });
        results.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2) {
                String selected = results.getSelectionModel().getSelectedItem();
                if (selected != null) copyToClipboard(selected);
            }
        });
        dialog.show();
    }

    public void compareWithFile() {
        if (editorPane.getText().length() > MAX_LIVE_TREE_CHARS) {
            logPane.log(I18n.t("log.toolTooLarge"), "warn");
            statusBar.setStatus(I18n.t("status.ready"));
            return;
        }
        FileChooser fc = new FileChooser();
        fc.setTitle(I18n.t("filechooser.open"));
        fc.getExtensionFilters().addAll(
            new FileChooser.ExtensionFilter(I18n.t("filter.xml"), "*.xml"),
            new FileChooser.ExtensionFilter(I18n.t("filter.allFiles"), "*.*"));
        java.io.File file = fc.showOpenDialog(owner());
        if (file == null) return;
        Path other = file.toPath();
        String left = editorPane.getText();
        try {
            if (Files.size(other) > MAX_LIVE_TREE_CHARS) {
                logPane.log(I18n.t("log.toolTooLarge"), "warn");
                statusBar.setStatus(I18n.t("status.ready"));
                return;
            }
        } catch (IOException e) {
            logPane.log(I18n.t("log.xmlError", e.getMessage()), "error");
            return;
        }
        statusBar.setStatus(I18n.t("log.loading", other.getFileName()));
        Thread.ofVirtual().start(() -> {
            try {
                String right = readTextNormalized(other);
                var entries = new XmlDiffService().compare(left, right);
                Platform.runLater(() -> {
                    if (!disposed) showDiffDialog(entries, left);
                });
            } catch (Exception e) {
                Platform.runLater(() -> {
                    if (!disposed) logPane.log(I18n.t("log.xmlError", e.getMessage()), "error");
                });
            }
        });
    }

    private void showDiffDialog(List<XmlDiffService.DiffEntry> entries, String leftText) {
        Dialog<Void> dialog = new Dialog<>();
        dialog.initOwner(owner());
        dialog.setTitle(I18n.t("dialog.diff.title"));
        dialog.setHeaderText(I18n.t("dialog.diff.header", entries.size()));

        TableView<XmlDiffService.DiffEntry> table = new TableView<>();
        TableColumn<XmlDiffService.DiffEntry, String> typeCol =
            new TableColumn<>(I18n.t("diff.type"));
        typeCol.setCellValueFactory(d -> new javafx.beans.property.SimpleStringProperty(diffLabel(d.getValue())));
        typeCol.setPrefWidth(140);
        TableColumn<XmlDiffService.DiffEntry, String> pathCol =
            new TableColumn<>(I18n.t("diff.path"));
        pathCol.setCellValueFactory(d -> new javafx.beans.property.SimpleStringProperty(d.getValue().path()));
        pathCol.setPrefWidth(220);
        TableColumn<XmlDiffService.DiffEntry, String> leftCol =
            new TableColumn<>(I18n.t("diff.current"));
        leftCol.setCellValueFactory(d -> new javafx.beans.property.SimpleStringProperty(
            abbreviateCell(d.getValue().leftValue())));
        leftCol.setPrefWidth(200);
        TableColumn<XmlDiffService.DiffEntry, String> rightCol =
            new TableColumn<>(I18n.t("diff.other"));
        rightCol.setCellValueFactory(d -> new javafx.beans.property.SimpleStringProperty(
            abbreviateCell(d.getValue().rightValue())));
        rightCol.setPrefWidth(200);
        table.getColumns().addAll(typeCol, pathCol, leftCol, rightCol);
        table.getItems().setAll(entries);
        VBox.setVgrow(table, Priority.ALWAYS);

        ComboBox<String> filter = new ComboBox<>();
        filter.getItems().setAll(
            I18n.t("diff.filterAll"), I18n.t("diff.added"), I18n.t("diff.removed"),
            I18n.t("diff.filterChanged"));
        filter.getSelectionModel().selectFirst();
        filter.setOnAction(e -> {
            int choice = filter.getSelectionModel().getSelectedIndex();
            List<XmlDiffService.DiffEntry> shown = entries.stream()
                .filter(en -> choice == 0
                    || (choice == 1 && en.kind() == XmlDiffService.Kind.ADDED)
                    || (choice == 2 && en.kind() == XmlDiffService.Kind.REMOVED)
                    || (choice == 3 && en.kind() != XmlDiffService.Kind.ADDED
                        && en.kind() != XmlDiffService.Kind.REMOVED))
                .toList();
            table.getItems().setAll(shown);
        });

        Label emptyHint = new Label(I18n.t("dialog.diff.none"));
        emptyHint.setVisible(entries.isEmpty());
        emptyHint.setManaged(entries.isEmpty());

        dialog.getDialogPane().setContent(new VBox(8, filter, table, emptyHint));
        dialog.getDialogPane().setPrefWidth(820);
        dialog.getDialogPane().setPrefHeight(440);
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);

        table.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2) {
                var selected = table.getSelectionModel().getSelectedItem();
                if (selected != null) goToDiffEntry(selected, leftText);
            }
        });
        dialog.show();
    }

    private static String abbreviateCell(String value) {
        if (value == null) return "";
        String flat = value.replaceAll("\\s+", " ").trim();
        return flat.length() <= 120 ? flat : flat.substring(0, 117) + "…";
    }

    private enum FolderDiffKind { SAME, DIFFERENT, ONLY_LEFT, ONLY_RIGHT, TOO_LARGE, ERROR }

    private record FolderDiffRow(String relative, FolderDiffKind kind, int differences,
                                 String detail, Path targetFile, int line) {}

    public void compareFolders() {
        DirectoryChooser chooser = new DirectoryChooser();
        chooser.setTitle(I18n.t("diff.folderCurrent"));
        if (getCurrentPath() != null && getCurrentPath().getParent() != null) {
            chooser.setInitialDirectory(getCurrentPath().getParent().toFile());
        }
        java.io.File leftDir = chooser.showDialog(owner());
        if (leftDir == null) return;
        chooser.setTitle(I18n.t("diff.folderOther"));
        chooser.setInitialDirectory(leftDir);
        java.io.File rightDir = chooser.showDialog(owner());
        if (rightDir == null) return;

        Path leftRoot = leftDir.toPath();
        Path rightRoot = rightDir.toPath();
        AtomicBoolean cancel = beginOperation();
        statusBar.setStatus(I18n.t("log.diffFolderRunning",
            leftRoot.getFileName() + " ↔ " + rightRoot.getFileName()));

        Thread.ofVirtual().start(() -> {
            try {
                Map<String, Path> leftFiles = collectXmlByRelative(leftRoot);
                Map<String, Path> rightFiles = collectXmlByRelative(rightRoot);
                java.util.TreeSet<String> relatives = new java.util.TreeSet<>();
                relatives.addAll(leftFiles.keySet());
                relatives.addAll(rightFiles.keySet());

                List<FolderDiffRow> rows = new ArrayList<>();
                for (String relative : relatives) {
                    if (cancel.get()) throw new OperationCancelledException();
                    Path left = leftFiles.get(relative);
                    Path right = rightFiles.get(relative);
                    if (left == null) {
                        rows.add(new FolderDiffRow(relative, FolderDiffKind.ONLY_RIGHT,
                            0, relative, right, 0));
                    } else if (right == null) {
                        rows.add(new FolderDiffRow(relative, FolderDiffKind.ONLY_LEFT,
                            0, relative, left, 0));
                    } else if (Files.size(left) > MAX_LIVE_TREE_CHARS
                            || Files.size(right) > MAX_LIVE_TREE_CHARS) {
                        rows.add(new FolderDiffRow(relative, FolderDiffKind.TOO_LARGE,
                            0, relative, left, 0));
                    } else {
                        try {
                            String leftText = readTextNormalized(left);
                            String rightText = readTextNormalized(right);
                            var entries = new XmlDiffService().compare(leftText, rightText);
                            if (entries.isEmpty()) {
                                rows.add(new FolderDiffRow(relative, FolderDiffKind.SAME,
                                    0, "", left, 0));
                            } else {
                                var first = entries.get(0);
                                rows.add(new FolderDiffRow(relative, FolderDiffKind.DIFFERENT,
                                    entries.size(), first.path() + "  " + first.detail(),
                                    left, lineOfDiffEntry(first, leftText)));
                            }
                        } catch (OperationCancelledException e) {
                            throw e;
                        } catch (Exception e) {
                            rows.add(new FolderDiffRow(relative, FolderDiffKind.ERROR,
                                0, String.valueOf(e.getMessage()), left, 0));
                        }
                    }
                }
                Platform.runLater(() -> {
                    if (!disposed) showFolderDiffDialog(rows);
                });
            } catch (OperationCancelledException e) {
                Platform.runLater(() -> {
                    if (disposed) return;
                    logPane.log(I18n.t("log.operationCancelled"), "warn");
                    statusBar.setStatus(I18n.t("status.ready"));
                });
            } catch (IOException e) {
                Platform.runLater(() -> {
                    if (disposed) return;
                    logPane.log(I18n.t("log.xmlError", e.getMessage()), "error");
                    statusBar.setStatus(I18n.t("status.ready"));
                });
            } finally {
                endOperation(cancel);
            }
        });
    }

    private static Map<String, Path> collectXmlByRelative(Path root) throws IOException {
        Map<String, Path> files = new java.util.TreeMap<>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, java.nio.file.attribute.BasicFileAttributes attrs) {
                if (attrs.isRegularFile()
                        && file.getFileName().toString()
                            .toLowerCase(java.util.Locale.ROOT).endsWith(".xml")) {
                    String relative = root.relativize(file).toString().replace('\\', '/');
                    files.put(relative, file);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) {
                return FileVisitResult.CONTINUE;
            }
        });
        return files;
    }

    private void showFolderDiffDialog(List<FolderDiffRow> rows) {
        long different = rows.stream()
            .filter(r -> r.kind() == FolderDiffKind.DIFFERENT).count();
        Dialog<Void> dialog = new Dialog<>();
        dialog.initOwner(owner());
        dialog.setTitle(I18n.t("diff.folderTitle"));
        dialog.setHeaderText(I18n.t("diff.folderSummary", rows.size(), different));

        ListView<FolderDiffRow> list = new ListView<>();
        list.getItems().setAll(rows);
        list.setCellFactory(lv -> new ListCell<>() {
            @Override
            protected void updateItem(FolderDiffRow row, boolean empty) {
                super.updateItem(row, empty);
                if (empty || row == null) {
                    setText(null);
                } else {
                    String symbol = switch (row.kind()) {
                        case SAME -> "✔";
                        case DIFFERENT -> "✖";
                        default -> "⚠";
                    };
                    setText(symbol + " " + row.relative() + "  [" + folderDiffLabel(row.kind()) + "]"
                        + (row.differences() > 0 ? " (" + row.differences() + ")" : "")
                        + (row.detail() == null || row.detail().isBlank() ? "" : "  " + row.detail()));
                }
            }
        });
        VBox.setVgrow(list, Priority.ALWAYS);
        dialog.getDialogPane().setContent(list);
        dialog.getDialogPane().setPrefWidth(760);
        dialog.getDialogPane().setPrefHeight(440);
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);

        list.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2) {
                FolderDiffRow row = list.getSelectionModel().getSelectedItem();
                if (row != null && row.targetFile() != null && openFileAtLineInNewTab != null) {
                    openFileAtLineInNewTab.accept(row.targetFile(), row.line());
                    dialog.close();
                }
            }
        });
        dialog.show();
    }

    private static String folderDiffLabel(FolderDiffKind kind) {
        return I18n.t(switch (kind) {
            case SAME -> "diff.same";
            case DIFFERENT -> "diff.different";
            case ONLY_LEFT -> "diff.onlyLeft";
            case ONLY_RIGHT -> "diff.onlyRight";
            case TOO_LARGE -> "diff.tooLarge";
            case ERROR -> "diff.error";
        });
    }

    private String readTextNormalized(Path file) throws IOException {
        Charset charset = detectCharset(file);
        String raw;
        try {
            raw = Files.readString(file, charset);
        } catch (CharacterCodingException e) {
            raw = Files.readString(file, StandardCharsets.ISO_8859_1);
        }
        return normalizeLineEndings(stripLeadingBom(raw));
    }

    private static String diffLabel(XmlDiffService.DiffEntry entry) {
        return I18n.t(switch (entry.kind()) {
            case ADDED -> "diff.added";
            case REMOVED -> "diff.removed";
            case TAG_CHANGED -> "diff.tagChanged";
            case TEXT_CHANGED -> "diff.textChanged";
            case ATTRIBUTE_CHANGED -> "diff.attributeChanged";
        });
    }

    private void goToDiffEntry(XmlDiffService.DiffEntry entry, String leftText) {
        int line = lineOfDiffEntry(entry, leftText);
        if (line > 0) editorPane.goToLine(line);
    }

    /** Riga (1-based) dell’ennesima occorrenza del tag indicato dal percorso, o 0. */
    static int lineOfDiffEntry(XmlDiffService.DiffEntry entry, String leftText) {
        String needle = "<" + entry.tag();
        int occurrence = 1;
        // L’indice, se presente, è sull’ultimo segmento del percorso.
        String lastSegment = entry.path().substring(entry.path().lastIndexOf('/') + 1);
        var im = java.util.regex.Pattern.compile("\\[(\\d+)\\]$").matcher(lastSegment);
        if (im.find()) occurrence = Integer.parseInt(im.group(1));

        int seen = 0;
        int idx = 0;
        while (idx < leftText.length()) {
            int at = leftText.indexOf(needle, idx);
            if (at < 0) return 0;
            int after = at + needle.length();
            if (after < leftText.length()) {
                char c = leftText.charAt(after);
                if (Character.isWhitespace(c) || c == '>' || c == '/') {
                    seen++;
                    if (seen == occurrence) {
                        int line = 1;
                        for (int i = 0; i < at; i++) if (leftText.charAt(i) == '\n') line++;
                        return line;
                    }
                }
            }
            idx = at + needle.length();
        }
        return 0;
    }

    private record BatchRow(Path file, String status, Path schema, String detail, int line) {}

    public void batchValidateFolder() {
        Path active = pendingXsdPath != null ? pendingXsdPath : currentXsdPath;
        Path fixed = isSchematron(active) ? active : null;
        if (fixed == null && !xsdFolderMgr.isConfigured()) {
            logPane.log(I18n.t("log.noSchema"), "warn");
            return;
        }
        DirectoryChooser dc = new DirectoryChooser();
        dc.setTitle(I18n.t("menu.xml.batchValidate") + (fixed == null ? "" : " — " + fixed.getFileName()));
        java.io.File dir = dc.showDialog(owner());
        if (dir == null) return;
        Path folder = dir.toPath();
        AtomicBoolean cancel = beginOperation();
        statusBar.setStatus(I18n.t("log.batchRunning", folder.getFileName()));

        Thread.ofVirtual().start(() -> {
            List<BatchRow> rows = new ArrayList<>();
            try {
                var results = new BatchValidationService(xmlService).validateFolder(
                    folder, xsdFolderMgr, fixed, cancel::get,
                    (done, total) -> Platform.runLater(() -> {
                        if (!disposed) statusBar.setStatus(
                            I18n.t("log.batchProgress", done, total));
                    }));
                results.forEach(r -> rows.add(toBatchRow(r)));
            } catch (OperationCancelledException e) {
                Platform.runLater(() -> {
                    if (disposed) return;
                    logPane.log(I18n.t("log.operationCancelled"), "warn");
                    statusBar.setStatus(I18n.t("status.ready"));
                });
                return;
            } catch (IOException e) {
                Platform.runLater(() -> {
                    if (!disposed) logPane.log(I18n.t("log.xmlError", e.getMessage()), "error");
                });
                return;
            } finally {
                endOperation(cancel);
            }
            Platform.runLater(() -> {
                if (!disposed) showBatchDialog(rows, folder);
            });
        });
    }

    private BatchRow toBatchRow(BatchValidationService.Result result) {
        String status = switch (result.status()) {
            case VALID -> I18n.t("batch.valid");
            case INVALID, ERROR -> I18n.t("batch.invalid");
            case NO_SCHEMA -> I18n.t("batch.noSchema");
            case SCHEMA_INVALID -> I18n.t("status.schemaInvalid");
        };
        return new BatchRow(result.file(), status, result.schema(), result.detail(), result.line());
    }

    private void showBatchDialog(List<BatchRow> rows, Path folder) {
        long valid = rows.stream().filter(r -> r.status().equals(I18n.t("batch.valid"))).count();
        long noSchema = rows.stream().filter(r -> r.status().equals(I18n.t("batch.noSchema"))).count();
        long invalid = rows.size() - valid - noSchema;

        Dialog<Void> dialog = new Dialog<>();
        dialog.initOwner(owner());
        dialog.setTitle(I18n.t("batch.title"));
        dialog.setHeaderText(I18n.t("batch.summary", rows.size(), valid, invalid, noSchema));

        ListView<BatchRow> list = new ListView<>();
        list.getItems().setAll(rows);
        list.setCellFactory(lv -> new ListCell<>() {
            @Override
            protected void updateItem(BatchRow row, boolean empty) {
                super.updateItem(row, empty);
                if (empty || row == null) {
                    setText(null);
                } else {
                    String symbol = row.status().equals(I18n.t("batch.valid")) ? "✔" : "✖";
                    setText(symbol + " " + folder.relativize(row.file()) + "  [" + row.status() + "] "
                        + (row.schema() != null ? row.schema().getFileName() + "  " : "") + row.detail());
                }
            }
        });
        VBox.setVgrow(list, Priority.ALWAYS);

        Button btnExport = new Button(I18n.t("batch.export"));
        btnExport.setOnAction(e -> exportBatchCsv(rows));

        VBox content = new VBox(8, list, btnExport);
        dialog.getDialogPane().setContent(content);
        dialog.getDialogPane().setPrefWidth(760);
        dialog.getDialogPane().setPrefHeight(460);
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);

        list.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2) {
                BatchRow row = list.getSelectionModel().getSelectedItem();
                if (row != null && openFileAtLineInNewTab != null) {
                    openFileAtLineInNewTab.accept(row.file(), row.line());
                    dialog.close();
                }
            }
        });
        dialog.show();
    }

    private void exportBatchCsv(List<BatchRow> rows) {
        FileChooser fc = new FileChooser();
        fc.setTitle(I18n.t("filechooser.save"));
        fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("CSV", "*.csv"));
        java.io.File file = fc.showSaveDialog(owner());
        if (file == null) return;
        StringBuilder sb = new StringBuilder("file,status,schema,line,detail\n");
        for (BatchRow row : rows) {
            sb.append(csvEscape(row.file().toString())).append(',')
                .append(csvEscape(row.status())).append(',')
                .append(csvEscape(row.schema() == null ? "" : row.schema().toString())).append(',')
                .append(row.line()).append(',')
                .append(csvEscape(row.detail())).append('\n');
        }
        try {
            Files.writeString(file.toPath(), sb.toString(), StandardCharsets.UTF_8);
            logPane.log(I18n.t("log.saved", file.toPath()), "ok");
        } catch (IOException e) {
            logPane.log(I18n.t("log.saveError", e.getMessage()), "error");
        }
    }

    private static String csvEscape(String value) {
        String v = value == null ? "" : value;
        return v.contains(",") || v.contains("\"") || v.contains("\n")
            ? '"' + v.replace("\"", "\"\"") + '"' : v;
    }

    public void searchInFiles() {
        DirectoryChooser dc = new DirectoryChooser();
        dc.setTitle(I18n.t("filechooser.xsdFolder"));
        if (getCurrentPath() != null && getCurrentPath().getParent() != null) {
            dc.setInitialDirectory(getCurrentPath().getParent().toFile());
        }
        java.io.File dir = dc.showDialog(owner());
        if (dir == null) return;

        Dialog<String> queryDialog = new Dialog<>();
        queryDialog.initOwner(owner());
        queryDialog.setTitle(I18n.t("filesearch.title"));
        queryDialog.setHeaderText(I18n.t("filesearch.header", dir.toPath().getFileName()));
        TextField queryField = new TextField();
        queryField.setPromptText(I18n.t("search.prompt"));
        CheckBox caseBox = new CheckBox(I18n.t("search.matchCase"));
        CheckBox regexBox = new CheckBox(I18n.t("search.regex"));
        GridPane queryGrid = new GridPane();
        queryGrid.setHgap(10);
        queryGrid.setVgap(8);
        queryGrid.add(new Label(I18n.t("search.prompt")), 0, 0);
        queryGrid.add(queryField, 1, 0);
        queryGrid.add(caseBox, 1, 1);
        queryGrid.add(regexBox, 1, 2);
        queryDialog.getDialogPane().setContent(queryGrid);
        ButtonType btnSearch = new ButtonType(I18n.t("filesearch.search"), ButtonBar.ButtonData.OK_DONE);
        queryDialog.getDialogPane().getButtonTypes().setAll(btnSearch,
            new ButtonType(I18n.t("dialog.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE));
        queryDialog.setResultConverter(button ->
            button == btnSearch ? queryField.getText() : null);
        var queryOpt = queryDialog.showAndWait();
        if (queryOpt.isEmpty() || queryOpt.get() == null || queryOpt.get().isBlank()) return;

        Path folder = dir.toPath();
        String query = queryOpt.get();
        boolean caseSensitive = caseBox.isSelected();
        boolean useRegex = regexBox.isSelected();
        AtomicBoolean cancel = beginOperation();
        Thread.ofVirtual().start(() -> {
            try {
                var matches = new FileSearchService().search(
                    folder, query, caseSensitive, useRegex, 500, cancel::get);
                Platform.runLater(() -> {
                    if (!disposed) showFileSearchDialog(matches, folder, query, caseSensitive, useRegex);
                });
            } catch (OperationCancelledException e) {
                Platform.runLater(() -> {
                    if (!disposed) logPane.log(I18n.t("log.operationCancelled"), "warn");
                });
            } catch (IllegalArgumentException e) {
                Platform.runLater(() -> {
                    if (!disposed) logPane.log(
                        useRegex ? I18n.t("search.invalidRegex", e.getMessage())
                            : I18n.t("log.xmlError", e.getMessage()), "error");
                });
            } catch (IOException e) {
                Platform.runLater(() -> {
                    if (!disposed) logPane.log(I18n.t("log.xmlError", e.getMessage()), "error");
                });
            } finally {
                endOperation(cancel);
            }
        });
    }

    private void showFileSearchDialog(List<FileSearchService.Match> matches, Path folder,
                                      String query, boolean caseSensitive, boolean useRegex) {
        Dialog<Void> dialog = new Dialog<>();
        dialog.initOwner(owner());
        dialog.setTitle(I18n.t("filesearch.title"));
        dialog.setHeaderText(I18n.t("filesearch.results", matches.size()));

        ListView<FileSearchService.Match> list = new ListView<>();
        list.getItems().setAll(matches);
        list.setCellFactory(lv -> new ListCell<>() {
            @Override
            protected void updateItem(FileSearchService.Match match, boolean empty) {
                super.updateItem(match, empty);
                if (empty || match == null) {
                    setText(null);
                } else {
                    setText(folder.relativize(match.file()) + ":" + match.line() + ":"
                        + match.column() + "  " + match.snippet());
                }
            }
        });
        VBox.setVgrow(list, Priority.ALWAYS);

        TextField replacementField = new TextField();
        replacementField.setPromptText(I18n.t("search.replacePrompt"));
        HBox.setHgrow(replacementField, Priority.ALWAYS);
        Button btnReplace = new Button(I18n.t("search.replaceAll"));
        btnReplace.setDisable(matches.isEmpty());
        btnReplace.setOnAction(e -> {
            Alert confirm = new Alert(Alert.AlertType.CONFIRMATION);
            confirm.initOwner(dialog.getDialogPane().getScene().getWindow());
            confirm.setTitle(I18n.t("filesearch.replaceAll"));
            confirm.setHeaderText(I18n.t("filesearch.replaceConfirm", matches.size()));
            if (confirm.showAndWait().filter(b -> b.getButtonData() == ButtonBar.ButtonData.OK_DONE).isEmpty()) {
                return;
            }
            String replacement = replacementField.getText() == null ? "" : replacementField.getText();
            AtomicBoolean cancel = beginOperation();
            btnReplace.setDisable(true);
            Thread.ofVirtual().start(() -> {
                try {
                    var result = new FileSearchService().replace(
                        folder, query, replacement, caseSensitive, useRegex, cancel::get);
                    Platform.runLater(() -> {
                        if (disposed) return;
                        logPane.log(I18n.t("filesearch.replaced",
                            result.replacements(), result.filesChanged()), "ok");
                        dialog.close();
                    });
                } catch (OperationCancelledException ex) {
                    Platform.runLater(() -> {
                        if (disposed) return;
                        logPane.log(I18n.t("log.operationCancelled"), "warn");
                        btnReplace.setDisable(false);
                    });
                } catch (IllegalArgumentException ex) {
                    Platform.runLater(() -> {
                        if (disposed) return;
                        logPane.log(useRegex
                                ? I18n.t("search.invalidRegex", ex.getMessage())
                                : I18n.t("log.xmlError", ex.getMessage()), "error");
                        btnReplace.setDisable(false);
                    });
                } catch (IOException ex) {
                    Platform.runLater(() -> {
                        if (disposed) return;
                        logPane.log(I18n.t("log.xmlError", ex.getMessage()), "error");
                        btnReplace.setDisable(false);
                    });
                } finally {
                    endOperation(cancel);
                }
            });
        });
        HBox replaceRow = new HBox(8, replacementField, btnReplace);

        dialog.getDialogPane().setContent(new VBox(8, list, replaceRow));
        dialog.getDialogPane().setPrefWidth(760);
        dialog.getDialogPane().setPrefHeight(420);
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);

        list.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2) {
                var match = list.getSelectionModel().getSelectedItem();
                if (match != null && openFileAtLineInNewTab != null) {
                    openFileAtLineInNewTab.accept(match.file(), match.line());
                    dialog.close();
                }
            }
        });
        dialog.show();
    }

    // ──────────────────────────────────────────────
    // XSD
    // ──────────────────────────────────────────────

    /**
     * Imposta la cartella globale degli XSD (persiste tra sessioni).
     * Mostra un DirectoryChooser; se la cartella era già impostata la usa come punto di partenza.
     */
    public void setXsdFolder() {
        DirectoryChooser dc = new DirectoryChooser();
        dc.setTitle(I18n.t("filechooser.xsdFolder"));
        xsdFolderMgr.getXsdFolder().ifPresent(f -> dc.setInitialDirectory(f.toFile()));
        File dir = dc.showDialog(owner());
        if (dir == null) return;
        xsdFolderMgr.setXsdFolder(dir.toPath());
        int count = xsdFolderMgr.listAvailableSchemas().size();
        logPane.log(I18n.t("log.xsdFolderSet", dir.getAbsolutePath(), count), "ok");
        statusBar.setStatus(I18n.t("status.xsdFolder", dir.getName(), count));
    }

    private static boolean isSchematron(Path path) {
        return path != null && path.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".sch");
    }

    /** Lo schema selezionato ha priorità sulla cartella per il documento corrente. */
    public void loadXsd() {
        FileChooser fc = new FileChooser();
        fc.setTitle(I18n.t("filechooser.loadXsd"));
        fc.getExtensionFilters().add(new FileChooser.ExtensionFilter(
            I18n.t("filter.schema"), "*.xsd", "*.dtd", "*.rng", "*.rnc", "*.sch", "*.SCH"));
        xsdFolderMgr.getXsdFolder().ifPresent(f -> fc.setInitialDirectory(f.toFile()));
        File file = fc.showOpenDialog(owner());
        if (file == null) return;
        installXsd(file.toPath());
    }

    /**
     * Imposta lo schema attivo della sessione. Con una cartella configurata copia
     * lo schema e, ricorsivamente, gli XSD che importa, mantenendone la struttura
     * relativa; se la copia fallisce si usa comunque il file scelto.
     */
    private void installXsd(Path chosen) {
        Path path = chosen.toAbsolutePath().normalize();
        long gen = xsdInstallGeneration.incrementAndGet();
        // Gli include Schematron sono relativi al file .sch originale.
        if (isSchematron(path) || !xsdFolderMgr.isConfigured()) {
            pendingXsdPath = null;
            currentXsdPath = path;
            logPane.log(I18n.t("log.xsdLoaded", path.getFileName()), "ok");
            statusBar.setStatus((isSchematron(path) ? "Schematron: " : "XSD: ") + path.getFileName());
            return;
        }

        // La copia può toccare molti file: mai sul thread FX. Nel frattempo
        // l'originale resta subito usable per la validazione (pendingXsdPath).
        pendingXsdPath = path;
        statusBar.setStatus(I18n.t("log.xsdImporting", path.getFileName()));
        Thread.ofVirtual().start(() -> {
            try {
                XsdFolderManager.SchemaImportResult result = xsdFolderMgr.importSchemaTree(path);
                Platform.runLater(() -> {
                    if (disposed || gen != xsdInstallGeneration.get()) return;
                    pendingXsdPath = null;
                    currentXsdPath = result.mainSchema();
                    logPane.log(I18n.t("log.xsdImported",
                        result.mainSchema().getFileName(), result.copiedFiles()), "ok");
                    result.warnings().forEach(w ->
                        logPane.log(I18n.t("log.xsdImportWarning", w), "warn"));
                    statusBar.setStatus("XSD: " + result.mainSchema().getFileName());
                });
            } catch (Exception e) {
                Platform.runLater(() -> {
                    if (disposed || gen != xsdInstallGeneration.get()) return;
                    pendingXsdPath = null;
                    // Una cartella non scrivibile non deve impedire la validazione
                    logPane.log(I18n.t("log.xsdCopyFailed", e.getMessage()), "warn");
                    currentXsdPath = path;
                    statusBar.setStatus("XSD: " + path.getFileName());
                });
            }
        });
    }

    public void showTable() {
        String text = editorPane.getText();
        long token = openGeneration.get();
        statusBar.setStatus(I18n.t("grid.title"));
        Thread.ofVirtual().start(() -> {
            try {
                var model = new XmlTable(text);
                Platform.runLater(() -> {
                    if (disposed || token != openGeneration.get()) return;
                    statusBar.setStatus(I18n.t("status.ready"));
                    if (!text.equals(editorPane.getText())) {
                        logPane.log(I18n.t("grid.stale"), "warn");
                        return;
                    }
                    new XmlTableWindow(owner(), model, updated -> {
                        if (disposed || token != openGeneration.get() || !text.equals(editorPane.getText()))
                            return false;
                        editorPane.replaceText(updated);
                        return true;
                    });
                });
            } catch (Exception e) {
                Platform.runLater(() -> {
                    if (disposed || token != openGeneration.get()) return;
                    statusBar.setStatus(I18n.t("status.ready"));
                    logPane.log(I18n.t("log.openError", e.getMessage()), "error");
                });
            }
        });
    }

    public void previewInvoice() {
        String text = editorPane.getText();
        long token = openGeneration.get();
        Path source = getCurrentPath();
        statusBar.setStatus(I18n.t("invoice.preview"));
        Thread.ofVirtual().start(() -> {
            try {
                byte[] pdf = InvoicePdf.render(text);
                Platform.runLater(() -> {
                    if (disposed || token != openGeneration.get()) return;
                    statusBar.setStatus(I18n.t("status.ready"));
                    if (text.equals(editorPane.getText())) new InvoicePreview(owner(), pdf, source);
                    else logPane.log(I18n.t("log.validationStale"), "warn");
                });
            } catch (Exception e) {
                Platform.runLater(() -> {
                    if (disposed || token != openGeneration.get()) return;
                    statusBar.setStatus(I18n.t("status.ready"));
                    logPane.log(I18n.t("log.openError", e.getMessage()), "error");
                });
            }
        });
    }

    public void saveAttachment() {
        String text = editorPane.getText();
        long token = openGeneration.get();
        Thread.ofVirtual().start(() -> {
            try {
                var attachments = InvoiceService.attachments(text);
                Platform.runLater(() -> {
                    if (disposed || token != openGeneration.get() || !text.equals(editorPane.getText())) return;
                    if (attachments.isEmpty()) {
                        logPane.log(I18n.t("invoice.empty"), "info");
                        return;
                    }
                    var dialog = new ChoiceDialog<>(attachments.getFirst(), attachments);
                    dialog.initOwner(owner());
                    dialog.setTitle("FatturaPA");
                    dialog.setHeaderText(I18n.t("invoice.attachments"));
                    dialog.showAndWait().ifPresent(attachment -> {
                        FileChooser chooser = new FileChooser();
                        chooser.setTitle(I18n.t("filechooser.save"));
                        chooser.setInitialFileName(attachment.name());
                        File file = chooser.showSaveDialog(owner());
                        if (file == null) return;
                        Thread.ofVirtual().start(() -> {
                            try {
                                Files.write(file.toPath(), attachment.bytes(), StandardOpenOption.CREATE_NEW);
                                Platform.runLater(() -> {
                                    if (!disposed) logPane.log(file.toString(), "ok");
                                });
                            } catch (IOException e) {
                                Platform.runLater(() -> {
                                    if (!disposed) logPane.log(I18n.t("log.saveError", e.toString()), "error");
                                });
                            }
                        });
                    });
                });
            } catch (IOException e) {
                Platform.runLater(() -> {
                    if (!disposed) logPane.log(I18n.t("log.openError", e.getMessage()), "error");
                });
            }
        });
    }

    public void validate() {
        // 1. Priorità allo schema scelto in questa sessione; se la sua copia
        // nella cartella è ancora in corso si usa l'originale scelto.
        Path xsdToUse = pendingXsdPath != null ? pendingXsdPath : currentXsdPath;

        // 2. Se non c'è, cerca nella cartella XSD configurata
        if (xsdToUse == null && xsdFolderMgr.isConfigured()) {

            // 2a. Prova prima a leggere xsi:schemaLocation dal contenuto XML
            String xmlContent = editorPane.getText();
            String schemaLocationXsd = extractSchemaLocationFilename(xmlContent);
            if (schemaLocationXsd != null) {
                xsdToUse = xsdFolderMgr.findMatchingSchema(schemaLocationXsd).orElse(null);
                if (xsdToUse != null) {
                    logPane.log(I18n.t("log.schemaBySchemaLocation", xsdToUse.getFileName()), "ok");
                }
            }

            // 2b. Se non trovato via schemaLocation, cerca per nome file XML
            String xmlFileName = (currentDoc != null && currentDoc.getFilePath() != null)
                ? currentDoc.getFileName() : null;
            if (xsdToUse == null && xmlFileName != null) {
                xsdToUse = xsdFolderMgr.findMatchingSchema(xmlFileName).orElse(null);
                if (xsdToUse != null) {
                    logPane.log(I18n.t("log.schemaByFileName", xsdToUse.getFileName()), "ok");
                }
            }

            // 2c. Namespace/elemento radice: copre il caso in cui l'auto-selezione
            // in background all'apertura non abbia ancora finito.
            if (xsdToUse == null) {
                var match = xsdFolderMgr.findSchemaFor(
                    detectDocumentRoot(xmlContent), xmlFileName, schemaLocationXsd);
                if (match.isPresent()) {
                    xsdToUse = match.get().path();
                    String key = switch (match.get().kind()) {
                        case SCHEMA_LOCATION -> "log.schemaBySchemaLocation";
                        case NAMESPACE       -> "log.schemaByNamespace";
                        case ROOT_ELEMENT    -> "log.schemaByRootElement";
                        case FILE_NAME       -> "log.schemaByFileName";
                    };
                    logPane.log(I18n.t(key, xsdToUse.getFileName()), "ok");
                }
            }

        }

        if (xsdToUse == null) {
            String remoteUrl = extractRemoteSchemaLocation(editorPane.getText());
            if (remoteUrl != null && confirmRemoteSchemaDownload(remoteUrl)) {
                downloadRemoteSchemaThenValidate(remoteUrl);
                return;
            }
            if (xsdFolderMgr.isConfigured()) {
                List<Path> available = xsdFolderMgr.listAvailableSchemas();
                if (available.isEmpty()) {
                    logPane.log(I18n.t("log.xsdFolderEmpty"), "warn");
                } else {
                    xsdToUse = showXsdPickerDialog(available, detectDocumentRoot(editorPane.getText()));
                    if (xsdToUse == null) return; // annullato dall'utente
                }
            }
        }

        if (xsdToUse == null) {
            logPane.log(I18n.t("log.noSchema"), "warn");
            return;
        }

        continueValidation(xsdToUse);
    }

    private void continueValidation(Path schemaToUse) {
        final Path finalXsd = schemaToUse;
        currentXsdPath = finalXsd;   // ricordala: il picker non deve riapparire a ogni Ctrl+E
        String content = editorPane.getText();
        statusBar.setStatus(I18n.t("log.validating", finalXsd.getFileName()));
        Thread.ofVirtual().start(() -> {
            XmlService.ValidationResult result;
            try {
                result = xmlService.validate(content, finalXsd);
            } catch (Exception | StackOverflowError e) {
                Platform.runLater(() -> {
                    if (disposed) return;
                    logPane.log(I18n.t("log.xmlError", e.getMessage()), "error");
                    statusBar.setStatus(I18n.t("status.ready"));
                });
                return;
            }
            Platform.runLater(() -> {
                if (disposed) return;
                if (!editorPane.getText().equals(content)) {
                    logPane.log(I18n.t("log.validationStale"), "warn");
                    statusBar.setStatus(I18n.t("status.ready"));
                    return;
                }
                showValidationProblems(result);
                if (result.valid()) {
                    logPane.log(I18n.t("log.valid", finalXsd.getFileName()), "ok");
                    result.errors().forEach(err -> {
                        if (err.severity() == XmlService.Severity.WARNING) {
                            logPane.log(I18n.t("log.validationError",
                                severityLabel(err.severity()), err.line(), err.column(), err.message()), "warn");
                        }
                    });
                    statusBar.setStatus(I18n.t("status.validationOk"));
                } else if (result.schemaBroken()) {
                    // Righe e colonne sono dei file XSD: non si salta nel documento
                    logPane.log(I18n.t("log.schemaInvalid", finalXsd.getFileName()), "error");
                    result.errors().forEach(err ->
                        logPane.log(describeSchemaProblem(err), err.fatal() ? "error" : "warn"));
                    statusBar.setStatus(I18n.t("status.schemaInvalid"));
                } else {
                    long errorCount = result.errors().stream()
                        .filter(e -> e.severity() != XmlService.Severity.WARNING).count();
                    logPane.log(I18n.t("log.validationFailed",
                        finalXsd.getFileName(), errorCount), "error");
                    result.errors().forEach(err ->
                        logPane.log(I18n.t("log.validationError",
                            severityLabel(err.severity()),
                            err.line(), err.column(), ValidationAdvice.details(err.message())),
                            err.severity() == XmlService.Severity.WARNING ? "warn" : "error")
                    );
                    result.errors().stream()
                        .filter(e -> e.severity() != XmlService.Severity.WARNING)
                        .findFirst()
                        .ifPresent(e -> editorPane.goToLine(e.line()));
                    statusBar.setStatus(I18n.t("status.validationFailed", errorCount));
                }
            });
        });
    }

    private boolean confirmRemoteSchemaDownload(String url) {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
        alert.initOwner(owner());
        alert.setTitle(I18n.t("dialog.remoteSchema.title"));
        alert.setHeaderText(url);
        alert.setContentText(I18n.t("dialog.remoteSchema.content"));
        ButtonType btnDownload = new ButtonType(
            I18n.t("dialog.remoteSchema.download"), ButtonBar.ButtonData.OK_DONE);
        alert.getButtonTypes().setAll(btnDownload,
            new ButtonType(I18n.t("dialog.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE));
        return alert.showAndWait().filter(b -> b == btnDownload).isPresent();
    }

    /** Scarica lo schema remoto richiesto dal documento e poi lo valida. */
    private void downloadRemoteSchemaThenValidate(String url) {
        downloadRemoteSchema(url, local -> {
            installXsd(local);
            continueValidation(local);
        });
    }

    /** Carica uno schema da URL http/https digitato dall’utente (menu XML). */
    public void loadSchemaFromUrl() {
        TextInputDialog dialog = new TextInputDialog();
        dialog.initOwner(owner());
        dialog.setTitle(I18n.t("dialog.remoteSchema.title"));
        dialog.setHeaderText(I18n.t("dialog.remoteSchema.urlPrompt"));
        var entered = dialog.showAndWait();
        if (entered.isEmpty() || entered.get().isBlank()) return;
        downloadRemoteSchema(entered.get().trim(), this::installXsd);
    }

    /** Download in cache locale (annullabile) dello schema remoto, poi `onSuccess` sul thread FX. */
    private void downloadRemoteSchema(String url, Consumer<Path> onSuccess) {
        URI uri;
        try {
            uri = parseHttpUri(url);
        } catch (IllegalArgumentException e) {
            logPane.log(I18n.t("log.remoteSchemaFailed", e.getMessage()), "error");
            return;
        }
        long generation = xsdInstallGeneration.get();
        String original = editorPane.getText();
        AtomicBoolean cancel = beginOperation();
        statusBar.setStatus(I18n.t("log.remoteSchemaDownloading", uri.getHost()));
        Thread.ofVirtual().start(() -> {
            try {
                var resolved = new RemoteSchemaService()
                    .resolve(uri, RemoteSchemaService.defaultCacheDir(), cancel::get);
                Platform.runLater(() -> {
                    if (disposed || generation != xsdInstallGeneration.get() || runningOperationCancel != cancel) return;
                    if (cancel.get() || !original.equals(editorPane.getText())) {
                        statusBar.setStatus(I18n.t("status.ready"));
                        logPane.log(I18n.t(cancel.get() ? "log.operationCancelled" : "log.validationStale"), "warn");
                        return;
                    }
                    if (resolved.downloadedFiles() > 0)
                        logPane.log(I18n.t("log.remoteSchemaLoaded", resolved.downloadedFiles()), "ok");
                    onSuccess.accept(resolved.mainFile());
                });
            } catch (OperationCancelledException e) {
                Platform.runLater(() -> {
                    if (disposed) return;
                    logPane.log(I18n.t("log.operationCancelled"), "warn");
                    statusBar.setStatus(I18n.t("status.ready"));
                });
            } catch (Exception e) {
                Platform.runLater(() -> {
                    if (disposed) return;
                    logPane.log(I18n.t("log.remoteSchemaFailed", e.getMessage()), "error");
                    statusBar.setStatus(I18n.t("status.ready"));
                });
            } finally {
                Platform.runLater(() -> endOperation(cancel));
            }
        });
    }

    private static URI parseHttpUri(String value) {
        URI uri = URI.create(value);
        String scheme = uri.getScheme();
        if (scheme == null || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                || uri.getHost() == null) {
            throw new IllegalArgumentException("Only http/https URLs are supported: " + value);
        }
        return uri.normalize();
    }

    private static boolean isHttpUrl(String token) {
        try {
            parseHttpUri(token);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** URL http(s) di location in `xsi:schemaLocation`/`noNamespaceSchemaLocation` della testata, o null. */
    static String extractRemoteSchemaLocation(String xmlContent) {
        String location = SchemaCatalog.lookup(xmlContent);
        return location != null && isHttpUrl(location.trim()) ? location.trim() : null;
    }

    private static String severityLabel(XmlService.Severity severity) {
        return I18n.t(switch (severity) {
            case WARNING -> "error.warning";
            case ERROR   -> "error.error";
            case FATAL   -> "error.fatal";
        });
    }

    /** Riga di log per un problema dello schema: file XSD, posizione e messaggio. */
    private static String describeSchemaProblem(XmlService.ValidationError err) {
        String level = I18n.t(err.fatal() ? "error.error" : "error.warning");
        return err.line() > 0
            ? I18n.t("log.schemaProblem", level, err.schemaFile(),
                String.valueOf(err.line()), String.valueOf(err.column()), ValidationAdvice.details(err.message()))
            : I18n.t("log.schemaProblemNoPos", level, err.schemaFile(), ValidationAdvice.details(err.message()));
    }

    /**
     * Nome e namespace dell'elemento radice del documento.
     *
     * <p>Il parser si ferma al primo elemento incontrato: non serve leggere il
     * resto, e su un documento grande fa la differenza.</p>
     *
     * @return la radice, o null se il testo non è XML leggibile
     */
    private static XsdFolderManager.DocumentRoot detectDocumentRoot(String xmlText) {
        if (xmlText == null || xmlText.isBlank()) return null;

        final XsdFolderManager.DocumentRoot[] found = new XsdFolderManager.DocumentRoot[1];
        class Stop extends SAXException {}

        try {
            SecureXmlParsing.newSecureSAXParser().parse(new InputSource(new StringReader(xmlText)),
                new DefaultHandler() {
                    @Override
                    public void startElement(String uri, String localName, String qName, Attributes atts)
                            throws SAXException {
                        String name = (localName != null && !localName.isEmpty()) ? localName : qName;
                        found[0] = new XsdFolderManager.DocumentRoot(name, uri);
                        throw new Stop();   // la radice basta
                    }
                });
        } catch (Stop e) {
            // atteso: la radice è stata letta
        } catch (Exception e) {
            // documento non ben formato: si prosegue senza radice
        }
        return found[0];
    }

    /**
     * Cerca lo schema adatto al documento appena aperto e lo imposta come attivo,
     * così la validazione parte senza doverlo scegliere ogni volta.
     */
    private void autoSelectSchemaAsync(String content, Path path, long token) {
        if (!xsdFolderMgr.isConfigured()) return;

        // Indicizzazione e parsing della radice in background: il thread FX
        // non deve aspettare la lettura di tutta la cartella XSD.
        Thread.ofVirtual().start(() -> {
            XsdFolderManager.DocumentRoot root = detectDocumentRoot(content);
            String hint = extractSchemaLocationFilename(content);
            String fileName = path != null ? path.getFileName().toString() : null;

            xsdFolderMgr.findSchemaFor(root, fileName, hint).ifPresent(match ->
                Platform.runLater(() -> {
                    if (disposed || token != openGeneration.get()) return;
                    if (currentXsdPath != null || pendingXsdPath != null || !editorPane.getText().equals(content)) return;
                    currentXsdPath = match.path();
                    String key = switch (match.kind()) {
                        case SCHEMA_LOCATION -> "log.schemaBySchemaLocation";
                        case NAMESPACE       -> "log.schemaByNamespace";
                        case ROOT_ELEMENT    -> "log.schemaByRootElement";
                        case FILE_NAME       -> "log.schemaByFileName";
                    };
                    logPane.log(I18n.t(key, match.path().getFileName()), "ok");
                }));
        });
    }

    /**
     * Chiede quale schema usare quando nessuno corrisponde al documento.
     *
     * <p>Offre gli schemi della cartella configurata, ma soprattutto permette di
     * prenderne uno da qualsiasi altra posizione: se il documento è di un formato
     * estraneo alla cartella — una fattura elettronica in una cartella di tracciati
     * bancari — nessuna voce dell'elenco è quella giusta, e obbligare a sceglierne
     * una porta solo a validare contro lo schema sbagliato.</p>
     *
     * <p>Per lo stesso motivo nessuna voce è preselezionata e OK resta disattivato
     * finché non si sceglie davvero.</p>
     *
     * @return schema scelto, o null se l'utente ha annullato
     */
    private Path showXsdPickerDialog(List<Path> available, XsdFolderManager.DocumentRoot root) {
        Dialog<Path> dialog = new Dialog<>();
        dialog.initOwner(owner());
        dialog.setTitle(I18n.t("dialog.xsdPicker.title"));
        dialog.setHeaderText(I18n.t("dialog.xsdPicker.header"));

        ButtonType btnOk = new ButtonType(I18n.t("dialog.xsdPicker.use"), ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().setAll(btnOk,
            new ButtonType(I18n.t("dialog.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE));

        ComboBox<Path> combo = new ComboBox<>();
        combo.getItems().setAll(available);
        combo.setPromptText(I18n.t("dialog.xsdPicker.choose"));
        combo.setMaxWidth(Double.MAX_VALUE);
        combo.setCellFactory(cb -> new ListCell<>() {
            @Override protected void updateItem(Path item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : item.getFileName().toString());
            }
        });
        combo.setButtonCell(combo.getCellFactory().call(null));

        // Uno schema esterno scelto con Sfoglia vince sulla tendina
        final Path[] browsed = new Path[1];

        Button btnBrowse = new Button(I18n.t("dialog.xsdPicker.browse"));
        btnBrowse.setOnAction(e -> {
            FileChooser fc = new FileChooser();
            fc.setTitle(I18n.t("filechooser.loadXsd"));
            fc.getExtensionFilters().add(new FileChooser.ExtensionFilter(
                I18n.t("filter.schema"), "*.xsd", "*.dtd", "*.rng", "*.rnc", "*.sch", "*.SCH"));
            if (currentDoc != null && currentDoc.getFilePath() != null) {
                File parent = currentDoc.getFilePath().toAbsolutePath().getParent().toFile();
                if (parent.isDirectory()) fc.setInitialDirectory(parent);
            }
            File chosen = fc.showOpenDialog(dialog.getDialogPane().getScene().getWindow());
            if (chosen != null) {
                installXsd(chosen.toPath());   // copia in background nella cartella, se configurata
                browsed[0] = chosen.toPath().toAbsolutePath().normalize();
                dialog.setResult(browsed[0]);
                dialog.close();
            }
        });

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(8);
        grid.setPadding(new Insets(10, 0, 0, 0));

        int row = 0;
        if (root != null) {
            grid.add(new Label(I18n.t("dialog.xsdPicker.rootElement")), 0, row);
            grid.add(new Label(root.localName()), 1, row++);
            String ns = (root.namespace() == null || root.namespace().isBlank())
                ? I18n.t("dialog.xsdPicker.noNamespace") : root.namespace();
            Label nsLabel = new Label(ns);
            nsLabel.setWrapText(true);
            nsLabel.setMaxWidth(420);
            grid.add(new Label(I18n.t("dialog.xsdPicker.namespace")), 0, row);
            grid.add(nsLabel, 1, row++);
        }
        grid.add(new Label(I18n.t("dialog.xsdPicker.fromFolder")), 0, row);
        grid.add(combo, 1, row++);
        grid.add(new Label(I18n.t("dialog.xsdPicker.orElsewhere")), 0, row);
        grid.add(btnBrowse, 1, row);

        dialog.getDialogPane().setContent(grid);
        dialog.getDialogPane().setPrefWidth(560);

        // Senza una scelta esplicita non si valida: meglio annullare che usare
        // uno schema a caso
        Node okButton = dialog.getDialogPane().lookupButton(btnOk);
        okButton.setDisable(true);
        combo.valueProperty().addListener((obs, old, val) -> okButton.setDisable(val == null));

        dialog.setResultConverter(button ->
            button == btnOk ? combo.getValue() : browsed[0]);

        return dialog.showAndWait().orElse(null);
    }

    /** Ritorna la cartella XSD correntemente configurata (per la statusbar in MainStage). */
    public XsdFolderManager getXsdFolderManager() { return xsdFolderMgr; }

    /**
     * Estrae il nome del file XSD dall'attributo xsi:schemaLocation del testo XML.
     *
     * <p>Gestisce entrambe le forme:</p>
     * <ul>
     *   <li>{@code schemaLocation="namespace schema.xsd"} (coppia namespace+location)</li>
     *   <li>{@code noNamespaceSchemaLocation="schema.xsd"}</li>
     * </ul>
     *
     * @param xmlContent testo XML completo
     * @return solo il nome del file .xsd (es. "SEDANsfBlk.xsd"), o null se non trovato
     */
    private static String extractSchemaLocationFilename(String xmlContent) {
        if (xmlContent == null || xmlContent.isBlank()) return null;

        // Cerca solo nei primi 2000 caratteri (l'attributo è sempre nel tag radice)
        String head = xmlContent.length() > 2000 ? xmlContent.substring(0, 2000) : xmlContent;

        // 1. noNamespaceSchemaLocation="schema.xsd"
        java.util.regex.Matcher m1 = java.util.regex.Pattern
            .compile("noNamespaceSchemaLocation\\s*=\\s*[\"']([^\"']+)[\"']")
            .matcher(head);
        if (m1.find()) return filenameOnly(m1.group(1));

        // 2. schemaLocation="ns1 file1.xsd ns2 file2.xsd ..." — prende tutti i token pari (le location)
        java.util.regex.Matcher m2 = java.util.regex.Pattern
            .compile("(?:xsi:)?schemaLocation\\s*=\\s*[\"']([^\"']+)[\"']")
            .matcher(head);
        if (m2.find()) {
            String[] tokens = m2.group(1).trim().split("\\s+");
            // I token sono coppie (namespace, location); le location sono agli indici dispari
            for (int i = 1; i < tokens.length; i += 2) {
                String loc = tokens[i];
                if (loc.toLowerCase().endsWith(".xsd")) return filenameOnly(loc);
            }
            // Fallback: singolo token che finisce con .xsd (schemaLocation senza namespace)
            for (String t : tokens) {
                if (t.toLowerCase().endsWith(".xsd")) return filenameOnly(t);
            }
        }
        return null;
    }

    /** Estrae solo il nome file da un path o URL (es. "path/to/schema.xsd" → "schema.xsd"). */
    private static String filenameOnly(String pathOrUrl) {
        int slash = Math.max(pathOrUrl.lastIndexOf('/'), pathOrUrl.lastIndexOf('\\'));
        return slash >= 0 ? pathOrUrl.substring(slash + 1) : pathOrUrl;
    }

    // ──────────────────────────────────────────────
    // VAI A RIGA
    // ──────────────────────────────────────────────

    public void showGoToLine() {
        TextInputDialog dialog = new TextInputDialog();
        dialog.setTitle(I18n.t("dialog.goToLine.title"));
        dialog.setHeaderText(I18n.t("dialog.goToLine.header", editorPane.getLineCount()));
        dialog.setContentText(I18n.t("dialog.goToLine.content"));
        dialog.showAndWait().ifPresent(val -> {
            try { editorPane.goToLine(Integer.parseInt(val.trim())); }
            catch (NumberFormatException e) { logPane.log(I18n.t("log.invalidLine", val), "warn"); }
        });
    }

    // ──────────────────────────────────────────────
    // ENCODING
    // ──────────────────────────────────────────────

    public void reloadWithEncoding(String enc) {
        if (currentDoc == null || currentDoc.getFilePath() == null) {
            editorPane.setEncoding(enc);
            statusBar.setStatus(I18n.t("menu.view.encoding") + ": " + enc);
            return;
        }
        // openPath() chiede conferma e, se l'utente sceglie di salvare, attende
        // la fine della scrittura: la rilettura non incrocia un salvataggio in corso.
        try { openPath(currentDoc.getFilePath(), Charset.forName(enc)); }
        catch (Exception e) { logPane.log(I18n.t("log.invalidEncoding", enc), "error"); }
    }

    // ──────────────────────────────────────────────
    // CONFERMA ABBANDONO MODIFICHE
    // ──────────────────────────────────────────────

    public boolean confirmDiscardChanges() {
        if (!editorPane.isModified()) return true;

        String fileName = (currentDoc != null && currentDoc.getFilePath() != null)
            ? currentDoc.getFileName() : I18n.t("doc.untitled");

        Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
        alert.setTitle(I18n.t("dialog.unsaved.title"));
        alert.setHeaderText(I18n.t("dialog.unsaved.header", fileName));
        alert.setContentText(I18n.t("dialog.unsaved.content"));

        ButtonType btnSalva   = new ButtonType(I18n.t("dialog.unsaved.save"));
        ButtonType btnScarta  = new ButtonType(I18n.t("dialog.unsaved.dontSave"));
        ButtonType btnAnnulla = new ButtonType(I18n.t("dialog.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
        alert.getButtonTypes().setAll(btnSalva, btnScarta, btnAnnulla);

        Optional<ButtonType> result = alert.showAndWait();
        if (result.isEmpty() || result.get() == btnAnnulla) return false;
        // Se il "Save As…" viene annullato non si procede: le modifiche
        // andrebbero perse senza che l'utente lo abbia mai confermato
        if (result.get() == btnSalva) return saveFileBlocking();
        return true;
    }

    // ──────────────────────────────────────────────
    // ALBERO
    // ──────────────────────────────────────────────

    private void rebuildTree(String xmlText) {
        if (xmlText.length() > MAX_LIVE_TREE_CHARS) {
            treePane.rebuildPartialFrom(xmlText,
                () -> logPane.log(I18n.t("log.treeUnavailable"), "warn"),
                () -> logPane.log(I18n.t("log.treePartial"), "warn"));
            return;
        }
        treePane.rebuildFrom(xmlText,
            () -> logPane.log(I18n.t("log.treeUnavailable"), "warn"));
    }

    // ──────────────────────────────────────────────
    // LINE ENDINGS
    // ──────────────────────────────────────────────

    /**
     * Ricava l'encoding del file da BOM e dichiarazione XML.
     *
     * <p>Un documento XML dichiara da sé come è codificato: leggerlo sempre in UTF-8
     * faceva fallire l'apertura dei file ISO-8859-1 con un {@code MalformedInputException}
     * dal messaggio incomprensibile.</p>
     *
     * @return l'encoding dichiarato, UTF-8 se il file non dice nulla
     */
    private static Charset detectCharset(Path path) throws IOException {
        byte[] head = new byte[1024];
        int read;
        try (InputStream in = Files.newInputStream(path)) {
            read = in.readNBytes(head, 0, head.length);
        }
        return detectCharset(head, read);
    }

    private static Charset detectCharset(byte[] head, int read) {
        if (read <= 0) return StandardCharsets.UTF_8;

        // 1. BOM: ha la precedenza sulla dichiarazione
        if (read >= 3 && (head[0] & 0xFF) == 0xEF && (head[1] & 0xFF) == 0xBB && (head[2] & 0xFF) == 0xBF)
            return StandardCharsets.UTF_8;
        if (read >= 2 && (head[0] & 0xFF) == 0xFF && (head[1] & 0xFF) == 0xFE)
            return StandardCharsets.UTF_16LE;
        if (read >= 2 && (head[0] & 0xFF) == 0xFE && (head[1] & 0xFF) == 0xFF)
            return StandardCharsets.UTF_16BE;

        // 2. <?xml … encoding="…"?> — il prologo è ASCII in tutti gli encoding gestiti qui
        String declaration = new String(head, 0, read, StandardCharsets.ISO_8859_1);
        java.util.regex.Matcher m = java.util.regex.Pattern
            .compile("<\\?xml[^>]*encoding\\s*=\\s*[\"']([^\"']+)[\"']")
            .matcher(declaration);
        if (m.find()) {
            try {
                return Charset.forName(m.group(1).trim());
            } catch (Exception ignored) {
                // encoding dichiarato ma sconosciuto: si prosegue con UTF-8
            }
        }
        return StandardCharsets.UTF_8;
    }

    private static String humanSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format("%.1f KB", bytes / 1024.0);
        return String.format("%.1f MB", bytes / (1024.0 * 1024.0));
    }

    private static String detectLineEnding(String text) {
        if (text.contains("\r\n")) return "CRLF";
        if (text.contains("\r"))   return "CR";
        return "LF";
    }

    private static String normalizeLineEndings(String text) {
        return text.replace("\r\n", "\n").replace("\r", "\n");
    }

    /** Rimuove un BOM già decodificato in `\uFEFF`: i parser su StringReader lo rifiutano. */
    static String stripLeadingBom(String text) {
        return text != null && text.startsWith("\uFEFF") ? text.substring(1) : text;
    }

    /** Rimette il BOM davanti al testo solo al momento del salvataggio. */
    static String withBomForSave(String text, boolean bom) {
        return bom && text != null && !text.startsWith("\uFEFF") ? "\uFEFF" + text : text;
    }

    private static String restoreLineEndings(String text, String lineEnding) {
        return switch (lineEnding) {
            case "CRLF" -> text.replace("\n", "\r\n");
            case "CR"   -> text.replace("\n", "\r");
            default     -> text;
        };
    }
}
