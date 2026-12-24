package it.touchinformatica.xmleditor.view;

import javafx.scene.Node;
import javafx.scene.layout.Region;

/**
 * Icone della barra degli strumenti, disegnate come forme vettoriali.
 *
 * <p>Prima erano emoji nel testo del pulsante, ma JavaFX non disegna i font a
 * colori: su Linux, dove l'unico font emoji installato è di norma Noto Color
 * Emoji, i pulsanti restavano senza icona. Un tracciato vettoriale non dipende
 * dai font installati, si adatta a qualsiasi dimensione e prende il colore dal
 * CSS come qualunque altro nodo.</p>
 *
 * <p>I tracciati sono disegnati su una griglia 24×24; {@code -fx-shape} li scala
 * alla dimensione richiesta.</p>
 */
final class Icons {

    static final String NEW_TAB  = "M11 4h2v7h7v2h-7v7h-2v-7H4v-2h7z";
    static final String OPEN     = "M2 5h7l2 2h11v13H2zM4 18h15V9H4z";
    static final String SAVE     = "M3 3h14l4 4v14H3zM5 19h2v-7h10v7h2V8l-3-3v4H7V5H5zM9 5v2h5V5zM9 14v5h6v-5z";
    static final String HOME     = "M2 10L12 2l10 8v12h-8v-7h-4v7H2zM4 20h4v-7h8v7h4v-9l-8-6.5L4 11z";
    static final String FOLDER   = "M2 4h8l2 2h10v3H5L2 19zM6 11h18l-3 10H3z";
    static final String CODE     = "M8 5L1 12l7 7 1.6-1.6L4.2 12l5.4-5.4zM16 5l7 7-7 7-1.6-1.6 5.4-5.4-5.4-5.4zM13 2h2l-4 20H9z";
    static final String TREE     = "M3 2h7v7H7v3h7v-2h7v5h-7v-1H7v5h7v-2h7v5h-7v-1H5V9H3z";
    static final String LOG      = "M2 3h20v18H2zM4 19h16V5H4zM6 8l1-1 5 5-5 5-1-1 4-4zM12 15h6v2h-6z";
    static final String ISSUES   = "M12 1L24 22H0zM3.5 20h17L12 5zM11 10h2v5h-2zM11 16h2v2h-2z";
    static final String THEME    = "M12 2a10 10 0 1 1 0 20 10 10 0 1 1 0-20zM12 4v16a8 8 0 0 0 0-16z";
    static final String REFRESH  = "M21 2v8h-8l3.5-3.5A7.5 7.5 0 1 0 19 14h2.5a10 10 0 1 1-3.2-9.3z";
    static final String CLOSE    = "M4 5.5L5.5 4l6.5 6.5L18.5 4 20 5.5 13.5 12 20 18.5 18.5 20 12 13.5 5.5 20 4 18.5 10.5 12z";
    static final String GRID     = "M2 3h20v18H2zM4 19h4v-5H4zM10 19h10v-5H10zM4 12h4V8H4zM10 12h10V8H10z";
    static final String UNDO     = "M8 8V4L2 10l6 6v-4h6a4 4 0 0 1 0 8h-3v2h3a6 6 0 0 0 0-12H8z";
    static final String REDO     = "M16 8V4l6 6-6 6v-4h-6a4 4 0 0 0 0 8h3v2h-3a6 6 0 0 1 0-12h6z";
    static final String FORMAT   = "M3 4h18v2H3zM7 9h14v2H7zM7 14h14v2H7zM3 19h18v2H3z";
    static final String SCHEMA   = "M6 2h8l6 6v14H6zM8 20h10V10h-6V4H8z";
    static final String VALIDATE = "M9 16.2 4.8 12l-1.4 1.4L9 19 21 7l-1.4-1.4z";
    static final String FIND     = "M10 2a8 8 0 1 0 4.94 14.29l4.88 4.88 1.42-1.42-4.88-4.88A8 8 0 0 0 10 2zm0 2a6 6 0 1 1 0 12 6 6 0 0 1 0-12z";
    static final String LINE     = "M7 3h2v18H7zM15 3h2v18h-2zM3 7h18v2H3zM3 15h18v2H3z";

    private static final double SIZE = 15;

    private Icons() {}

    /** Nodo icona pronto per {@code setGraphic}, colorato dal CSS. */
    static Node of(String svgPath) {
        Region icon = new Region();
        icon.setStyle("-fx-shape: \"" + svgPath + "\";");
        icon.getStyleClass().add("toolbar-icon");
        icon.setMinSize(SIZE, SIZE);
        icon.setPrefSize(SIZE, SIZE);
        icon.setMaxSize(SIZE, SIZE);
        return icon;
    }
}
