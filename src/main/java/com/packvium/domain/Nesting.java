package com.packvium.domain;

import com.packvium.support.SortKey;
import com.packvium.support.StableSorter;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Nesting overlap accounting.
 *
 * <p>A naive sum of each placement's own volume overstates how much space a nested column
 * actually fills, since neighbouring nested layers share part of the same physical space.
 */
public final class Nesting {
    private Nesting() {
    }

    /**
     * The bottom of layer {@code layer} in a column of identical envelopes {@code height} tall
     * that each sink {@code nesting} into the one beneath.
     *
     * <p>Only a directly adjacent pair may overlap. Once {@code 2 x nesting > height} a third
     * copy sunk into the second would reach into the first, so the column nests in pairs: the
     * second sinks into the first and the third rests on the pair. O(1).
     */
    public static long columnLayerZ(long layer, long height, long nesting) {
        if (2 * nesting <= height) {
            return layer * (height - nesting);
        }
        return layer / 2 * (2 * height - nesting) + layer % 2 * (height - nesting);
    }

    /** How many layers {@link #columnLayerZ} fits under {@code room}. O(1). */
    public static long columnLayers(long room, long height, long nesting) {
        if (room < height) {
            return 0;
        }
        if (2 * nesting <= height) {
            return (room - height) / (height - nesting) + 1;
        }
        long pair = 2 * height - nesting;
        return 2 * (room / pair) + (room % pair >= height ? 1 : 0);
    }

    /**
     * Whether {@code a} and {@code b} are exactly the nested-column relationship
     * {@code nesting_height} describes: the same item type, the same footprint, one sunk into
     * the other by precisely its declared nesting height -- narrow and exact, not a blanket
     * "same item type never collides" bypass.
     */
    public static boolean isValidNesting(Placement a, Placement b) {
        if (!a.instance().item().id().equals(b.instance().item().id())) {
            return false;
        }
        if (a.instance().item().nestingHeight().isEmpty()) {
            return false;
        }
        long nesting = a.instance().item().nestingHeight().get().ticks();
        AxisAlignedBox boxA = a.envelopeBox();
        AxisAlignedBox boxB = b.envelopeBox();
        if (boxA.origin().x() != boxB.origin().x() || boxA.origin().y() != boxB.origin().y()
                || boxA.x2() != boxB.x2() || boxA.y2() != boxB.y2()) {
            return false;
        }
        AxisAlignedBox low = boxA.origin().z() <= boxB.origin().z() ? boxA : boxB;
        AxisAlignedBox high = low == boxA ? boxB : boxA;
        if (low.origin().z() == high.origin().z()) {
            return false;
        }
        return low.z2() - high.origin().z() == nesting;
    }

    /**
     * The physical space a valid nesting pair shares. The pair sinks by {@code nesting_height}
     * envelope to envelope, so under a clearance the items themselves overlap by twice the
     * clearance less, over their own footprint rather than the envelope's: counting the
     * envelope's overlap took more than a narrow item's own volume. Equal to
     * {@code nesting_height x base area} with no clearance. O(1).
     */
    private static BigInteger nestedOverlap(Placement lower, Placement upper) {
        AxisAlignedBox a = lower.box();
        AxisAlignedBox b = upper.box();
        long height = Math.min(a.z2(), b.z2()) - Math.max(a.origin().z(), b.origin().z());
        return height > 0 ? a.exactOverlapAreaXY(b).multiply(BigInteger.valueOf(height)) : BigInteger.ZERO;
    }

