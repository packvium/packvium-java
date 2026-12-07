package com.packvium.validation;

import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A container type as the request declares it, read independently of the engine's own model.
 *
 * @param id the request's id value, printed as the reference prints it
 * @param tagLimits each limit by tag, sorted by tag, the order the reference walks them in
 * @param axles each axle's position and load limit (null when it has none), or null
 * @param rateTable the request's rate card, kept raw: the landed cost is re-derived from it
 * @param accessDirections the walls this container may be unloaded through, in canonical order
 * @param sideGusset a gusseted bag's side gusset depth {@code G} in ticks, which widens the width
 *     girth; 0 for a flat bag and every rigid container
 * @param bottomGusset a gusseted bag's bottom gusset depth {@code K} in ticks, which lengthens the
 *     length girth; 0 where none is declared
 * @param standing whether a bag stands on its bottom gusset, {@code inner} then being the
 *     {@code W x H x L} frame it is packed in
 * @param deck the weight-bearing deck inside a pallet's solving frame, which {@code inner} then
 *     is; null for every other container
 */
record ContainerSpec(
        Object id,
        List<BigInteger> inner,
        List<BigInteger> outer,
        BigInteger costMinor,
        BigInteger maxPayload,
        BigInteger maxItems,
        BigInteger quantity,
        List<Cuboid> obstacles,
        Set<String> tags,
        List<Map.Entry<String, BigInteger>> tagLimits,
        Ratio voidFillReserveRatio,
        BigInteger tareWeight,
        List<BigInteger[]> axles,
        BigInteger maxStackDensity,
        Object rateTable,
        List<String> accessDirections,
        boolean flatBag,
        BigInteger sideGusset,
        BigInteger bottomGusset,
        boolean standing,
        boolean reportsAchievedExtent,
        MachineSpec madeToMeasure,
        Deck deck) {

    /** A pallet's deck, {@code (x, y)} its corner inside the solving frame. */
    record Deck(BigInteger x, BigInteger y, BigInteger length, BigInteger width) {
        BigInteger x2() {
            return x.add(length);
        }

        BigInteger y2() {
            return y.add(width);
        }
    }

    /**
     * How a bag's package of extents {@code (a, b, c)} breaks a loop of film, or null.
     *
     * <p>Lying flat on an {@code L x W} bag: {@code 2(a + c)} at most {@code 2L + K} and
     * {@code b + c} at most {@code W + G}. Standing in its {@code W x H x L} frame:
     * {@code 2(b + c)} at most {@code 2L + K} and {@code a + b} at most {@code W + G}.
     */
    String girthBreach(BigInteger a, BigInteger b, BigInteger c) {
        BigInteger length = standing ? inner.get(2) : inner.get(0);
        BigInteger width = standing ? inner.get(0) : inner.get(1);
        BigInteger along = standing ? b.add(c) : a.add(c);
        BigInteger across = standing ? a.add(b) : b.add(c);
        if (along.multiply(Exact.TWO).compareTo(length.multiply(Exact.TWO).add(bottomGusset)) <= 0
                && across.compareTo(width.add(sideGusset)) <= 0) {
            return null;
        }
        String sums = standing
                ? "b + c = " + along + ", a + b = " + across + ", standing, length " + length + ", width " + width
                : "a + c = " + along + ", b + c = " + across + ", flat size " + length + " x " + width;
        return sums + (sideGusset.signum() != 0 ? ", side gusset " + sideGusset : "")
                + (bottomGusset.signum() != 0 ? ", bottom gusset " + bottomGusset : "");
    }

    BigInteger volume() {
        return inner.get(0).multiply(inner.get(1)).multiply(inner.get(2));
    }

    /** The box a made-to-measure container was recomputed as: its size, outer size, price and tare. */
    ContainerSpec fabricated(List<BigInteger> box, List<BigInteger> outerBox, BigInteger cost, BigInteger tare) {
        return new ContainerSpec(id, box, outerBox, cost, maxPayload, maxItems, quantity, obstacles, tags, tagLimits,
                voidFillReserveRatio, tare, axles, maxStackDensity, rateTable, accessDirections, flatBag,
                sideGusset, bottomGusset, standing, reportsAchievedExtent, madeToMeasure, deck);
    }
}
