package com.packvium.algorithm;

import java.math.BigInteger;
import java.util.List;
import java.util.OptionalLong;

/**
 * What a carrier can bill one container of a type, at the least.
 *
 * <p>{@code tare} and {@code dimensional} are weight ticks: an opened container is billed
 * {@code max(tare + payload, dimensional)}, so {@code max(tare, dimensional)} is its floor whatever
 * it carries. {@code brackets} is its rate table, each charge already floored at the minimum and
 * surcharged, or empty where the objective prices nothing.
 *
 * @param tare the container's own weight in ticks
 * @param dimensional its dimensional weight in ticks, 0 for a bag
 * @param brackets its rate table, lightest bracket first
 */
public record Billing(BigInteger tare, BigInteger dimensional, List<Bracket> brackets) {

    public Billing {
        brackets = List.copyOf(brackets);
    }

    /** The least weight an opened container of this type is billed. */
    public BigInteger floor() {
        return tare.max(dimensional);
    }

    /**
     * One rate-table bracket: the heaviest weight it prices, in ticks, and its charge in minor
     * units, empty where the table prices nothing there.
     *
     * @param bound the bracket's upper bound in weight ticks
     * @param charge the charge at that bound
     */
    public record Bracket(BigInteger bound, OptionalLong charge) {
    }
}
