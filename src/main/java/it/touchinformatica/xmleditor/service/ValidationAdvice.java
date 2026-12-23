package it.touchinformatica.xmleditor.service;

import it.touchinformatica.xmleditor.util.I18n;
import java.util.regex.Pattern;

/** I codici Xerces sono stabili anche quando il JDK traduce il messaggio. */
public final class ValidationAdvice {
    private ValidationAdvice() {}

    private static final Pattern QUOTED = Pattern.compile("(?<![\\p{L}\\d])(['\"])(.{1,180}?)\\1");

    public static String summary(String message) {
        if (message == null) return "";
        int colon = message.indexOf(':');
        if (colon < 0) return message;
        String code = message.substring(0, colon).trim();
        String key = switch (code) {
            case "cvc-complex-type.2.4.a" -> "order";
            case "cvc-complex-type.2.4.b" -> "missing";
            case "cvc-complex-type.2.4.d" -> "extra";
            case "cvc-complex-type.4" -> "required";
            case "cvc-complex-type.3.2.2" -> "attribute";
            case "cvc-elt.1.a" -> "root";
            case "cvc-enumeration-valid" -> "enum";
            case "cvc-pattern-valid" -> "pattern";
            case "cvc-length-valid", "cvc-minLength-valid", "cvc-maxLength-valid" -> "length";
            case "cvc-minInclusive-valid", "cvc-maxInclusive-valid",
                 "cvc-minExclusive-valid", "cvc-maxExclusive-valid" -> "range";
            case "cvc-datatype-valid.1.2.1", "cvc-datatype-valid.1.2.2",
                 "cvc-datatype-valid.1.2.3", "cvc-attribute.3", "cvc-type.3.1.3" -> "type";
            case "src-resolve", "src-resolve.4.1", "src-resolve.4.2",
                 "schema_reference.4" -> "reference";
            default -> null;
        };
        if (key == null) return message;
        String hint = I18n.t("advice." + key);
        if (key.equals("type")) {
            if (message.contains("'date'") || message.contains("\"date\"")) hint += "  2026-12-31";
            else if (message.contains("'decimal'") || message.contains("\"decimal\"")) hint += "  12.50";
        }
        if (key.equals("enum") || key.equals("missing") || key.equals("order")) {
            boolean enumeration = key.equals("enum");
            int end = message.lastIndexOf(enumeration ? ']' : '}');
            int start = message.lastIndexOf(enumeration ? '[' : '{', end);
            if (start > colon && end > start)
                return hint + " " + message.substring(start, end + 1);
        }
        var matcher = QUOTED.matcher(message).region(colon + 1, Math.min(message.length(), colon + 2048));
        StringBuilder values = new StringBuilder();
        while (matcher.find() && values.length() < 240) {
            values.append("  ").append(matcher.group());
            if (key.equals("required") || key.equals("attribute")) break;
        }
        return hint + values;
    }

    public static String details(String message) {
        String summary = summary(message);
        return summary.equals(message) || message == null ? summary : summary + "\n" + message;
    }
}
