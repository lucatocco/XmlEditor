package it.touchinformatica.xmleditor.view;

import it.touchinformatica.xmleditor.util.I18n;
import it.touchinformatica.xmleditor.util.SecureXmlParsing;
import javafx.application.Platform;
import javafx.scene.control.*;
import javafx.scene.layout.VBox;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.Locator;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.parsers.SAXParser;
import java.io.StringReader;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Pannello ad albero che visualizza la struttura del documento XML.
 * Popola il TreeView tramite SAX parsing con numeri di riga accurati.
 */
public class TreePane extends VBox {

    private static final int MAX_CHILDREN = 200;
    private static final int MAX_DEPTH    = 12;

    private final Label title;
    private final TextField filterField;
    private final TreeView<XmlNode> treeView;
    /** Radice completa non filtrata; la vista può mostrare un clone filtrato. */
    private TreeItem<XmlNode> fullRoot;
    private Consumer<XmlNode> onNodeSelected;
    private Consumer<String> onCopyXPath;
    private Consumer<XmlNode> onCopySubtree;
    /** Scarta il risultato di un parsing più lento arrivato dopo uno più recente. */
    private final AtomicLong rebuildGeneration = new AtomicLong();

    public TreePane() {
        title = new Label(I18n.t("panel.tree"));
        title.getStyleClass().add("panel-title");

        filterField = new TextField();
        filterField.setPromptText(I18n.t("tree.filterPrompt"));
        filterField.textProperty().addListener((obs, old, val) -> applyFilter());

        treeView = new TreeView<>();
        treeView.setShowRoot(true);
        treeView.getStyleClass().add("xml-tree");
        treeView.setCellFactory(tv -> new XmlTreeCell());

        treeView.getSelectionModel().selectedItemProperty().addListener(
            (obs, old, newItem) -> {
                if (newItem != null && onNodeSelected != null) {
                    onNodeSelected.accept(newItem.getValue());
                }
            }
        );

        VBox.setVgrow(treeView, javafx.scene.layout.Priority.ALWAYS);
        getChildren().addAll(title, filterField, treeView);
        getStyleClass().add("tree-pane");
        setPrefWidth(280);
    }

    // ──────────────────────────────────────────────
    // REBUILD VIA SAX (con numeri di riga)
    // ──────────────────────────────────────────────

    /** Limiti dell’anteprima parziale per documenti oltre la soglia live. */
    public static final int PARTIAL_MAX_CHARS = 5_000_000;
    public static final int PARTIAL_MAX_NODES = 5_000;

    public void rebuildFrom(String xmlText, Runnable onError) {
        rebuildInternal(xmlText, false, onError, null);
    }

    /** Come `rebuildFrom`, ma si ferma a un budget di caratteri/nodi e mostra ciò che ha letto. */
    public void rebuildPartialFrom(String xmlText, Runnable onError, Runnable onPartial) {
        rebuildInternal(xmlText, true, onError, onPartial);
    }

    private void rebuildInternal(String xmlText, boolean partialMode,
                                 Runnable onError, Runnable onPartial) {
        long gen = rebuildGeneration.incrementAndGet();
        Thread.ofVirtual().start(() -> {
            boolean[] partial = {false};
            try {
                TreeItem<XmlNode> root = parseTree(xmlText,
                    partialMode ? PARTIAL_MAX_CHARS : xmlText.length(),
                    partialMode ? PARTIAL_MAX_NODES : Integer.MAX_VALUE,
                    partial);
                Platform.runLater(() -> {
                    if (gen != rebuildGeneration.get()) return;
                    fullRoot = root;
                    applyFilter();
                    if (partial[0] && onPartial != null) onPartial.run();
                });
            } catch (Exception e) {
                if (onError != null) Platform.runLater(() -> {
                    if (gen == rebuildGeneration.get()) onError.run();
                });
            }
        });
    }

