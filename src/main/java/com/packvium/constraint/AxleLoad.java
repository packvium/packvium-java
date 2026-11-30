package com.packvium.constraint;

import com.packvium.constraint.internal.AxleTotals;
import com.packvium.domain.AxlePair;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Two-axle weight distribution.
 *
 * <p>Two-point beam statics: taking moments about each axle in turn gives an exact fraction for
 * what the other axle carries, with no assumption weaker than "the container behaves like a
 * rigid beam resting on exactly two supports". Exact throughout: weight ticks times length
 * ticks routinely exceeds a long for a heavy, metre-scale load. Both loads are compared to
 * their limits by cross-multiplying the same exact fraction, never rounded to an intermediate
 * axle load. O(n) in the units.
 */
public final class AxleLoad {
    private static final BigInteger TWO = BigInteger.valueOf(2);
    private static final BigInteger LONG_MAX = BigInteger.valueOf(Long.MAX_VALUE);
    private static final BigInteger LONG_MIN = BigInteger.valueOf(Long.MIN_VALUE);

    private AxleLoad() {
    }

    /** Front and rear reactions, each {@code numerator / denominator}; numerators may be negative. */
    public record Reactions(BigInteger denominator, BigInteger frontNumerator, BigInteger rearNumerator) {
    }

    public static Reactions reactions(AxlePair axles, List<LoadUnit> units) {
        return reactions(axles, units, 0, 0);
    }

    /**
     * Takes LoadUnits rather than Placements -- a placement-time candidate does not have one yet.
     * A unit's box is its envelope, whose centre coincides with the physical item's because
     * clearance pads both sides of every axis equally.
     */
    public static Reactions reactions(AxlePair axles, List<LoadUnit> units, long tareWeightTicks,
            long tareDoubledCenterX) {
        return AxleTotals.ofUnits(units, tareWeightTicks, tareDoubledCenterX).reactions(axles);
    }

    public static Optional<Violation> exceeded(AxlePair axles, List<LoadUnit> units) {
        return exceeded(axles, units, 0, 0);
    }

    public static Optional<Violation> exceeded(AxlePair axles, List<LoadUnit> units, long tareWeightTicks,
            long tareDoubledCenterX) {
        return AxleTotals.ofUnits(units, tareWeightTicks, tareDoubledCenterX).exceeded(axles);
    }

    /**
     * The tightest x-origins that seat this item exactly on either axle's limit.
     *
     * <p>Candidate generation only proposes positions flush against a wall or another box's
     * corner, which is incomplete once axle limits are in play: sometimes the only feasible
     * spot floats away from every wall, specifically to keep this item's own moment from
     * tipping one axle over its limit. Solving the boundary equation of {@link #reactions} for
     * this item's centre turns the two limits into two extra x-origins worth trying. Both are
     * biased toward the safe side of their own limit, and the caller runs every candidate
     * through the same collision and constraint checks regardless.
     */
    public static List<Long> axleBalancedOrigins(AxlePair axles, List<LoadUnit> otherUnits, long tareWeightTicks,
            long tareDoubledCenterX, long itemWeightTicks, long itemLengthTicks) {
        if (itemWeightTicks <= 0) {
            return List.of();
        }
        BigInteger frontX = big(axles.front().position().ticks());
        BigInteger rearX = big(axles.rear().position().ticks());
        BigInteger denominator = TWO.multiply(rearX.subtract(frontX));
        AxleTotals others = AxleTotals.ofUnits(otherUnits, tareWeightTicks, tareDoubledCenterX);
        BigInteger otherDoubledX = others.doubledWeightedX();
        BigInteger twoTotal = TWO.multiply(others.weight().add(big(itemWeightTicks)));
        BigInteger itemWeight = big(itemWeightTicks);
        BigInteger itemLength = big(itemLengthTicks);
        List<Long> origins = new ArrayList<>(2);
        if (axles.front().maxLoad().isPresent()) {
            // Smallest doubled centre for which front_numerator <= front limit * denominator.
            BigInteger required = twoTotal.multiply(rearX)
                    .subtract(big(axles.front().maxLoad().get().ticks()).multiply(denominator))
                    .subtract(otherDoubledX);
            BigInteger doubledCentre = ceilDiv(required, itemWeight); // never understate what front needs
            origins.add(saturatingLong(ceilDiv(doubledCentre.subtract(itemLength), TWO))); // stay on the safe side
        }
        if (axles.rear().maxLoad().isPresent()) {
            // Largest doubled centre for which rear_numerator <= rear limit * denominator.
            BigInteger allowed = big(axles.rear().maxLoad().get().ticks()).multiply(denominator)
                    .add(twoTotal.multiply(frontX))
                    .subtract(otherDoubledX);
            BigInteger doubledCentre = floorDiv(allowed, itemWeight); // never overstate what rear allows
            origins.add(saturatingLong(floorDiv(doubledCentre.subtract(itemLength), TWO))); // stay on the safe side
        }
        return List.copyOf(origins);
    }

    /**
     * Whether one item, alone in an empty container, has an x-origin that overloads neither axle.
     * Each limit is linear in the item's doubled centre, so the feasible origins form
     * one interval whose two ends {@link #axleBalancedOrigins} gives exactly. O(1). A statement
     * about an empty container, not a proof: a counterweight behind the rear axle can relieve the
     * front one.
     */
    public static boolean admitsAlone(AxlePair axles, long tareWeightTicks, long innerLengthTicks,
            long itemWeightTicks, long envelopeLengthTicks) {
        long lastOrigin = innerLengthTicks - envelopeLengthTicks;
        if (lastOrigin < 0) {
            return false;
        }
        if (itemWeightTicks <= 0) {
            return exceeded(axles, List.of(), tareWeightTicks, innerLengthTicks).isEmpty();
        }
        List<Long> origins = axleBalancedOrigins(axles, List.of(), tareWeightTicks, innerLengthTicks,
                itemWeightTicks, envelopeLengthTicks);
        long lowest = axles.front().maxLoad().isPresent() ? origins.get(0) : 0;
        long highest = axles.rear().maxLoad().isPresent() ? origins.get(origins.size() - 1) : lastOrigin;
        return Math.max(0, lowest) <= Math.min(lastOrigin, highest);
    }

    /** Floor division by a strictly positive denominator. */
    private static BigInteger floorDiv(BigInteger numerator, BigInteger denominator) {
        BigInteger[] quotientAndRemainder = numerator.divideAndRemainder(denominator);
        return numerator.signum() < 0 && quotientAndRemainder[1].signum() != 0
                ? quotientAndRemainder[0].subtract(BigInteger.ONE)
                : quotientAndRemainder[0];
    }

    private static BigInteger ceilDiv(BigInteger numerator, BigInteger denominator) {
        return floorDiv(numerator.negate(), denominator).negate();
    }

    /** PHP's {@code (int)} of an integer string clamps rather than wraps. */
    private static long saturatingLong(BigInteger value) {
        return value.max(LONG_MIN).min(LONG_MAX).longValue();
    }

    private static BigInteger big(long value) {
        return BigInteger.valueOf(value);
    }
}
