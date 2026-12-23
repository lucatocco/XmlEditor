package it.touchinformatica.xmleditor.view;

import java.util.ArrayDeque;
import java.util.regex.Pattern;

/** Calcolo degli intervalli sul testo originale, prima di modificare CodeArea. */
final class EditorEdits {
    private EditorEdits() {}
    record Edit(int from, int to, String value, int start, int end) {}
    record Element(String name, int open, int close) {}
    private record Opening(String name, int start, int end) {}

    static int lineEnd(String text, int offset) {
        int end = text.indexOf('\n', offset);
        return end < 0 ? text.length() : end;
    }

    /** -1 su, 0 duplica, +1 giù. Una selezione fino a colonna zero esclude l'ultima riga. */
    static Edit lines(String text, int start, int end, int direction) {
        int a = text.lastIndexOf('\n', start - 1) + 1;
        int b = lineEnd(text, Math.max(start, end - 1));
        String block = text.substring(a, b);
        if (direction == 0) {
            int shift = block.length() + 1;
            return new Edit(b, b, "\n" + block, start + shift, end + shift);
        }
        if (direction < 0) {
            if (a == 0) return null;
            int prev = text.lastIndexOf('\n', a - 2) + 1;
            return new Edit(prev, b, block + "\n" + text.substring(prev, a - 1),
                start - (a - prev), end - (a - prev));
        }
        if (b == text.length()) return null;
        int next = lineEnd(text, b + 1);
        return new Edit(a, next, text.substring(b + 1, next) + "\n" + block,
            start + next - b, Math.min(text.length(), end + next - b));
    }

    static String comment(String text) {
        String inner = text.strip();
        if (inner.startsWith("<!--") && inner.endsWith("-->") && inner.length() >= 7) {
            String body = inner.substring(4, inner.length() - 3);
            if (body.contains("--")) return null;
            int i = text.indexOf(inner);
            return text.substring(0, i) + body + text.substring(i + inner.length());
        }
        if (text.contains("--") || text.endsWith("-")) return null;
        return "<!--" + text + "-->";
    }

    private static final String PART = "[\\p{L}_][\\p{L}\\p{M}\\p{N}_.\\-·]*";
    private static final Pattern NAME = Pattern.compile(PART + "(?::" + PART + ")?");
    static boolean validName(String name) { return NAME.matcher(name).matches(); }

    /** Per F2 richiede il cursore nel tag; per il folding cerca prima sulla riga,
     * poi tra gli antenati. Commenti, CDATA e istruzioni non sono elementi. */
    static Element element(String text, int caret, boolean fold) {
        int limit = fold ? lineEnd(text, caret) : caret;
        var stack = new ArrayDeque<Opening>();
        for (int i = text.indexOf('<'); i >= 0; ) {
            int skip = EditorPane.skipMarkup(text, i);
            if (skip > i) {
                i = text.indexOf('<', skip);
                continue;
            }
            if (i > limit && stack.isEmpty()) return null;
            var tag = EditorPane.parseTag(text, i);
            if (tag == null) return null;
            if (tag.selfClosing()) {
                if (!fold && i <= caret && caret < tag.end()) return new Element(tag.name(), i, -1);
            } else if (!tag.endTag()) {
                stack.push(new Opening(tag.name(), i, tag.end()));
            } else {
                if (stack.isEmpty() || !stack.peek().name().equals(tag.name())) return null;
                Opening open = stack.pop();
                boolean match = fold
                    ? open.start() <= limit && i > limit
                    : (caret >= open.start() && caret < open.end()) || (caret >= i && caret < tag.end());
                if (match) return new Element(tag.name(), open.start(), i);
            }
            i = text.indexOf('<', tag.end());
        }
        return null;
    }
}
