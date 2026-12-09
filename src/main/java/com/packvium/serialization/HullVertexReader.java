package com.packvium.serialization;

import com.packvium.domain.Vertex;
import com.packvium.support.ObjectRefusal;
import com.packvium.support.PythonRepr;
import com.packvium.support.Text;
import com.packvium.unit.Length;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Wire hull vertices, read as the Python engine reads them.
 *
 * <p>No admission rule looks inside a vertex, so a malformed one reaches the reference's reader
 * and is refused with whatever text Python raises there: a type error for a vertex that is not an
 * object, a key error for a missing axis, a division by zero for {@code "5/0"}. This reader raises
 * the same text. A coordinate past a {@code long} becomes a stand-in above the hull coordinate
 * limit, one per distinct tick count, so the hull's own rules refuse it in the order they refuse
 * the value itself. O(vertices) plus the length of each coordinate's text.
 */
final class HullVertexReader {
    private static final String OUT_OF_RANGE = "Scaled unit value exceeds integer range";
    private static final List<String> AXES = List.of("x", "y", "z");
    private static final Pattern WITH_UNIT =
            Pattern.compile("^(.+?)\\s*(mm|cm|m|in|inch|inches|ft|ticks?)$", Pattern.CASE_INSENSITIVE | Pattern.UNIX_LINES);
    private static final String SPACE = "[ \\t\\n\\r\\f\\x0B]";
    private static final Pattern MIXED =
            Pattern.compile("([+-]?)([0-9]+)" + SPACE + "+([0-9]+)" + SPACE + "*/" + SPACE + "*([0-9]+)");
    private static final Pattern SIMPLE = Pattern.compile("([+-]?)()([0-9]+)" + SPACE + "*/" + SPACE + "*([0-9]+)");
    private static final int SIGNIFICANT_DIGITS = 64;

    private final String unit;
    private final Map<BigInteger, Long> beyondRange = new HashMap<>();

    private HullVertexReader(String unit) {
        this.unit = unit;
    }

    static List<Vertex> read(List<?> raw, String unit) {
        HullVertexReader reader = new HullVertexReader(unit);
        List<Vertex> vertices = new ArrayList<>(raw.size());
        for (Object entry : raw) {
            Map<?, ?> vertex = subscriptable(entry);
            long[] coordinates = new long[AXES.size()];
            for (int axis = 0; axis < coordinates.length; axis++) {
                coordinates[axis] = reader.coordinate(member(vertex, AXES.get(axis)));
            }
            vertices.add(new Vertex(coordinates[0], coordinates[1], coordinates[2]));
        }
        return vertices;
    }

    /** {@code vertex["x"]} on a value that is not an object, refused with Python's own text. */
    private static Map<?, ?> subscriptable(Object entry) {
        if (entry instanceof Map<?, ?> vertex) {
            return vertex;
        }
        if (entry instanceof String) {
            throw new IllegalArgumentException("string indices must be integers, not 'str'");
        }
        if (entry instanceof List<?>) {
            throw new IllegalArgumentException("list indices must be integers or slices, not str");
        }
        throw new IllegalArgumentException("'" + typeName(entry) + "' object is not subscriptable");
    }

    private static String typeName(Object value) {
        if (value == null) {
            return "NoneType";
        }
        if (value instanceof Boolean) {
            return "bool";
        }
        return value instanceof BigDecimal || value instanceof Double ? "float" : "int";
    }

    private static Object member(Map<?, ?> object, String key) {
        if (!object.containsKey(key)) {
            throw new IllegalArgumentException("'" + key + "'");
        }
        return object.get(key);
    }

    private long coordinate(Object value) {
        refuseUnreadable(value);
        try {
            return Length.parse(value, unit).ticks();
        } catch (IllegalArgumentException error) {
            if (!OUT_OF_RANGE.equals(error.getMessage())) {
                throw error;
            }
            BigInteger ticks = Length.exactTicks(value, unit);
            Long standIn = beyondRange.get(ticks);
            if (standIn == null) {
                standIn = Long.MAX_VALUE - beyondRange.size();
                beyondRange.put(ticks, standIn);
            }
            return standIn;
        }
    }

    /**
     * What {@code Length.parse} refuses in words of its own here: an object's missing
     * {@code value} or non-string unit, an amount that is no number or text, and a zero
     * denominator. The unit is judged before the amount, as the reference judges it.
     */
    private void refuseUnreadable(Object value) {
        if (value instanceof Map<?, ?> measure) {
            Object amount = member(measure, "value");
            refuseUnknownUnit(measure.containsKey("unit") ? measure.get("unit") : unit);
            refuseUnreadableAmount(amount);
            return;
        }
        if (value instanceof String written) {
            Matcher withUnit = WITH_UNIT.matcher(Text.trim(written));
            refuseZeroDenominator(withUnit.matches() ? withUnit.group(1) : written);
            return;
        }
        if (value == null || value instanceof List<?>) {
            refuseUnreadableAmount(value);
        }
    }

    private static void refuseUnknownUnit(Object stated) {
        if (!(stated instanceof String code)) {
            throw new ObjectRefusal("invalid_unit", "unsupported length unit: " + PythonRepr.str(stated));
        }
        Length.multiplier(code);
    }

    private static void refuseUnreadableAmount(Object amount) {
        if (amount instanceof String text) {
            refuseZeroDenominator(text);
            return;
        }
        if (amount == null || amount instanceof List<?> || amount instanceof Map<?, ?>) {
            throw new ObjectRefusal("wrong_type", "invalid decimal or fraction: " + PythonRepr.str(amount));
        }
    }

    /** {@code Fraction(n, 0)} raises a division by zero whose text is the call itself. */
    private static void refuseZeroDenominator(String written) {
        String text = Text.trim(written).replace('\u00a0', ' ');
        Matcher fraction = MIXED.matcher(text);
        if (!fraction.matches()) {
            fraction = SIMPLE.matcher(text);
            if (!fraction.matches()) {
                return;
            }
        }
        if (digits(fraction.group(4)).signum() != 0) {
            return;
        }
        BigInteger numerator = digits(fraction.group(3));
        boolean negative = text.startsWith("-");
        throw new IllegalArgumentException("Fraction(" + (negative ? numerator.negate() : numerator) + ", 0)");
    }

    /** ASCII digits as the reference reads them: saturated past 64 significant digits. */
    private static BigInteger digits(String text) {
        String significant = text.replaceFirst("^0+", "");
        if (significant.length() > SIGNIFICANT_DIGITS) {
            return BigInteger.TEN.pow(SIGNIFICANT_DIGITS);
        }
        return significant.isEmpty() ? BigInteger.ZERO : new BigInteger(significant);
    }
}
