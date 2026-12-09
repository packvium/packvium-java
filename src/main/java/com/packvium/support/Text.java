package com.packvium.support;

/** String rules shared with the Python and PHP engines, which are ASCII-only where Java is not. */
public final class Text {
    /** The whitespace of {@code \s} over ASCII text: space, tab, newline, return, form feed, vertical tab. */
    private static final String TRIMMED = " \t\n\r\f\u000B";

    private Text() {
    }

    /**
     * Strips exactly the six ASCII spaces the reference strips from a measure or a unit code. A
     * no-break space, U+0085, U+2003 and the separators U+001C..U+001F are not padding, and
     * neither is NUL. O(length).
     */
    public static String trim(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && TRIMMED.indexOf(value.charAt(start)) >= 0) {
            start++;
        }
        while (end > start && TRIMMED.indexOf(value.charAt(end - 1)) >= 0) {
            end--;
        }
        return value.substring(start, end);
    }

    /** Lower-cases ASCII letters only, so a unit name never depends on the host locale. */
    public static String asciiLower(String value) {
        StringBuilder lowered = new StringBuilder(value.length());
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            lowered.append(character >= 'A' && character <= 'Z' ? (char) (character + 32) : character);
        }
        return lowered.toString();
    }

    /**
     * A unit code as the unit tables key it; null, which is no code at all, keys nothing, so it is
     * refused as an unknown unit rather than failing. The reference lower-cases with Unicode
     * rules, under which the Kelvin sign U+212A is the only non-ASCII character that becomes an
     * ASCII letter, so it keys as {@code k}; every other non-ASCII character keys nothing either way.
     */
    public static String unitKey(String unit) {
        return unit == null ? "" : asciiLower(trim(unit)).replace('\u212A', 'k');
    }

    /** How a refusal names a unit: Python's {@code str}, so a missing one reads {@code None}. */
    public static String unitName(String unit) {
        return unit == null ? "None" : unit;
    }
}
