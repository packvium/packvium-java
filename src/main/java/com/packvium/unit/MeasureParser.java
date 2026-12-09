package com.packvium.unit;

import com.packvium.support.ObjectRefusal;
import com.packvium.support.JsonValue;
import com.packvium.support.Rational;
import com.packvium.support.RationalParser;
import com.packvium.support.Text;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Map;
import java.util.function.ToLongFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads a request measure -- an integer, a string with an optional unit, or {value, unit}. */
final class MeasureParser {
    private static final String OUT_OF_RANGE = "Scaled unit value exceeds integer range";
    private final Pattern withUnit;
    private final ToLongFunction<String> multiplier;
    private final String quantity;

    MeasureParser(Pattern withUnit, ToLongFunction<String> multiplier, String quantity) {
        this.withUnit = withUnit;
        this.multiplier = multiplier;
        this.quantity = quantity;
    }

    long ticks(Object value, String defaultUnit, Rounding rounding) {
        if (value instanceof Map<?, ?> object) {
            Object unit = object.get("unit");
            String stated = unit == null ? defaultUnit : text(unit);
            Object amount = object.get("value");
            if (amount instanceof Boolean) {
                multiplier.applyAsLong(stated);
                throw notAMeasure();
            }
            if (isFloat(amount)) {
                // The reference reads an object's value through the same rule as a bare number,
                // with the generic word: a fraction in binary floating point is refused.
                long unitMultiplier = multiplier.applyAsLong(stated);
                return signed(RationalParser.parse(integer(amount, "measure")), unitMultiplier, rounding);
            }
            return scaled(text(amount), stated, rounding);
        }
        if (value instanceof String written) {
            Matcher match = withUnit.matcher(Text.trim(written));
            if (match.matches()) {
                return scaled(Text.trim(match.group(1)), match.group(2), rounding);
            }
            return scaled(written, defaultUnit, rounding);
        }
        long unitMultiplier = multiplier.applyAsLong(defaultUnit);
        if (value instanceof Boolean) {
            throw notAMeasure();
        }
        return signed(RationalParser.parse(integer(value, quantity)), unitMultiplier, rounding);
    }

    /**
     * The tick count {@link #ticks} overflowed on, over unbounded integers. Only for a value
     * {@link #ticks} refused as out of range, which has already passed every other rule.
     * O(digits^2).
     */
    BigInteger exactTicks(Object value, String defaultUnit, Rounding rounding) {
        if (value instanceof Map<?, ?> object) {
            Object unit = object.get("unit");
            return exactAmount(object.get("value"), unit == null ? defaultUnit : text(unit), rounding);
        }
        if (value instanceof String written) {
            Matcher match = withUnit.matcher(Text.trim(written));
            if (match.matches()) {
                return exactText(Text.trim(match.group(1)), match.group(2), rounding);
            }
            return exactText(written, defaultUnit, rounding);
        }
        return exactAmount(value, defaultUnit, rounding);
    }

    private BigInteger exactAmount(Object amount, String unit, Rounding rounding) {
        BigInteger whole = JsonValue.wholeNumber(amount);
        if (whole != null) {
            return whole.multiply(BigInteger.valueOf(multiplier.applyAsLong(unit)));
        }
        return exactText(text(amount), unit, rounding);
    }

    private BigInteger exactText(String value, String unit, Rounding rounding) {
        return RationalParser.exactScaled(value, multiplier.applyAsLong(unit), rounding).magnitude();
    }

    /** A boolean is a number to some JSON readers, but never a measure anyone wrote. */
    private static ObjectRefusal notAMeasure() {
        return new ObjectRefusal("wrong_type", "a boolean is not a measure");
    }

    long scaled(String value, String unit, Rounding rounding) {
        long unitMultiplier = multiplier.applyAsLong(unit);
        try {
            return signed(RationalParser.parse(value), unitMultiplier, rounding);
        } catch (IllegalArgumentException error) {
            if (!OUT_OF_RANGE.equals(error.getMessage())) {
                throw error;
            }
            return exactly(value, unitMultiplier, rounding);
        }
    }

    /**
     * A written amount the 64-bit path overflowed on, read over unbounded integers: refused for its
     * sign first, then answered whenever its tick count fits a {@code long}.
     */
    private long exactly(String value, long unitMultiplier, Rounding rounding) {
        RationalParser.ExactTicks ticks = RationalParser.exactScaled(value, unitMultiplier, rounding);
        if (ticks.negative()) {
            throw negative();
        }
        if (ticks.magnitude().bitLength() >= Long.SIZE) {
            throw new IllegalArgumentException(OUT_OF_RANGE);
        }
        return ticks.magnitude().longValue();
    }

    /**
     * The sign is judged on the rounded tick count, as the reference judges it: a negative amount
     * that rounds to no tick reads as zero. A negative whole amount is refused before its tick
     * count is computed, so one past the 64-bit range is still named for its sign; a negative
     * fraction that overflows is re-read exactly by {@link #scaled}.
     */
    private long signed(Rational amount, long unitMultiplier, Rounding rounding) {
        if (amount.numerator() < 0 && amount.denominator() == 1) {
            throw negative();
        }
        long ticks = RationalParser.scaled(amount, unitMultiplier, rounding);
        if (ticks < 0) {
            throw negative();
        }
        return ticks;
    }

    private ObjectRefusal negative() {
        return new ObjectRefusal("negative_measure", quantity + " cannot be negative");
    }

    private static boolean isFloat(Object value) {
        return value instanceof BigDecimal || value instanceof Double || value instanceof Float;
    }

    private long integer(Object value, String word) {
        if (value instanceof Long whole) {
            return whole;
        }
        if (value instanceof Integer whole) {
            return whole;
        }
        if (value instanceof BigInteger big) {
            if (big.bitLength() < Long.SIZE) {
                return big.longValue();
            }
            if (big.signum() < 0) {
                throw new ObjectRefusal("negative_measure", quantity + " cannot be negative");
            }
            throw new IllegalArgumentException(OUT_OF_RANGE);
        }
        if (isFloat(value)) {
            // A fraction in binary floating point is not the decimal the caller wrote; an integral
            // float is exact, and JavaScript cannot send anything else for `100`.
            BigInteger whole = JsonValue.wholeNumber(value instanceof Float single ? single.doubleValue() : value);
            if (whole == null) {
                throw new ObjectRefusal("wrong_type",
                        "float " + word + " input is intentionally rejected; use a decimal string");
            }
            return integer(whole, word);
        }
        throw new IllegalArgumentException("Invalid " + quantity + ": " + value);
    }

    private static String text(Object value) {
        if (value == null) {
            return "";
        }
        return value.toString();
    }
}
