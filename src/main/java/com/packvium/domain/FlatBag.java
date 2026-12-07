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
 * {@code b + c <= W + G}, and G = 0 is the flat bag. Every method here takes the gusset depths in
 * ticks, 0 where none is declared.
 *
 * <p>A bottom gusset is one panel of depth K folded into the closed end: the loop along the bag
 * runs front, bottom, back, {@code 2L + K}, so the length sum becomes {@code 2(a + c) <= 2L + K},
 * doubled to stay in integers. A gusseted bag with a bottom gusset may stand on it
 * ({@code orientation: standing}): the solving frame is then W x H x L, the floor is the opened
 * bottom, and the same two loops go round other axes -- {@code a + b <= W + G} across,
 * {@code 2(b + c) <= 2L + K} along. {@link Girth} holds the two loops for either frame.
 */
public final class FlatBag {
    public static final String KIND = "flat_bag";
    public static final String GUSSETED_BAG = "gusseted_bag";
    public static final List<String> KINDS = List.of(KIND, GUSSETED_BAG);
    public static final String FLAT = "flat";
    public static final String STANDING = "standing";
    public static final List<String> ORIENTATIONS = List.of(FLAT, STANDING);
    /** The keys a gusseted bag's boundary may carry. */
    public static final List<String> GUSSETED_BAG_FIELDS = List.of("bottom_gusset_depth", "kind", "orientation",
            "side_gusset_depth");

    private FlatBag() {
    }

    /**
     * Whether a package of extents (a, b, c) passes both girth sums of a bag lying flat in
     * {@code inner} with a side gusset; the frame is the caller's.
     */
    public static boolean girthAdmits(Dimensions inner, long a, long b, long c, long gusset) {
        return girthAdmits(inner, a, b, c, gusset, 0);
    }

    /** As {@link #girthAdmits(Dimensions, long, long, long, long)}, with a bottom gusset too. */
    public static boolean girthAdmits(Dimensions inner, long a, long b, long c, long gusset, long bottomGusset) {
        return girthFor(inner.length().ticks(), inner.width().ticks(), gusset, bottomGusset, false)
                .admits(new Sides(a, b, c));
    }

    /**
     * The loops of a bag declared {@code length x width} with the two gusset depths, 0 where none
     * is declared, in its flat or standing frame. O(1).
     */
    public static Girth girthFor(long length, long width, long sideGusset, long bottomGusset, boolean standing) {
        if (standing) {
            return new Girth(1, 2, 2 * length + bottomGusset, 0, 1, width + sideGusset);
        }
        return new Girth(0, 2, 2 * length + bottomGusset, 1, 2, width + sideGusset);
    }

    /** The W x H x L frame a bag declared L x W x H stands in. */
    public static Dimensions standingDimensions(Dimensions declared) {
        return new Dimensions(declared.width(), declared.height(), declared.length());
    }

    /** Whether one box of these dimensions, alone at the origin, fits a flat-lying bag. */
    public static boolean fitsAlone(Dimensions inner, Dimensions box, long gusset) {
        return fitsAlone(inner, box, girthFor(inner.length().ticks(), inner.width().ticks(), gusset, 0, false));
    }

    /** Whether one box of these dimensions, alone at the origin of the frame {@code inner}, fits a bag. */
    public static boolean fitsAlone(Dimensions inner, Dimensions box, Girth girth) {
        return box.fitsInside(inner) && girth.admits(Sides.of(box));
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