    /**
     * Parsing sincrono dell’albero. Con `maxNodes`/`maxChars` finiti si ferma
     * al budget e imposta `partialOut[0]` (anche se l’input troncato fa fallire
     * il parser a metà documento: la radice costruita fin lì è comunque utile).
     */
    static TreeItem<XmlNode> parseTree(String xmlText, int maxChars, int maxNodes,
                                       boolean[] partialOut) throws Exception {
        String input = xmlText.length() > maxChars
            ? xmlText.substring(0, maxChars) : xmlText;
        if (input.length() < xmlText.length() && partialOut != null) partialOut[0] = true;

        SAXParser parser = SecureXmlParsing.newSecureSAXParser();
        TreeBuilderHandler handler = new TreeBuilderHandler(maxNodes);
        try {
            // StringReader e non byte UTF-8: così la dichiarazione
            // <?xml encoding="…"?> non fa re-interpretare gli accentati
            parser.parse(new InputSource(new StringReader(input)), handler);
        } catch (TreeBuilderHandler.StopParsing stop) {
            if (partialOut != null) partialOut[0] = true;
        } catch (Exception e) {
            if (partialOut != null && (partialOut[0] || input.length() < xmlText.length())
                    && handler.getRoot() != null) {
                partialOut[0] = true;
            } else {
                throw e;
            }
        }
        if (handler.isPartial() && partialOut != null) partialOut[0] = true;
        return handler.getRoot();
    }

    public void clear() {
        rebuildGeneration.incrementAndGet();   // i parsing in volo non devono ripopolare l'albero
        fullRoot = null;
        Platform.runLater(() -> treeView.setRoot(null));
    }

    /** Mostra la radice completa o un clone con solo i nodi corrispondenti (e i loro antenati). */
    private void applyFilter() {
        String query = filterField.getText() == null ? "" : filterField.getText().trim();
        TreeItem<XmlNode> shown = query.isEmpty() || fullRoot == null
            ? fullRoot : filteredClone(fullRoot, query.toLowerCase(Locale.ROOT));
        treeView.setRoot(shown);
        if (shown != null) shown.setExpanded(true);
    }

    static TreeItem<XmlNode> filteredClone(TreeItem<XmlNode> item, String queryLowerCase) {
        if (item == null) return null;
        boolean selfMatches = matches(item.getValue(), queryLowerCase);
        List<TreeItem<XmlNode>> keptChildren = new ArrayList<>();
        for (TreeItem<XmlNode> child : item.getChildren()) {
            TreeItem<XmlNode> copy = filteredClone(child, queryLowerCase);
            if (copy != null) keptChildren.add(copy);
        }
        if (!selfMatches && keptChildren.isEmpty()) return null;
        TreeItem<XmlNode> copy = new TreeItem<>(item.getValue());
        copy.setExpanded(true);
        copy.getChildren().addAll(keptChildren);
        return copy;
    }

    private static boolean matches(XmlNode node, String queryLowerCase) {
        if (node == null) return false;
        return node.tag().toLowerCase(Locale.ROOT).contains(queryLowerCase)
            || (node.attrs() != null
                && node.attrs().toLowerCase(Locale.ROOT).contains(queryLowerCase));
    }

    /** Ricarica i testi dopo un cambio di lingua. */
    public void applyLanguage() {
        title.setText(I18n.t("panel.tree"));
        filterField.setPromptText(I18n.t("tree.filterPrompt"));
        treeView.refresh();
    }

    public void setOnNodeSelected(Consumer<XmlNode> callback) {
        this.onNodeSelected = callback;
    }

    public void setOnCopyXPath(Consumer<String> callback) {
        this.onCopyXPath = callback;
    }

    public void setOnCopySubtree(Consumer<XmlNode> callback) {
        this.onCopySubtree = callback;
    }

    // ──────────────────────────────────────────────
    // OPERAZIONI DAL MENU CONTESTUALE
    // ──────────────────────────────────────────────

