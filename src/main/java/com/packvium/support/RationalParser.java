package com.packvium.support;

import com.packvium.unit.Rounding;
import java.math.BigInteger;
import java.util.function.LongSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class RationalParser {
    private static final Pattern MIXED = Pattern.compile("^([+-]?\\d+)\\s+(\\d+)\\s*/\\s*(\\d+)$");
    private static final Pattern SIMPLE = Pattern.compile("^([+-]?\\d+)\\s*/\\s*(\\d+)$");
    private static final Pattern DECIMAL = Pattern.compile("^([+-]?)(\\d+)(?:\\.(\\d+))?$");
    private static final int MAX_FRACTIONAL_DIGITS = 18;
    private static final String OUT_OF_RANGE = "Scaled unit value exceeds integer range";
    private static final int SIGNIFICANT_DIGITS = 64;
    private static final BigInteger SATURATED = BigInteger.TEN.pow(SIGNIFICANT_DIGITS);
    /** The longest side of a fraction read exactly: what Python's {@code int} converts. */
    private static final int MAX_FRACTION_DIGITS = 4_300;
    /**
     * Sides whose lengths differ by more digits than this name a value past every maximum, or one
     * that rounds to no tick, in every unit: the largest multiplier has ten digits.
     */
    private static final int DECISIVE_DIGIT_GAP = 40;

    private RationalParser() {
    }

    /**
     * Split an integer, decimal, fraction ({@code 3/16}) or mixed fraction ({@code 12 3/8}).
     *
     * <p>The sign is taken from the written text, not from the numeric value of the whole
     * part, so {@code -0 1/2} is minus one half rather than plus one half.
     */
    public static Rational parse(String value) {
        String text = normalised(value);
        boolean negative = text.startsWith("-");
        Matcher mixed = MIXED.matcher(text);
        if (mixed.matches()) {
            long denominator = positiveDenominator(mixed.group(3));
            long magnitude = exact(() -> Math.addExact(
                    Math.multiplyExact(Math.abs(digits(mixed.group(1))), denominator), digits(mixed.group(2))));
            return new Rational(negative ? -magnitude : magnitude, denominator);
        }
        Matcher simple = SIMPLE.matcher(text);
        if (simple.matches()) {
            return new Rational(digits(simple.group(1)), positiveDenominator(simple.group(2)));
        }
        Matcher decimal = DECIMAL.matcher(text);
        if (!decimal.matches()) {
            throw new ObjectRefusal("wrong_type", "invalid decimal or fraction: " + text);
        }
        return decimal(negative, decimal.group(2), decimal.group(3));
    }

    /**
     * The ticks of a written amount whose digits or product pass a {@code long}, exactly:
     * {@link #parse} and {@link #scaled}'s grammar and rounding over unbounded integers, so a vast
     * fraction that names a small tick count reads as the reference reads it. Called only once the
     * 64-bit path has overflowed, so an ordinary measure never allocates. O(length of the text),
     * but for the sides of a fraction {@link #sides} reads exactly, which are bounded.
     */
    public static ExactTicks exactScaled(String value, long multiplier, Rounding rounding) {
        String text = normalised(value);
        boolean negative = text.startsWith("-");
        BigInteger numerator;
        BigInteger denominator;
        Matcher mixed = MIXED.matcher(text);
        Matcher simple = SIMPLE.matcher(text);
        Matcher decimal = DECIMAL.matcher(text);
        if (mixed.matches()) {
            BigInteger[] sides = sides(mixed.group(2), mixed.group(3));
            denominator = sides[1];
            numerator = significant(unsigned(mixed.group(1))).multiply(denominator).add(sides[0]);
        } else if (simple.matches()) {
            BigInteger[] sides = sides(unsigned(simple.group(1)), simple.group(2));
            denominator = sides[1];
            numerator = sides[0];
        } else if (decimal.matches()) {
            String fraction = decimal.group(3) == null ? "" : decimal.group(3);
            if (fraction.length() > MAX_FRACTIONAL_DIGITS) {
                throw new ObjectRefusal("wrong_type", "decimal has more fractional digits than a tick can distinguish");
            }
            denominator = BigInteger.TEN.pow(fraction.length());
            numerator = significant(decimal.group(2)).multiply(denominator)
                    .add(fraction.isEmpty() ? BigInteger.ZERO : new BigInteger(fraction));
        } else {
            throw new ObjectRefusal("wrong_type", "invalid decimal or fraction: " + text);
        }
        BigInteger magnitude = exactRound(numerator.multiply(BigInteger.valueOf(Math.abs(multiplier))), denominator,
                negative ? flipped(rounding) : rounding);
        return new ExactTicks(negative && magnitude.signum() != 0, magnitude);
    }

    /**
     * An exactly scaled amount: whether its rounded tick count is below zero, which {@code -0} and
     * a negative amount that rounds to no tick are not, and that count's magnitude.
     */
    public record ExactTicks(boolean negative, BigInteger magnitude) {
    }

    /**
     * The text with the six ASCII spaces trimmed, then a no-break space read as a space, in the
     * reference's order: U+00A0 may separate a mixed fraction's parts but is never padding.
     */
    private static String normalised(String value) {
        return Text.trim(value).replace('\u00a0', ' ');
    }

    /**
     * The numerator and denominator of a written fraction, whose quotient is the value's own: a
     * quotient of two numbers each capped by {@link #significant} is not the capped quotient.
     */
    private static BigInteger[] sides(String numerator, String denominator) {
        int top = numerator.length() - leadingZeros(numerator);
        int bottom = denominator.length() - leadingZeros(denominator);
        if (bottom == 0) {
            throw new IllegalArgumentException("Fraction denominator must be positive");
        }
        int longer = Math.max(top, bottom);
        if (top == 0 || longer <= SIGNIFICANT_DIGITS) {
            return new BigInteger[] {significant(numerator), significant(denominator)};
        }
        if (Math.abs(top - bottom) > DECISIVE_DIGIT_GAP) {
            return top > bottom
                    ? new BigInteger[] {SATURATED, BigInteger.ONE}
                    : new BigInteger[] {BigInteger.ONE, SATURATED};
        }
        if (longer > MAX_FRACTION_DIGITS) {
            throw new ObjectRefusal("wrong_type",
                    "a fraction has more than " + MAX_FRACTION_DIGITS + " digits on a side");
        }
        return new BigInteger[] {new BigInteger(numerator), new BigInteger(denominator)};
    }

    private static int leadingZeros(String digits) {
        int zeros = 0;
        while (zeros < digits.length() && digits.charAt(zeros) == '0') {
            zeros++;
        }
        return zeros;
    }

    /**
     * A run of ASCII digits as an integer, saturated at 10^64 past 64 significant digits, as the
     * reference reads it: such a number is far past every admitted maximum, and reading all of it
     * would cost time quadratic in its length. Leading zeros are not significant. O(length).
     */
    private static BigInteger significant(String digits) {
        int first = Math.min(leadingZeros(digits), digits.length() - 1);
        if (digits.length() - first > SIGNIFICANT_DIGITS) {
            return SATURATED;
        }
        return new BigInteger(digits.substring(first));
    }

    private static String unsigned(String signed) {
        return signed.startsWith("+") || signed.startsWith("-") ? signed.substring(1) : signed;
    }

    /** Floor and ceiling swap when a magnitude is rounded for a negative value. */
    private static Rounding flipped(Rounding rounding) {
        return switch (rounding) {
            case FLOOR -> Rounding.CEIL;
            case CEIL -> Rounding.FLOOR;
            case NEAREST -> Rounding.NEAREST;
        };
    }

    /** A non-negative quotient rounded as {@link #round} rounds it, ties to even. */
    private static BigInteger exactRound(BigInteger numerator, BigInteger denominator, Rounding rounding) {
        BigInteger[] division = numerator.divideAndRemainder(denominator);
        BigInteger quotient = division[0];
        if (division[1].signum() == 0 || rounding == Rounding.FLOOR) {
            return quotient;
        }
        if (rounding == Rounding.CEIL) {
            return quotient.add(BigInteger.ONE);
        }
        int half = division[1].shiftLeft(1).compareTo(denominator);
        return half > 0 || (half == 0 && quotient.testBit(0)) ? quotient.add(BigInteger.ONE) : quotient;
    }

    public static Rational parse(long value) {
        return new Rational(value, 1);
    }

    public static long scaled(String value, long multiplier, Rounding rounding) {
        return scaled(parse(value), multiplier, rounding);
    }

    public static long scaled(long value, long multiplier, Rounding rounding) {
        return scaled(parse(value), multiplier, rounding);
    }

    public static long scaled(Rational value, long multiplier, Rounding rounding) {
        long numerator = value.numerator();
        long denominator = value.denominator();
        // Cancel the denominator against the multiplier before multiplying. A value like
        // "1.123456789012345678" mm would otherwise overflow on n * 16000 even though the
        // exact result is a small integer number of ticks.
        long common = gcd(denominator, Math.abs(multiplier));
        long reducedMultiplier = multiplier / common;
        long scaledNumerator = exact(() -> Math.multiplyExact(numerator, reducedMultiplier));
        // Long.MIN_VALUE has no magnitude in a long, so rounding it is refused like any overflow.
        return exact(() -> round(scaledNumerator, denominator / common, rounding));
    }

    /**
     * Render {@code ticks / divisor} rounded to {@code places} digits, ties to even.
     *
     * <p>Long division on digits rather than a floating division: the serialized value is
     * part of the wire contract, and a double cannot carry a tick count beyond 2^53.
     */
    public static String decimalString(long ticks, long divisor, int places) {
        String sign = ticks < 0 ? "-" : "";
        long magnitude = Math.absExact(ticks);
        long whole = magnitude / divisor;
        long remainder = magnitude % divisor;
        char[] fraction = new char[places];
        for (int index = 0; index < places; index++) {
            remainder *= 10;
            fraction[index] = (char) ('0' + remainder / divisor);
            remainder %= divisor;
        }
        long lastDigit = places > 0 ? fraction[places - 1] - '0' : whole;
        boolean roundUp = remainder * 2 > divisor || (remainder * 2 == divisor && lastDigit % 2 == 1);
        if (roundUp) {
            whole = increment(whole, fraction);
        }
        String digits = stripTrailingZeros(new String(fraction));
        String text = digits.isEmpty() ? Long.toString(whole) : whole + "." + digits;
        return text.equals("0") ? "0" : sign + text;
    }

    private static Rational decimal(boolean negative, String whole, String fraction) {
        if (fraction == null) {
            long value = digits(whole);
            return new Rational(negative ? -value : value, 1);
        }
        if (fraction.length() > MAX_FRACTIONAL_DIGITS) {
            throw new ObjectRefusal("wrong_type", "decimal has more fractional digits than a tick can distinguish");
        }
        long denominator = pow10(fraction.length());
        long numerator = exact(() -> Math.addExact(Math.multiplyExact(digits(whole), denominator), digits(fraction)));
        return new Rational(negative ? -numerator : numerator, denominator);
    }

    /** Adds one unit at the last fractional digit, carrying into the whole part as needed. */
    private static long increment(long whole, char[] fraction) {
        for (int index = fraction.length - 1; index >= 0; index--) {
            if (fraction[index] != '9') {
                fraction[index]++;
                return whole;
            }
            fraction[index] = '0';
        }
        return whole + 1;
    }

    private static long round(long numerator, long denominator, Rounding rounding) {
        long sign = numerator < 0 ? -1 : 1;
        long magnitude = Math.absExact(numerator);
        long quotient = magnitude / denominator;
        long remainder = magnitude % denominator;
        if (remainder == 0) {
            return sign * quotient;
        }
        return switch (rounding) {
            case FLOOR -> sign < 0 ? -(quotient + 1) : quotient;
            case CEIL -> sign < 0 ? -quotient : quotient + 1;
            case NEAREST -> sign * nearest(quotient, remainder, denominator);
        };
    }

    private static long nearest(long quotient, long remainder, long denominator) {
        // remainder < denominator, so doubling cannot overflow once compared as a difference.
        long rest = denominator - remainder;
        if (remainder < rest) {
            return quotient;
        }
        if (remainder > rest) {
            return quotient + 1;
        }
        return quotient % 2 == 0 ? quotient : quotient + 1;
    }

    private static String stripTrailingZeros(String digits) {
        int end = digits.length();
        while (end > 0 && digits.charAt(end - 1) == '0') {
            end--;
        }
        return digits.substring(0, end);
    }

    private static long positiveDenominator(String text) {
        long denominator = digits(text);
        if (denominator <= 0) {
            throw new IllegalArgumentException("Fraction denominator must be positive");
        }
        return denominator;
    }

    private static long digits(String text) {
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException overflow) {
            throw new IllegalArgumentException(OUT_OF_RANGE, overflow);
        }
    }

    private static long pow10(int exponent) {
        long value = 1;
        for (int index = 0; index < exponent; index++) {
            value *= 10;
        }
        return value;
    }

    private static long gcd(long left, long right) {
        while (right != 0) {
            long next = left % right;
            left = right;
            right = next;
        }
        return Math.max(1, left);
    }

    private static long exact(LongSupplier computation) {
        try {
            return computation.getAsLong();
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException(OUT_OF_RANGE, overflow);
        }
    }
}
