package it.touchinformatica.xmleditor.service;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Formattazione di un XML che il parser rifiuta perché non ben formato.
 *
 * <p>Lavora sul testo, non su un DOM: riconosce tag, commenti, CDATA, istruzioni
 * di elaborazione e DOCTYPE quanto basta per non spezzarli, e cambia soltanto gli
 * spazi tra un tag e l'altro. Tutto il resto — testo, attributi, dichiarazione,
 * anche le parti rotte — esce esattamente com'era: una formattazione non deve mai
 * far perdere o alterare contenuto, tanto meno in un file che va ancora corretto.</p>
 *
 * <p>Le regole di indentazione sono quelle del pretty print normale: quattro spazi
 * per livello, e gli elementi con testo o CDATA tra i figli (contenuto misto) o
 * marcati {@code xml:space="preserve"} restano intatti.</p>
 *
 * <p>Come si rimedia agli errori più comuni:</p>
 * <ul>
 *   <li>un tag di chiusura che chiude un elemento più esterno considera chiusi lì
 *       anche gli elementi rimasti aperti in mezzo</li>
 *   <li>un tag di chiusura che non corrisponde a nessun elemento aperto — di solito
 *       un nome scritto male, {@code <Nome>…</Nmoe>} — chiude l'elemento corrente</li>
 *   <li>un {@code <} che non apre niente ({@code a < b}) resta testo</li>
 *   <li>un tag senza {@code >} finisce dove inizia il tag successivo, invece di
 *       inglobare il resto del file</li>
 *   <li>un commento o una sezione CDATA mai chiusi arrivano fino alla fine del file,
 *       come per il parser, e lì restano com'erano</li>
 * </ul>
 */
final class LenientXmlFormatter {

    private static final Pattern PRESERVE =
        Pattern.compile("\\sxml:space\\s*=\\s*([\"'])preserve\\1");

    private LenientXmlFormatter() {}

    // ──────────────────────────────────────────────
    // STRUTTURA
    // ──────────────────────────────────────────────

    private sealed interface Node permits Leaf, Element {}

    private enum Kind { TEXT, CDATA, MARKUP }

    /** Testo, CDATA, commento, PI, DOCTYPE, tag vuoto o tag isolato: si riscrive tale e quale. */
    private record Leaf(Kind kind, String raw) implements Node {

        boolean isBlankText() {
            return kind == Kind.TEXT && raw.isBlank();
        }

        /** Testo vero o CDATA: dove c'è, gli spazi attorno fanno parte del contenuto. */
        boolean isContent() {
            return kind == Kind.CDATA || (kind == Kind.TEXT && !raw.isBlank());
        }
    }

    private static final class Element implements Node {
        final String name;
        final String startTag;
        final boolean preserve;
        final List<Node> children = new ArrayList<>();
        String endTag;   // null se l'elemento non è mai stato chiuso

        Element(String name, String startTag) {
            this.name     = name;
            this.startTag = startTag;
            this.preserve = PRESERVE.matcher(startTag).find();
        }
    }

    // ──────────────────────────────────────────────
    // FORMATTAZIONE
    // ──────────────────────────────────────────────

    static String format(String xml) {
        Element document = new Element("", "");
        build(xml, document);

        StringBuilder out = new StringBuilder();
        for (Node node : document.children) {
            if (node instanceof Leaf leaf && leaf.isBlankText()) continue;
            if (!out.isEmpty()) out.append('\n');
            if (node instanceof Leaf leaf && leaf.kind() == Kind.TEXT) {
                // Fuori dall'elemento radice gli spazi non contano
                out.append(leaf.raw().strip());
            } else {
                write(node, 0, out);
            }
        }
        return out.isEmpty() ? xml : out.append('\n').toString();
    }

    /** Scompone il testo e ne ricostruisce l'albero, rimediando agli errori. */
    private static void build(String xml, Element document) {
        Deque<Element> open = new ArrayDeque<>();
        open.push(document);
        StringBuilder text = new StringBuilder();

        int n = xml.length();
        int i = 0;
        while (i < n) {
            if (xml.charAt(i) != '<') {
                int next = xml.indexOf('<', i);
                if (next < 0) next = n;
                text.append(xml, i, next);
                i = next;
                continue;
            }

            int end;
            Kind kind = Kind.MARKUP;
            boolean endTag = false;
            boolean startTag = false;

            if (xml.startsWith("<!--", i)) {
                end = endAfter(xml, "-->", i + 4);
            } else if (xml.startsWith("<![CDATA[", i)) {
                end = endAfter(xml, "]]>", i + 9);
                kind = Kind.CDATA;
            } else if (xml.startsWith("<?", i)) {
                end = endAfter(xml, "?>", i + 2);
            } else if (xml.startsWith("<!", i)) {
                end = declarationEnd(xml, i + 2);
            } else if (xml.startsWith("</", i)) {
                end = tagEnd(xml, i + 2);
                endTag = true;
            } else if (i + 1 < n && isNameStart(xml.charAt(i + 1))) {
                end = tagEnd(xml, i + 1);
                startTag = true;
            } else {
                text.append('<');   // non apre niente: è testo
                i++;
                continue;
            }

            Element current = open.peek();
            flushText(text, current);
            String raw = xml.substring(i, end);

            if (startTag && !raw.endsWith("/>")) {
                Element element = new Element(tagName(raw, 1), raw);
                current.children.add(element);
                open.push(element);
            } else if (endTag) {
                close(open, document, tagName(raw, 2), raw);
            } else {
                current.children.add(new Leaf(kind, raw));
            }
            i = end;
        }
        flushText(text, open.peek());
    }