    private ContextMenu buildContextMenu(TreeItem<XmlNode> item) {
        MenuItem copyXPath = new MenuItem(I18n.t("tree.copyXPath"));
        copyXPath.setOnAction(e -> {
            if (onCopyXPath != null) onCopyXPath.accept(buildXPath(item));
        });
        MenuItem copySubtree = new MenuItem(I18n.t("tree.copySubtree"));
        copySubtree.setOnAction(e -> {
            if (onCopySubtree != null && item != null) onCopySubtree.accept(item.getValue());
        });
        MenuItem nextSame = new MenuItem(I18n.t("tree.nextSame"));
        nextSame.setOnAction(e -> selectNextSameName(item));

        ContextMenu menu = new ContextMenu(copyXPath, copySubtree,
            new SeparatorMenuItem(), nextSame, new SeparatorMenuItem());
        for (int level = 1; level <= 3; level++) {
            int target = level;
            MenuItem expand = new MenuItem(I18n.t("tree.expandLevel", target));
            expand.setOnAction(e -> expandToDepth(target));
            menu.getItems().add(expand);
        }
        MenuItem collapse = new MenuItem(I18n.t("tree.collapseAll"));
        collapse.setOnAction(e -> collapseAll());
        menu.getItems().addAll(new SeparatorMenuItem(), collapse);
        return menu;
    }

    /** XPath del nodo a partire dagli antenati nell’albero (nomi locali, come nell’albero). */
    static String buildXPath(TreeItem<XmlNode> item) {
        if (item == null) return "/";
        Deque<String> segments = new ArrayDeque<>();
        TreeItem<XmlNode> current = item;
        while (current != null) {
            String tag = current.getValue().tag();
            int index = 1;
            int sameName = 1;
            TreeItem<XmlNode> parent = current.getParent();
            if (parent != null) {
                sameName = 0;
                index = 0;
                for (TreeItem<XmlNode> sibling : parent.getChildren()) {
                    if (sibling.getValue().tag().equals(tag)) {
                        sameName++;
                        if (sibling == current) index = sameName;
                    }
                }
                if (sameName <= 1) index = 0;
            }
            segments.addFirst("/" + tag + (index > 0 ? "[" + index + "]" : ""));
            current = parent;
        }
        return segments.isEmpty() ? "/" : String.join("", segments);
    }

    private void selectNextSameName(TreeItem<XmlNode> from) {
        TreeItem<XmlNode> root = treeView.getRoot();
        if (root == null || from == null || from.getValue() == null) return;
        List<TreeItem<XmlNode>> all = new ArrayList<>();
        flatten(root, all);
        int start = all.indexOf(from);
        if (start < 0) return;
        String tag = from.getValue().tag();
        for (int step = 1; step <= all.size(); step++) {
            TreeItem<XmlNode> candidate = all.get((start + step) % all.size());
            if (candidate.getValue().tag().equals(tag)) {
                for (TreeItem<XmlNode> p = candidate.getParent(); p != null; p = p.getParent()) {
                    p.setExpanded(true);
                }
                treeView.getSelectionModel().select(candidate);
                int row = treeView.getRow(candidate);
                if (row >= 0) treeView.scrollTo(row);
                return;
            }
        }
    }

    private void flatten(TreeItem<XmlNode> item, List<TreeItem<XmlNode>> out) {
        out.add(item);
        for (TreeItem<XmlNode> child : item.getChildren()) flatten(child, out);
    }

    public void expandToDepth(int levels) {
        if (treeView.getRoot() != null) expandToDepth(treeView.getRoot(), 0, levels);
    }

    private void expandToDepth(TreeItem<XmlNode> item, int depth, int levels) {
        item.setExpanded(depth < levels);
        for (TreeItem<XmlNode> child : item.getChildren()) {
            expandToDepth(child, depth + 1, levels);
        }
    }

    public void collapseAll() {
        if (treeView.getRoot() != null) treeView.getRoot().setExpanded(false);
    }

    // ──────────────────────────────────────────────
    // RECORD MODELLO NODO
    // ──────────────────────────────────────────────

