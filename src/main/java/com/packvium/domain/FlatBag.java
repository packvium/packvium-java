package com.packvium.domain;

import java.util.List;

/**
 * The flat-bag girth rule.
 *
 * <p>A {@code flat_bag} container is two sheets of usable flat size L x W filled to at most
 * thickness H, its inner dimensions. With a, b and c the largest envelope x2, y2 and z2 over its
 * placements, measured from the container origin, a packing is admitted only when the ordinary
 * boundary holds and {@code a + c <= L} and {@code b + c <= W}. Integer additions and comparisons, so every
 * check here is O(1). The extents only grow as boxes are added, so a verdict reached for a
 * candidate never flips when more items follow.
 *
 * <p>A {@code gusseted_bag} has side gussets of depth G folded into each long edge: the tube round
 * the package's y-z section is 2(W + G) long instead of 2W, so the width sum becomes
 * {@code b + c <= W + G}. The length sum is unchanged, and G = 0 is the flat bag. Every method here
 * takes the gusset depth in ticks, 0 for a flat bag.
 */
public final class FlatBag {
    public static final String KIND = "flat_bag";
    public static final String GUSSETED_BAG = "gusseted_bag";
    public static final List<String> KINDS = List.of(KIND, GUSSETED_BAG);

    private FlatBag() {
    }

    /** Whether a package of extents (a, b, c) passes both girth sums; the frame is the caller's. */
    public static boolean girthAdmits(Dimensions inner, long a, long b, long c, long gusset) {
        return a + c <= inner.length().ticks() && b + c <= inner.width().ticks() + gusset;
    }

    /** Whether one box of these dimensions, alone at the origin, fits a bag. */
    public static boolean fitsAlone(Dimensions inner, Dimensions box, long gusset) {
        return box.fitsInside(inner)
                && girthAdmits(inner, box.length().ticks(), box.width().ticks(), box.height().ticks(), gusset);
    }

    /** The largest envelope x2, y2 and z2 over the placements, all zero for none. O(p). */
    public static Sides extentOf(List<Placement> placements) {
        long a = 0;
        long b = 0;
        long c = 0;
        for (Placement placement : placements) {
            AxisAlignedBox envelope = placement.envelopeBox();
            a = Math.max(a, envelope.x2());
            b = Math.max(b, envelope.y2());
            c = Math.max(c, envelope.z2());
        }
        return new Sides(a, b, c);
    }
}
