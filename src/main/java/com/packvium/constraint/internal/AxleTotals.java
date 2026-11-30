package com.packvium.constraint.internal;

import com.packvium.constraint.AxleLoad;
import com.packvium.constraint.LoadUnit;
import com.packvium.constraint.Violation;
import com.packvium.domain.Axle;
import com.packvium.domain.AxisAlignedBox;
import com.packvium.domain.AxlePair;
import com.packvium.domain.Placement;
import java.math.BigInteger;
import java.util.List;
import java.util.Optional;

/**
 * The exact sums behind the two-axle check: gross weight and doubled longitudinal moment, and the
 * verdict they give.
 *
 * <p>Kept apart from {@link AxleLoad} so the axle constraint can sum a placed scene once per search
 * state and add each candidate with O(1) arithmetic, without the public {@code AxleLoad} growing a
 * method for it. Every sum is a {@link BigInteger}: weight ticks times length ticks routinely
 * exceed a long.
 *
 * @param weight tare plus every load, in weight ticks
 * @param doubledWeightedX the sum of each weight times twice its centre's x, tare included
 */
public record AxleTotals(BigInteger weight, BigInteger doubledWeightedX) {
    private static final BigInteger TWO = BigInteger.valueOf(2);

    /** Tare plus every placement, each at its envelope's centre. O(m). */
    public static AxleTotals ofPlacements(List<Placement> placements, long tareWeightTicks, long tareDoubledCenterX) {
        AxleTotals totals = tare(tareWeightTicks, tareDoubledCenterX);
        for (Placement placement : placements) {
            totals = totals.plus(placement.envelopeBox(), placement.instance().weight().ticks());
        }
        return totals;
    }

    /** Tare plus every unit, each at its own box's centre. O(m). */
    public static AxleTotals ofUnits(List<LoadUnit> units, long tareWeightTicks, long tareDoubledCenterX) {
        AxleTotals totals = tare(tareWeightTicks, tareDoubledCenterX);
        for (LoadUnit unit : units) {
            totals = totals.plus(unit.box(), unit.weightTicks());
        }
        return totals;
    }

    private static AxleTotals tare(long tareWeightTicks, long tareDoubledCenterX) {
        return new AxleTotals(BigInteger.valueOf(tareWeightTicks),
                BigInteger.valueOf(tareWeightTicks).multiply(BigInteger.valueOf(tareDoubledCenterX)));
    }

    /** These totals with one more box of {@code weightTicks} at its centre. O(1). */
    public AxleTotals plus(AxisAlignedBox box, long weightTicks) {
        long doubledCenterX = Math.addExact(Math.multiplyExact(2, box.origin().x()), box.dimensions().length().ticks());
        BigInteger weightOfBox = BigInteger.valueOf(weightTicks);
        return new AxleTotals(weight.add(weightOfBox),
                doubledWeightedX.add(weightOfBox.multiply(BigInteger.valueOf(doubledCenterX))));
    }

    /** What each axle carries, as numerators over one shared denominator; numerators may be negative. */
    public AxleLoad.Reactions reactions(AxlePair axles) {
        BigInteger frontX = BigInteger.valueOf(axles.front().position().ticks());
        BigInteger rearX = BigInteger.valueOf(axles.rear().position().ticks());
        BigInteger twoTotal = TWO.multiply(weight);
        return new AxleLoad.Reactions(TWO.multiply(rearX.subtract(frontX)),
                twoTotal.multiply(rearX).subtract(doubledWeightedX), doubledWeightedX.subtract(twoTotal.multiply(frontX)));
    }

    /** The first axle over its own limit, front before rear. */
    public Optional<Violation> exceeded(AxlePair axles) {
        AxleLoad.Reactions reaction = reactions(axles);
        if (overLimit(axles.front(), reaction.frontNumerator(), reaction.denominator())) {
            return Optional.of(new Violation("axle_overloaded", "front"));
        }
        if (overLimit(axles.rear(), reaction.rearNumerator(), reaction.denominator())) {
            return Optional.of(new Violation("axle_overloaded", "rear"));
        }
        return Optional.empty();
    }

    private static boolean overLimit(Axle axle, BigInteger numerator, BigInteger denominator) {
        if (axle.maxLoad().isEmpty() || numerator.signum() < 0) {
            return false;
        }
        return numerator.compareTo(BigInteger.valueOf(axle.maxLoad().get().ticks()).multiply(denominator)) > 0;
    }
}