    /**
     * Nodo dell'albero.
     *
     * @param line   riga in cui termina il tag di apertura
     * @param column colonna subito dopo il {@code >} del tag di apertura:
     *               insieme alla riga individua il punto esatto nel documento
     */
    public record XmlNode(String tag, String attrs, int line, int column) {
        @Override public String toString() { return tag; }
    }

    // ──────────────────────────────────────────────
    // SAX HANDLER
    // ──────────────────────────────────────────────

    private static class TreeBuilderHandler extends DefaultHandler {

        /** Segnale di stop al raggiungimento del budget di nodi (anteprima parziale). */
        static class StopParsing extends SAXException { }

        private final int nodeBudget;
        private int addedNodes;
        private boolean partial;

        TreeBuilderHandler() {
            this(Integer.MAX_VALUE);
        }

        TreeBuilderHandler(int nodeBudget) {
            this.nodeBudget = nodeBudget;
        }

        boolean isPartial() {
            return partial;
        }

        private Locator locator;
        private final Deque<TreeItem<XmlNode>> stack = new ArrayDeque<>();
        private TreeItem<XmlNode> root;
        private int depth = 0;

        @Override
        public void setDocumentLocator(Locator locator) {
            this.locator = locator;
        }

        @Override
        public void startElement(String uri, String localName, String qName, Attributes atts)
                throws SAXException {
            depth++;
            if (depth > MAX_DEPTH) return;
            if (addedNodes >= nodeBudget) {
                partial = true;
                throw new StopParsing();
            }

            int line   = locator != null ? locator.getLineNumber()   : 0;
            int column = locator != null ? locator.getColumnNumber() : 0;
            String tag = (localName != null && !localName.isEmpty()) ? localName : qName;
            String attrsPreview = buildAttrsPreview(atts);

            TreeItem<XmlNode> item = new TreeItem<>(new XmlNode(tag, attrsPreview, line, column));

            if (stack.isEmpty()) {
                root = item;
                addedNodes++;
            } else {
                TreeItem<XmlNode> parent = stack.peek();
                if (parent.getChildren().size() < MAX_CHILDREN) {
                    parent.getChildren().add(item);
                    addedNodes++;
                }
            }
            stack.push(item);
        }

        @Override
        public void endElement(String uri, String localName, String qName) {
            if (depth <= MAX_DEPTH && !stack.isEmpty()) {
                stack.pop();
            }
            depth--;
        }

        public TreeItem<XmlNode> getRoot() { return root; }

        private String buildAttrsPreview(Attributes atts) {
            if (atts == null || atts.getLength() == 0) return "";
            StringBuilder sb = new StringBuilder();
            int max = Math.min(atts.getLength(), 3);
            for (int i = 0; i < max; i++) {
                if (i > 0) sb.append("  ");
                sb.append(atts.getQName(i)).append("=\"").append(atts.getValue(i)).append("\"");
            }
            if (atts.getLength() > 3) sb.append("  …");
            return sb.toString();
        }
    }

    // ──────────────────────────────────────────────
    // CELL RENDERER
    // ──────────────────────────────────────────────

    private class XmlTreeCell extends TreeCell<XmlNode> {
        @Override
        protected void updateItem(XmlNode item, boolean empty) {
            super.updateItem(item, empty);
            if (empty || item == null) {
                setText(null);
                setGraphic(null);
                setContextMenu(null);
            } else {
                setContextMenu(buildContextMenu(getTreeItem()));
                javafx.scene.text.TextFlow flow = new javafx.scene.text.TextFlow();

                javafx.scene.text.Text tagText = new javafx.scene.text.Text(item.tag());
                tagText.getStyleClass().add("tree-tag");
                flow.getChildren().add(tagText);

                if (!item.attrs().isEmpty()) {
                    javafx.scene.text.Text attrText = new javafx.scene.text.Text("  " + item.attrs());
                    attrText.getStyleClass().add("tree-attr");
                    flow.getChildren().add(attrText);
                }

                setGraphic(flow);
                setText(null);
            }
        }
    }
}
