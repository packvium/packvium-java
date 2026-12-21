package com.packvium.support;

import com.packvium.unit.Length;
import com.packvium.unit.Weight;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Whether a decoded JSON value reads as a length or weight, judged the way {@code Length.parse}
 * and {@code Weight.parse} judge it in the Python engine.
 *
 * <p>The value is normalised first to what the parsers take -- an integer, a string, or an
 * object of {@code value} and an optional string {@code unit} -- so a refusal is always a verdict.
 * O(length of the value's text).
 */
public final class MeasureReading {
    /** The two quantities a request measures. */
    public enum Kind {
        LENGTH(BigInteger.valueOf(CanonicalJson.MAX_EXACT_MAGNITUDE)),
        WEIGHT(BigInteger.valueOf(Long.MAX_VALUE));

        /** The admission ceiling in ticks: a length every engine holds exactly, a weight a signed long. */
        private final BigInteger ceiling;

        Kind(BigInteger ceiling) {
            this.ceiling = ceiling;
        }

        Object parse(Object value, String unit) {
            return this == LENGTH ? Length.parse(value, unit) : Weight.parse(value, unit);
        }

        boolean knows(String unit) {
            try {
                return (this == LENGTH ? Length.multiplier(unit) : Weight.multiplier(unit)) > 0;
            } catch (IllegalArgumentException unknown) {
                return false;
            }
        }
    }

    /**
     * What reading a value as a measure gives. {@code TOO_LARGE} is a measure the reference reads
     * whose tick count is past a {@code long}, and so past either ceiling.
     */
    public enum Verdict {
        READABLE, NEGATIVE, UNREADABLE, TOO_LARGE
    }

    private static final String OUT_OF_RANGE = "exceeds integer range";

    private MeasureReading() {
    }

    public static Verdict verdict(Object value, Kind kind, String unit) {
        Optional<Object> normalised = normalised(value);
        if (normalised.isEmpty()) {
            return Verdict.UNREADABLE;
        }
        try {
            kind.parse(normalised.get(), unit);
        } catch (IllegalArgumentException | ArithmeticException error) {
            String message = error.getMessage();
            // The parser reads every amount whose ticks fit a long exactly, so an overflow is a
            // tick count past both ceilings.
            if (message != null && message.contains(OUT_OF_RANGE)) {
                return Verdict.TOO_LARGE;
            }
            return message != null && message.contains("cannot be negative") ? Verdict.NEGATIVE : Verdict.UNREADABLE;
        }
        return Verdict.READABLE;
    }

    /**
     * A JSON number past 2^53 - 1: a whole number to the caller, however the reader stored it,
     * and past the ceiling in ticks in every unit a bare number can carry.
     */
    public static boolean isWholeBeyondExact(Object value) {
        if (!(value instanceof Long || value instanceof BigInteger || value instanceof BigDecimal)) {
            return false;
        }
        BigInteger whole = JsonValue.wholeNumber(value);
        return whole != null && whole.abs().compareTo(Kind.LENGTH.ceiling) > 0;
    }

    /**
     * {@link #verdict} for a fixed placement's coordinate, where a whole JSON number past 2^53 - 1
     * is too large however the reader stored it.
     */
    public static Verdict coordinateVerdict(Object value, String unit) {
        if (isWholeBeyondExact(value)) {
            return JsonValue.wholeNumber(value).signum() < 0 ? Verdict.NEGATIVE : Verdict.TOO_LARGE;
        }
        return verdict(value, Kind.LENGTH, unit);
    }

    /**
     * The ticks of a coordinate {@link #coordinateVerdict} found readable or too large, at most
     * 2^53. Every container is at most 2^53 - 1 ticks on a side, so admission finds a coordinate
     * past that outside its container, as the reference does with its exact integers
     * (docs/ERRORS.md), and no sum of a position and a side overflows.
     */
    public static long coordinateTicks(Object value, String unit) {
        long beyond = CanonicalJson.MAX_EXACT_MAGNITUDE + 1;
        return coordinateVerdict(value, unit) == Verdict.TOO_LARGE
                ? beyond
                : Math.min(ticks(value, Kind.LENGTH, unit), beyond);
    }

    /** The admission ceiling of {@code kind}, in ticks. */
    public static BigInteger ceiling(Kind kind) {
        return kind.ceiling;
    }

    /**
     * The ticks of a value {@link #verdict} already found readable, for a rule that compares
     * measures.
     */
    public static long ticks(Object value, Kind kind, String unit) {
        Object parsed = kind.parse(normalised(value).orElseThrow(), unit);
        return parsed instanceof Length length ? length.ticks() : ((Weight) parsed).ticks();
    }

    public static boolean knowsUnit(Kind kind, String unit) {
        return kind.knows(unit);
    }

    /** What the parser can be handed, or empty when the Python engine could not read it either. */
    private static Optional<Object> normalised(Object value) {
        if (value instanceof Long || value instanceof String) {
            return Optional.of(value);
        }
        if (value instanceof BigInteger) {
            return Optional.of(value);
        }
        if (value instanceof BigDecimal) {
            // An integral float is the integer JavaScript sends for `100`; a fraction in binary
            // floating point is not the decimal the caller wrote. A negative whole one is read, so
            // it is refused for its sign whatever its magnitude, as the reference refuses it.
            BigInteger whole = JsonValue.wholeNumber(value);
            if (whole != null && whole.signum() < 0) {
                return Optional.of(whole);
            }
            return JsonValue.integer(value).map(Object.class::cast);
        }
        if (!(value instanceof Map<?, ?> object) || !object.containsKey("value")) {
            return Optional.empty();
        }
        Optional<Object> amount = amount(object.get("value"));
        if (amount.isEmpty()) {
            return Optional.empty();
        }
        Map<String, Object> measure = new LinkedHashMap<>();
        measure.put("value", amount.get());
        if (object.containsKey("unit")) {
            if (!(object.get("unit") instanceof String stated)) {
                return Optional.empty();
            }
            measure.put("unit", stated);
        }
        return Optional.of(measure);
    }

    /**
     * An object measure's {@code value}, which the Python engine reads as a number or its text: a
     * boolean is the integer it is in Python, and a float only when it is whole.
     */
    private static Optional<Object> amount(Object amount) {
        if (amount instanceof Long || amount instanceof String || amount instanceof BigInteger) {
            return Optional.of(amount);
        }
        // A boolean is a number to some JSON readers, but never a measure anyone wrote: unreadable.
        if (amount instanceof BigDecimal) {
            // A fraction in binary floating point is refused here as it is bare.
            return Optional.ofNullable(JsonValue.wholeNumber(amount));
        }
        return Optional.empty();
    }
}
