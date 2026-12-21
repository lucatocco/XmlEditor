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

    @Test
    @DisplayName("il filtro confronta anche gli attributi")
    void filteredCloneMatchesAttributes() {
        TreeItem<TreePane.XmlNode> root = node("root", "", node("item", "id=\"42\""));

        assertNotNull(TreePane.filteredClone(root, "42"));
        assertNull(TreePane.filteredClone(root, "43"));
    }
}