    /**
     * Total double-counted volume between adjacent nested layers. Grouped by (item, footprint)
     * and checked only against the immediate z-neighbour -- O(n log n), not the O(n^2) an
     * all-pairs scan would cost -- since a valid nest can only ever involve two immediately
     * adjacent layers of an identical footprint.
     */
    private static BigInteger overlapVolume(List<Placement> placements) {
        Map<String, List<Placement>> groups = new LinkedHashMap<>();
        for (Placement placement : placements) {
            if (placement.instance().item().nestingHeight().isEmpty()) {
                continue;
            }
            AxisAlignedBox box = placement.envelopeBox();
            String key = placement.instance().item().id() + "|" + box.origin().x() + "," + box.origin().y() + ","
                    + box.x2() + "," + box.y2();
            groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(placement);
        }
        BigInteger overlap = BigInteger.ZERO;
        for (List<Placement> unsorted : groups.values()) {
            if (unsorted.size() < 2) {
                continue;
            }
            List<Placement> group = StableSorter.sortBy(unsorted,
                    placement -> SortKey.of(placement.envelopeBox().origin().z()));
            for (int index = 0; index < group.size() - 1; index++) {
                Placement lower = group.get(index);
                Placement upper = group.get(index + 1);
                if (isValidNesting(lower, upper)) {
                    overlap = overlap.add(nestedOverlap(lower, upper));
                }
            }
        }
        return overlap;
    }

    /**
     * Space one placement actually takes, which is its box only if it is one.
     *
     * <p>A {@code convex_hull} item occupies its hull: counting the bounding box would put two
     * interlocking wedges at 200% of a crate. A {@code compressible} item occupies the height
     * left after the load it reports, which is what makes compression_ratio observable at all.
     */
    public static BigInteger occupiedVolume(Placement placement) {
        Item item = placement.instance().item();
        // Route and clearance rules may conservatively use the envelope for collision, but
        // they do not change the physical solid reported in utilisation/reserve accounting.
        if (item.shapeType() == ShapeType.CONVEX_HULL) {
            return HullShape.shapeFor(item.hullVertices().orElseThrow(), placement.rotation()).volume();
        }
        if (item.maxCompressionPressureKpa().isEmpty()) {
            return placement.dimensions().volume();
        }
        long limit = item.maxCompressionPressureKpa().get();
        Dimensions dimensions = placement.dimensions();
        BigInteger footprint = dimensions.baseArea();
        Compression.Pressure pressure = Compression.pressure(placement.topLoad().ticks(), footprint);
        // A crushed item has no meaningful occupied volume, and the arrangement is already
        // invalid -- the crush check refuses it and the validator reports it. Reporting the
        // uncompressed figure keeps that a reported issue rather than a second, quieter one.
        if (Compression.exceeds(pressure, limit)) {
            return dimensions.volume();
        }
        long height = Compression.effectiveHeight(dimensions.height().ticks(),
                item.compressionRatioPpm().orElse(0L), limit, pressure);
        return footprint.multiply(BigInteger.valueOf(height));
    }

    /**
     * The volume {@link #occupiedVolume} counts for this item before it is placed, in any
     * orientation. A hull occupies its authored solid and a proper rotation keeps that volume, so
     * one orientation answers for all six through the memoised shape. A compressible item keeps
     * its declared box, so placed boxes never share space and their volumes stay additive.
     */
    public static BigInteger itemOccupiedVolume(ItemInstance instance) {
        Item item = instance.item();
        if (item.shapeType() == ShapeType.CONVEX_HULL) {
            return HullShape.shapeFor(item.hullVertices().orElseThrow(), Rotation.LWH).volume();
        }
        return instance.dimensions().volume();
    }

    /** Physical volume actually occupied by {@code placements}, nesting overlap removed. O(n log n). */
    public static BigInteger usedVolume(List<Placement> placements) {
        BigInteger total = BigInteger.ZERO;
        for (Placement placement : placements) {
            total = total.add(occupiedVolume(placement));
        }
        return total.subtract(overlapVolume(placements));
    }

    /**
     * Exact physical-volume delta for appending one placement. Existing overlap pairs do not
     * change. The ordinary non-nesting path is O(1); a nesting-aware append scans the existing
     * placements once in O(n) time and O(1) additional space.
     */
    public static BigInteger usedVolumeDelta(List<Placement> placements, Placement placement) {
        if (placement.instance().item().nestingHeight().isEmpty()) {
            return occupiedVolume(placement);
        }
        BigInteger overlap = BigInteger.ZERO;
        for (Placement existing : placements) {
            if (isValidNesting(existing, placement)) {
                overlap = overlap.add(nestedOverlap(existing, placement));
            }
        }
        return placement.dimensions().volume().subtract(overlap);
    }
}
