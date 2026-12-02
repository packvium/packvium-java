package com.packvium.support;

import java.math.BigInteger;

/**
 * The products of two lengths the engine forms, exact past a {@code long}.
 *
 * <p>Every length up to 2^53 - 1 ticks is a valid request, and two of them multiply to a value
 * the reference engines still hold exactly. Each helper takes the native product whenever it is
 * one, so an ordinary request pays one {@link Math#multiplyHigh} per product and allocates
 * nothing; only a product past 63 bits becomes a {@link BigInteger}.
 */
public final class ExactInteger {
    private static final int DOUBLE_PRECISION = 53;

    private ExactInteger() {
    }

    /** Whether {@code a * b}, both non-negative, fits a non-negative {@code long}. O(1). */
    public static boolean productFits(long a, long b) {
        return Math.multiplyHigh(a, b) == 0 && a * b >= 0;
    }

    /** {@code a * b} exactly. */
    public static BigInteger product(long a, long b) {
        return BigInteger.valueOf(a).multiply(BigInteger.valueOf(b));
    }

    /**
     * The sign of {@code a * b - c * d}, exactly, for any four {@code long}s. The two products are
     * compared as 128-bit integers, so nothing is allocated. O(1).
     */
    public static int compareProducts(long a, long b, long c, long d) {
        long leftHigh = Math.multiplyHigh(a, b);
        long rightHigh = Math.multiplyHigh(c, d);
        if (leftHigh != rightHigh) {
            return leftHigh < rightHigh ? -1 : 1;
        }
        return Long.compareUnsigned(a * b, c * d);
    }

    /**
     * {@code numerator / denominator} as the double nearest to the exact quotient, ties to even:
     * what Python's {@code int / int} returns. A plain double division is that only when both
     * operands are exact doubles. O(1) for those, O(digits) otherwise.
     */
    public static double quotient(long numerator, long denominator) {
        if (Math.abs(numerator) <= 1L << DOUBLE_PRECISION && Math.abs(denominator) <= 1L << DOUBLE_PRECISION) {
            return (double) numerator / (double) denominator;
        }
        return quotient(BigInteger.valueOf(numerator), BigInteger.valueOf(denominator));
    }

    /**
     * The correctly rounded quotient of two non-negative integers, {@code denominator} positive.
     * The integer quotient is taken with at least 55 significant bits and a sticky bit for any
     * remainder, so {@link BigInteger#doubleValue}'s single rounding is the exact one.
     */
    public static double quotient(BigInteger numerator, BigInteger denominator) {
        if (numerator.signum() == 0) {
            return 0.0;
        }
        int shift = Math.max(0, DOUBLE_PRECISION + 2 - (numerator.bitLength() - denominator.bitLength()));
        BigInteger[] division = numerator.shiftLeft(shift).divideAndRemainder(denominator);
        BigInteger scaled = division[0];
        if (division[1].signum() != 0) {
            scaled = scaled.shiftLeft(1).setBit(0);
            shift++;
        }
        return Math.scalb(scaled.doubleValue(), -shift);
    }
}
