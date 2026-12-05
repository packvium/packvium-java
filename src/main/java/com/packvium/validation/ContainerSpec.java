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
 * @param sideGusset a gusseted bag's side gusset depth in ticks, which widens the width girth to
 *     {@code b + c <= W + G}; 0 for a flat bag and every rigid container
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

    /** The width a bag's girth is judged against: its flat width plus any side gusset. */
    BigInteger girthWidth() {
        return inner.get(1).add(sideGusset);
    }

    BigInteger volume() {
        return inner.get(0).multiply(inner.get(1)).multiply(inner.get(2));
    }

    /** The box a made-to-measure container was recomputed as: its size, outer size, price and tare. */
    ContainerSpec fabricated(List<BigInteger> box, List<BigInteger> outerBox, BigInteger cost, BigInteger tare) {
        return new ContainerSpec(id, box, outerBox, cost, maxPayload, maxItems, quantity, obstacles, tags, tagLimits,
                voidFillReserveRatio, tare, axles, maxStackDensity, rateTable, accessDirections, flatBag,
                sideGusset, reportsAchievedExtent, madeToMeasure, deck);
    }
}
