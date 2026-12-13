package it.touchinformatica.xmleditor.controller;

import it.touchinformatica.xmleditor.model.XmlDocument;
import it.touchinformatica.xmleditor.service.XmlService;
import it.touchinformatica.xmleditor.util.I18n;
import it.touchinformatica.xmleditor.util.LastPositionManager;
import it.touchinformatica.xmleditor.util.RecentFilesManager;
import it.touchinformatica.xmleditor.util.SecureXmlParsing;
import it.touchinformatica.xmleditor.util.XsdFolderManager;
import it.touchinformatica.xmleditor.view.*;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.GridPane;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.util.Duration;

import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.helpers.DefaultHandler;

import java.io.*;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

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
    private final StatusBar            statusBar;
    private final Consumer<List<Path>> refreshRecentMenu;
    private final Consumer<String>     updateTabTitle;
    private final XsdFolderManager     xsdFolderMgr;

    /** Oltre questa dimensione l'albero si aggiorna solo su apertura e pretty print. */
    private static final int MAX_LIVE_TREE_CHARS = 5_000_000;

    private final PauseTransition treeDebounce = new PauseTransition(Duration.millis(700));

    private final Object saveLock = new Object();
    /** Ultima versione del testo scritta: le scritture più vecchie non devono vincere. */
    private volatile long saveVersion;

    /** Scarta i risultati di aperture/importazioni iniziate prima dell'ultima. */
    private final AtomicLong openGeneration = new AtomicLong();
    private final AtomicLong xsdInstallGeneration = new AtomicLong();
    /** Schema scelto mentre la sua copia nella cartella è ancora in corso. */
    private volatile Path pendingXsdPath;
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
                          StatusBar statusBar,
                          Consumer<List<Path>> refreshRecentMenu,
                          Consumer<String> updateTabTitle) {
        this.xmlService        = xmlService;
        this.recentMgr         = recentMgr;
        this.lastPosMgr        = new LastPositionManager();
        this.xsdFolderMgr      = xsdFolderMgr;
        this.editorPane        = editorPane;
        this.treePane          = treePane;
        this.logPane           = logPane;
        this.statusBar         = statusBar;
        this.refreshRecentMenu = refreshRecentMenu;
        this.updateTabTitle    = updateTabTitle;

        treePane.setOnNodeSelected(node -> editorPane.selectTagAt(node.line(), node.column()));

        // Statusbar: riga:colonna in tempo reale
        editorPane.getCodeArea().caretPositionProperty().addListener((obs, old, pos) -> refreshStatus());

        // L'albero seguiva solo apertura e pretty print, così dopo qualche modifica
        // i nodi puntavano a righe sbagliate. Ora si ricostruisce a pausa di battitura:
        // PauseTransition vive sul thread FX, quindi non aggiunge thread da chiudere.
        treeDebounce.setOnFinished(e -> {
            if (disposed) return;
            String text = editorPane.getText();
            if (text.length() <= MAX_LIVE_TREE_CHARS) rebuildTree(text);
        });
        editorPane.getCodeArea().textProperty().addListener((obs, old, val) -> treeDebounce.playFromStart());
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
        openGeneration.incrementAndGet();
        xsdInstallGeneration.incrementAndGet();
        pendingXsdPath = null;
        treeDebounce.stop();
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

    // ──────────────────────────────────────────────
    // NUOVO
    // ──────────────────────────────────────────────

    public void newFile() {
        if (!confirmDiscardChanges()) return;
        openGeneration.incrementAndGet();          // annulla aperture in corso
        xsdInstallGeneration.incrementAndGet();
        pendingXsdPath = null;
        editorPane.newDocument();
        treePane.clear();
        currentDoc = null;
        currentXsdPath = null;   // uno schema caricato a mano vale solo per il documento precedente
        updateTabTitle.accept(I18n.t("doc.untitled"));
        logPane.log(I18n.t("log.newDocument"), "info");
        statusBar.setStatus(I18n.t("status.ready"));
    }

    // ──────────────────────────────────────────────
    // APRI
    // ──────────────────────────────────────────────

    /** Apre il file rilevandone l'encoding dal BOM o dalla dichiarazione XML. */
    public boolean openPath(Path path) {
        return openPath(path, null, true);
    }

    /**
     * @param charset encoding da usare, oppure null per rilevarlo dal file.
     *                Un file non leggibile con l'encoding richiesto viene riletto
     *                in ISO-8859-1, che accetta qualunque byte, con un avviso:
     *                meglio aprirlo con gli accenti sbagliati che non aprirlo.
     */
    public boolean openPath(Path path, Charset charset) {
        return openPath(path, charset, true);
    }

    /** Solo per chi ha già chiesto all'utente se sostituire il documento corrente. */
    public boolean openPathUnchecked(Path path) {
        return openPath(path, null, false);
    }

    private boolean openPath(Path path, Charset charset, boolean confirm) {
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
        String baseline = editorPane.getText();
        statusBar.setStatus(I18n.t("log.loading", path.getFileName()));
        Thread.ofVirtual().start(() -> {
            try {
                String size = humanSize(Files.size(path));
                Charset requested = charset != null ? charset : detectCharset(path);

                String raw;
                String warning = null;
                try {
                    raw = Files.readString(path, requested);
                } catch (CharacterCodingException e) {
                    warning = I18n.t("log.encodingFallback", requested.name());
                    requested = StandardCharsets.ISO_8859_1;
                    raw = Files.readString(path, requested);
                }

                final Charset used = requested;
                final String note = warning;
                final boolean hadBom = raw.startsWith("\uFEFF");
                String withoutBom = stripLeadingBom(raw);
                String le = detectLineEnding(withoutBom);
                String content = normalizeLineEndings(withoutBom);
                Platform.runLater(() -> {
                    if (disposed || token != openGeneration.get()) return;
                    if (!editorPane.getText().equals(baseline)) {
                        // L'utente ha digitato nel documento vecchio mentre
                        // questo veniva letto: non sovrascrivere quelle modifiche.
                        logPane.log(I18n.t("log.openSuperseded"), "warn");
                        statusBar.setStatus(I18n.t("status.ready"));
                        return;
                    }
                    currentDoc = new XmlDocument(path);
                    editorPane.setText(content);
                    editorPane.setBom(hadBom);
                    editorPane.setEncoding(used.name());
                    editorPane.setLineEnding(le);
                    updateTabTitle.accept(path.getFileName().toString());
                    statusBar.setStatus(I18n.t("log.opened", path.getFileName(), size, used.name(), le));
                    logPane.log(I18n.t("log.loaded", path, size, used.name(), le), "ok");
                    if (note != null) logPane.log(note, "warn");
                    recentMgr.add(path);
                    refreshRecentMenu.accept(recentMgr.getRecentFiles());
                    rebuildTree(content);
                    autoSelectSchemaAsync(content, path, token);
                    int savedLine = lastPosMgr.loadPosition(path);
                    if (savedLine > 1) editorPane.goToLine(savedLine);
                });
            } catch (IOException e) {
                Platform.runLater(() -> {
                    if (!disposed && token == openGeneration.get())
                        logPane.log(I18n.t("log.openError", e.getMessage()), "error");
                });
            }
        });
        return true;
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
        if (currentDoc == null || currentDoc.getFilePath() == null) return saveFileAs(blocking);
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
        String content  = withBomForSave(
            restoreLineEndings(editorPane.getText(), editorPane.getLineEnding()), editorPane.hasBom());
        Charset charset = editorPane.getCharset();
        long version;
        synchronized (saveLock) { version = ++saveVersion; }

        if (blocking) {
            try {
                synchronized (saveLock) { writeAtomically(path, content, charset); }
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

    public void prettyPrint() {
        String  content = editorPane.getText();
        Charset charset = editorPane.getCharset();
        statusBar.setStatus(I18n.t("log.prettyPrinting"));
        Thread.ofVirtual().start(() -> {
            try {
                XmlService.FormatResult result = xmlService.format(content, charset);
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
            }
        });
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

    /**
     * Carica un singolo XSD manualmente (override puntuale rispetto alla cartella).
     * Il file selezionato ha priorità sulla cartella per la sessione corrente.
     * Se una cartella XSD è configurata, lo schema e i suoi import vengono copiati
     * nella cartella e la validazione usa la copia.
     */
    public void loadXsd() {
        FileChooser fc = new FileChooser();
        fc.setTitle(I18n.t("filechooser.loadXsd"));
        fc.getExtensionFilters().add(new FileChooser.ExtensionFilter(I18n.t("filter.xsd"), "*.xsd"));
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
        if (!xsdFolderMgr.isConfigured()) {
            pendingXsdPath = null;
            currentXsdPath = path;
            logPane.log(I18n.t("log.xsdLoaded", path.getFileName()), "ok");
            statusBar.setStatus("XSD: " + path.getFileName());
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

            // 2d. Nessuna corrispondenza automatica → mostra selettore
            if (xsdToUse == null) {
                List<Path> available = xsdFolderMgr.listAvailableSchemas();
                if (available.isEmpty()) {
                    logPane.log(I18n.t("log.xsdFolderEmpty"), "warn");
                    return;
                }
                xsdToUse = showXsdPickerDialog(available, detectDocumentRoot(editorPane.getText()));
                if (xsdToUse == null) return; // annullato dall'utente
            }
        }

        if (xsdToUse == null) {
            logPane.log(I18n.t("log.noSchema"), "warn");
            return;
        }

        final Path finalXsd = xsdToUse;
        currentXsdPath = finalXsd;   // ricordala: il picker non deve riapparire a ogni Ctrl+E
        String content = editorPane.getText();
        statusBar.setStatus(I18n.t("log.validating", finalXsd.getFileName()));
        Thread.ofVirtual().start(() -> {
            XmlService.ValidationResult result = xmlService.validate(content, finalXsd);
            Platform.runLater(() -> {
                if (disposed) return;
                if (!editorPane.getText().equals(content)) {
                    logPane.log(I18n.t("log.validationStale"), "warn");
                    statusBar.setStatus(I18n.t("status.ready"));
                    return;
                }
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
                            err.line(), err.column(), err.message()),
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
                String.valueOf(err.line()), String.valueOf(err.column()), err.message())
            : I18n.t("log.schemaProblemNoPos", level, err.schemaFile(), err.message());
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
                    if (!editorPane.getText().equals(content)) return;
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
            fc.getExtensionFilters().add(new FileChooser.ExtensionFilter(I18n.t("filter.xsd"), "*.xsd"));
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
