package com.packvium.commerce;

import com.packvium.support.SortKey;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The one byte-comparable spelling of a commerce result: sorted keys, no padding, and only
 * the quote, the backslash and the control characters escaped, as every engine writes it.
 * {@link com.packvium.serialization.JsonWriter} is not reused because it spells backspace and
 * form feed otherwise. O(n log n) in the document size, for the key sorts.
 */
final class CanonicalJson {
    private CanonicalJson() {
    }

    static String encode(Object value) {
        StringBuilder out = new StringBuilder();
        append(out, value);
        return out.toString();
    }

    private static void append(StringBuilder out, Object value) {
        if (value == null) {
            out.append("null");
        } else if (value instanceof String text) {
            appendString(out, text);
        } else if (value instanceof Boolean || value instanceof Long || value instanceof Integer
                || value instanceof BigInteger) {
            out.append(value);
        } else if (value instanceof Map<?, ?> object) {
            appendObject(out, object);
        } else if (value instanceof List<?> array) {
            appendArray(out, array);
        } else {
            throw new IllegalStateException("Cannot serialize " + value.getClass().getName());
        }
    }

    /** Members in code-point order of their names. O(n log n). */
    private static void appendObject(StringBuilder out, Map<?, ?> object) {
        Map<String, Object> members = new TreeMap<>(SortKey::compareCodePoints);
        object.forEach((name, value) -> members.put(name.toString(), value));
        out.append('{');
        boolean first = true;
        for (Map.Entry<String, Object> member : members.entrySet()) {
            if (!first) {
                out.append(',');
            }
            first = false;
            appendString(out, member.getKey());
            out.append(':');
            append(out, member.getValue());
        }
        out.append('}');
    }

    private static void appendArray(StringBuilder out, List<?> array) {
        out.append('[');
        for (int index = 0; index < array.size(); index++) {
            if (index > 0) {
                out.append(',');
            }
            append(out, array.get(index));
        }
        out.append(']');
    }

    private static void appendString(StringBuilder out, String text) {
        out.append('"');
        for (int index = 0; index < text.length(); index++) {
            char character = text.charAt(index);
            switch (character) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> appendCharacter(out, text, index, character);
            }
        }
        out.append('"');
    }

    private static void appendCharacter(StringBuilder out, String text, int index, char character) {
        if (character < 0x20) {
            out.append(String.format("\\u%04x", (int) character));
            return;
        }
        if (Character.isSurrogate(character) && !pairedSurrogate(text, index)) {
            // PHP refuses to encode a string that is not valid UTF-8 rather than mangle it.
            throw new IllegalStateException("Malformed UTF-8 characters, possibly incorrectly encoded");
        }
        out.append(character);
    }

    private static boolean pairedSurrogate(String text, int index) {
        char character = text.charAt(index);
        if (Character.isHighSurrogate(character)) {
            return index + 1 < text.length() && Character.isLowSurrogate(text.charAt(index + 1));
        }
        return index > 0 && Character.isHighSurrogate(text.charAt(index - 1));
    }
}
