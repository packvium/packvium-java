package com.packvium.constraint;

import com.packvium.domain.AxisAlignedBox;
import java.math.BigInteger;

/**
 * One direct support: the index of the box below and the contact area in square ticks.
 *
 * <p>{@code area} is exact whenever the area fits a {@code long}; past that it reads
 * {@link Long#MAX_VALUE} and {@code wideArea} holds the exact value, which
 * {@link #exactArea()} returns either way. Two sides each up to 2^53 - 1 ticks enclose an area
 * no {@code long} holds.
 */
public record ContactEdge(int index, long area, BigInteger wideArea) {

    public ContactEdge(int index, long area) {
        this(index, area, null);
    }

    /** The edge from {@code lower} to the box resting on it, with their overlap's exact area. */
    public static ContactEdge between(int index, AxisAlignedBox lower, AxisAlignedBox upper) {
        BigInteger wide = lower.wideOverlapAreaXY(upper);
        return wide == null ? new ContactEdge(index, lower.overlapAreaXY(upper)) : new ContactEdge(index, Long.MAX_VALUE, wide);
    }

    public boolean wide() {
        return wideArea != null;
    }

    public BigInteger exactArea() {
        return wideArea != null ? wideArea : BigInteger.valueOf(area);
    }
}
