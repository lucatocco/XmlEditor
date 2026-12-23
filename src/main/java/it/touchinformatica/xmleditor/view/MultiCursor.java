package it.touchinformatica.xmleditor.view;

import javafx.scene.control.IndexRange;
import javafx.scene.input.*;
import javafx.scene.paint.Color;
import org.fxmisc.richtext.*;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

/** Un cursore nativo e copie grafiche. Ogni gesto produce un solo gruppo di undo. */
final class MultiCursor {
    private static final int LIMIT = 256;
    private final CodeArea area;
    private final List<Marker> extras = new ArrayList<>();
    private int serial;
    private record Marker(IndexRange range, CaretNode caret,
                          SelectionImpl<Collection<String>, String, Collection<String>> selection) {}

    MultiCursor(CodeArea area) {
        this.area = area;
        area.selectionProperty().addListener((o, old, value) -> clear());
        area.textProperty().addListener((o, old, value) -> clear());
        area.addEventFilter(MouseEvent.MOUSE_PRESSED, event -> {
            if (event.getButton() != MouseButton.PRIMARY) return;
            if (!event.isAltDown()) { clear(); return; }
            event.consume();
            area.requestFocus();
            var point = area.sceneToLocal(event.getSceneX(), event.getSceneY());
            int pos = area.hit(point.getX(), point.getY()).getInsertionIndex();
            if (contains(area.getSelection(), pos)) return;
            for (var marker : extras) {
                if (contains(marker.range, pos)) {
                    extras.remove(marker);
                    remove(marker);
                    return;
                }
            }
            if (extras.size() < LIMIT - 1) add(new IndexRange(pos, pos));
        });
        area.addEventFilter(MouseEvent.MOUSE_RELEASED, event -> {
            if (event.isAltDown() && event.getButton() == MouseButton.PRIMARY) event.consume();
        });
        area.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (!active()) return;
            KeyCode code = event.getCode();
            if (event.isControlDown() || event.isMetaDown()) {
                switch (code) {
                    case C -> copy(false);
                    case X -> copy(true);
                    case V -> paste();
                    default -> { if (!code.isModifierKey()) clear(); return; }
                }
            } else {
                switch (code) {
                    case ESCAPE -> clear();
                    case BACK_SPACE -> edit("", -1);
                    case DELETE -> edit("", 1);
                    case ENTER -> edit("\n", 0);
                    case TAB -> edit("\t", 0);
                    default -> { if (code.isNavigationKey()) clear(); return; }
                }
            }
            event.consume();
        });
        area.addEventFilter(KeyEvent.KEY_TYPED, event -> {
            if (!active() || event.isMetaDown() || (event.isControlDown() && !event.isAltDown())) return;
            String s = event.getCharacter();
            if (!s.isEmpty() && !Character.isISOControl(s.charAt(0)) && !KeyEvent.CHAR_UNDEFINED.equals(s))
                edit(s, 0);
            event.consume();
        });
    }

    private static boolean contains(IndexRange range, int pos) {
        return pos >= range.getStart() && pos <= range.getEnd();
    }

    boolean active() { return !extras.isEmpty(); }

    private void add(IndexRange range) {
        String id = "extra-" + serial++;
        var caret = new CaretNode(id, area, range.getEnd());
        caret.setStyle("-fx-stroke: #ed7a23; -fx-stroke-width: 2;");
        area.addCaret(caret);
        SelectionImpl<Collection<String>, String, Collection<String>> selection = null;
        if (range.getLength() != 0) {
            selection = new SelectionImpl<>(id, area, path -> path.setFill(Color.web("#409cea", 0.45)));
            selection.selectRange(range.getStart(), range.getEnd());
            area.addSelection(selection);
        }
        extras.add(new Marker(range, caret, selection));
    }

    private void remove(Marker marker) {
        area.removeCaret(marker.caret);
        marker.caret.dispose();
        if (marker.selection != null) {
            area.removeSelection(marker.selection);
            marker.selection.dispose();
        }
    }

    void clear() {
        extras.forEach(this::remove);
        extras.clear();
    }

    boolean occurrences(String selection) {
        String text = area.getText();
        int primary = area.getSelection().getStart();
        var matches = new ArrayList<IndexRange>();
        for (int i = text.indexOf(selection); i >= 0;) {
            if (i < primary + selection.length() && i + selection.length() > primary) {
                i = text.indexOf(selection, primary + selection.length());
                continue;
            }
            matches.add(new IndexRange(i, i + selection.length()));
            if (matches.size() >= LIMIT) return false;
            i = text.indexOf(selection, i + selection.length());
        }
        clear();
        matches.forEach(this::add);
        area.requestFocus();
        return true;
    }

    private List<IndexRange> ranges() {
        var list = new ArrayList<IndexRange>();
        list.add(area.getSelection());
        extras.forEach(m -> list.add(m.range));
        list.sort(Comparator.comparingInt(IndexRange::getStart));
        return list;
    }

    boolean copy(boolean cut) {
        if (!active()) return false;
        String copied = ranges().stream().filter(r -> r.getLength() > 0)
            .map(r -> area.getText(r.getStart(), r.getEnd())).collect(Collectors.joining("\n"));
        if (!copied.isEmpty()) {
            var content = new ClipboardContent();
            content.putString(copied);
            if (Clipboard.getSystemClipboard().setContent(content) && cut) edit("", 0);
        }
        return true;
    }

    boolean paste() {
        if (!active()) return false;
        String pasted = Clipboard.getSystemClipboard().getString();
        if (pasted != null) edit(pasted.replace("\r\n", "\n").replace('\r', '\n'), 0);
        return true;
    }

    private void edit(String insert, int deletion) {
        if (!area.isEditable()) return;
        var ranges = ranges();
        int primary = ranges.indexOf(area.getSelection());
        String text = area.getText();
        var positions = new ArrayList<Integer>();
        int delta = 0;
        for (int i = 0; i < ranges.size(); i++) {
            IndexRange r = ranges.get(i);
            int a = r.getStart(), b = r.getEnd();
            if (a == b) {
                if (deletion < 0 && a > 0) a = text.offsetByCodePoints(a, -1);
                if (deletion > 0 && b < text.length()) b = text.offsetByCodePoints(b, 1);
            }
            ranges.set(i, new IndexRange(a, b));
            positions.add(a + delta + insert.length());
            delta += insert.length() - (b - a);
        }
        clear();
        var changes = area.createMultiChange();
        boolean changed = false;
        for (var r : ranges.reversed()) {
            if (r.getLength() == 0 && insert.isEmpty()) continue;
            changes.replaceTextAbsolutely(r.getStart(), r.getEnd(), insert);
            changed = true;
        }
        if (changed) changes.commit();
        int main = positions.get(primary);
        area.moveTo(main);
        area.requestFollowCaret();
        positions.stream().distinct().filter(p -> p != main).forEach(p -> add(new IndexRange(p, p)));
    }
}
