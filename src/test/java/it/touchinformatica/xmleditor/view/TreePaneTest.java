package it.touchinformatica.xmleditor.view;

import javafx.scene.control.TreeItem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Filtro testuale dell’albero: clone con risultati e antenati. */
class TreePaneTest {

    private static TreeItem<TreePane.XmlNode> node(String tag, String attrs,
                                                   TreeItem<TreePane.XmlNode>... children) {
        TreeItem<TreePane.XmlNode> item = new TreeItem<>(
            new TreePane.XmlNode(tag, attrs, 1, 1));
        item.getChildren().addAll(children);
        return item;
    }

    @Test
    @DisplayName("il clone filtrato conserva antenati e corrispondenze")
    void filteredCloneKeepsAncestors() {
        TreeItem<TreePane.XmlNode> root = node("root", "",
            node("a", "name=\"alpha\""),
            node("b", "", node("c", "name=\"beta\"")));

        TreeItem<TreePane.XmlNode> clone = TreePane.filteredClone(root, "beta");

        assertNotNull(clone);
        assertEquals("root", clone.getValue().tag());
        assertEquals(1, clone.getChildren().size());
        assertEquals("b", clone.getChildren().get(0).getValue().tag());
        assertEquals("c", clone.getChildren().get(0).getChildren().get(0).getValue().tag());
        assertNull(TreePane.filteredClone(root, "zzz"));
    }

    private static int countNodes(TreeItem<TreePane.XmlNode> item) {
        if (item == null) return 0;
        int count = 1;
        for (TreeItem<TreePane.XmlNode> child : item.getChildren()) count += countNodes(child);
        return count;
    }

    @Test
    @DisplayName("il parsing parziale si ferma al budget di nodi")
    void partialParseStopsAtNodeBudget() throws Exception {
        StringBuilder sb = new StringBuilder("<root>");
        for (int i = 0; i < 100; i++) sb.append("<item>").append(i).append("</item>");
        sb.append("</root>");
        boolean[] partial = {false};

        var root = TreePane.parseTree(sb.toString(), sb.length(), 10, partial);

        assertNotNull(root);
        assertTrue(partial[0], "deve segnalare l’anteprima parziale");
        assertEquals(10, countNodes(root), "radice + 9 figli, poi stop al budget");
    }

    @Test
    @DisplayName("il parsing parziale si ferma al budget di caratteri")
    void partialParseStopsAtCharBudget() throws Exception {
        StringBuilder sb = new StringBuilder("<root>");
        for (int i = 0; i < 5000; i++) sb.append("<item>value-").append(i).append("</item>");
        sb.append("</root>");
        boolean[] partial = {false};

        var root = TreePane.parseTree(sb.toString(), 500, Integer.MAX_VALUE, partial);

        assertNotNull(root);
        assertTrue(partial[0]);
        assertTrue(countNodes(root) < 100, "solo i nodi nel prefisso letto");
    }

    @Test
    @DisplayName("il filtro confronta anche gli attributi")
    void filteredCloneMatchesAttributes() {
        TreeItem<TreePane.XmlNode> root = node("root", "", node("item", "id=\"42\""));

        assertNotNull(TreePane.filteredClone(root, "42"));
        assertNull(TreePane.filteredClone(root, "43"));
    }
}