    private static void close(Deque<Element> open, Element document, String name, String raw) {
        for (Element candidate : open) {
            if (candidate == document) break;
            if (candidate.name.equals(name)) {
                while (open.peek() != candidate) open.pop();   // rimasti aperti
                open.pop().endTag = raw;
                return;
            }
        }
        if (open.peek() != document) {
            open.pop().endTag = raw;   // nome sbagliato: chiude l'elemento corrente
        } else {
            document.children.add(new Leaf(Kind.MARKUP, raw));   // chiusura di troppo
        }
    }

    // Scrittura iterativa: un documento annidato migliaia di livelli non deve
    // dipendere dalla dimensione dello stack Java.
    private sealed interface Task permits Visit, Prefix, End {}

    private record Visit(Node node, int depth, boolean verbatim) implements Task {}

    private record Prefix(int depth) implements Task {}

    private record End(Element element, int depth, boolean verbatim, boolean hasKept)
            implements Task {}

    private static void write(Node node, int depth, StringBuilder out) {
        Deque<Task> stack = new ArrayDeque<>();
        stack.push(new Visit(node, depth, false));

        while (!stack.isEmpty()) {
            Task task = stack.pop();
            if (task instanceof Prefix prefix) {
                out.append('\n').append(XmlService.INDENT_UNIT.repeat(prefix.depth()));
            } else if (task instanceof End end) {
                Element element = end.element();
                if (element.endTag != null) {
                    if (!end.verbatim() && end.hasKept()) {
                        out.append('\n').append(XmlService.INDENT_UNIT.repeat(end.depth()));
                    }
                    out.append(element.endTag);
                }
            } else if (task instanceof Visit visit) {
                if (visit.node() instanceof Leaf leaf) {
                    out.append(leaf.raw());
                    continue;
                }
                Element element = (Element) visit.node();
                boolean verbatim = visit.verbatim() || element.preserve
                    || element.children.stream()
                        .anyMatch(c -> c instanceof Leaf leaf && leaf.isContent());

                out.append(element.startTag);
                if (verbatim) {
                    stack.push(new End(element, visit.depth(), true, false));
                    for (int i = element.children.size() - 1; i >= 0; i--) {
                        stack.push(new Visit(element.children.get(i), visit.depth(), true));
                    }
                } else {
                    List<Node> kept = element.children.stream()
                        .filter(c -> !(c instanceof Leaf leaf && leaf.isBlankText()))
                        .toList();
                    stack.push(new End(element, visit.depth(), false, !kept.isEmpty()));
                    for (int i = kept.size() - 1; i >= 0; i--) {
                        stack.push(new Visit(kept.get(i), visit.depth() + 1, false));
                        stack.push(new Prefix(visit.depth() + 1));
                    }
                }
            }
        }
    }

    // ──────────────────────────────────────────────
    // SCANSIONE
    // ──────────────────────────────────────────────

    private static void flushText(StringBuilder text, Element parent) {
        if (text.isEmpty()) return;
        parent.children.add(new Leaf(Kind.TEXT, text.toString()));
        text.setLength(0);
    }

    /** Fine di un costrutto chiuso da un terminatore fisso; senza terminatore, fine del file. */
    private static int endAfter(String xml, String terminator, int from) {
        int at = xml.indexOf(terminator, from);
        return at < 0 ? brokenEnd(xml, from, xml.length()) : at + terminator.length();
    }

    /**
     * Fine di un tag di apertura o chiusura. Un {@code >} tra virgolette fa parte di
     * un attributo; un {@code <} invece in un tag non può comparire, nemmeno tra
     * virgolette: se c'è, il tag non è stato chiuso e finisce lì.
     */
    private static int tagEnd(String xml, int from) {
        char quote = 0;
        for (int j = from; j < xml.length(); j++) {
            char c = xml.charAt(j);
            if (c == '<') return brokenEnd(xml, from, j);
            if (quote != 0) {
                if (c == quote) quote = 0;
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '>') {
                return j + 1;
            }
        }
        return brokenEnd(xml, from, xml.length());
    }

    /** Fine di una dichiarazione come DOCTYPE, compreso l'eventuale subset interno tra [ ]. */
    private static int declarationEnd(String xml, int from) {
        char quote = 0;
        int brackets = 0;
        for (int j = from; j < xml.length(); j++) {
            char c = xml.charAt(j);
            if (quote != 0) {
                if (c == quote) quote = 0;
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '[') {
                brackets++;
            } else if (c == ']') {
                brackets = Math.max(0, brackets - 1);
            } else if (c == '>' && brackets == 0) {
                return j + 1;
            } else if (c == '<' && brackets == 0) {
                return brokenEnd(xml, from, j);
            }
        }
        return brokenEnd(xml, from, xml.length());
    }

    /**
     * Fine di un costrutto rimasto aperto, che si ferma al tag successivo o alla fine
     * del file: gli spazi prima di quel punto sono indentazione, non parte del
     * costrutto, altrimenti ogni formattazione ne aggiungerebbe altri.
     */
    private static int brokenEnd(String xml, int from, int next) {
        int end = next;
        while (end > from && Character.isWhitespace(xml.charAt(end - 1))) end--;
        return end;
    }

    private static String tagName(String raw, int from) {
        int j = from;
        while (j < raw.length()) {
            char c = raw.charAt(j);
            if (Character.isWhitespace(c) || c == '/' || c == '>' || c == '<') break;
            j++;
        }
        return raw.substring(from, j);
    }

    private static boolean isNameStart(char c) {
        return Character.isLetter(c) || c == '_' || c == ':';
    }
}
