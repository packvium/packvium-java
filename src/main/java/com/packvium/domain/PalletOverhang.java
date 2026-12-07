package com.packvium.domain;

import com.packvium.support.ExactInteger;
import java.math.BigInteger;
import java.util.List;
import java.util.Optional;

/**
 * Pallet overhang: a container with {@code pallet_overhang_limit} {@code (l, w)} is a deck
 * {@code L x W}, its {@code inner_dimensions}, that a load may pass by at most {@code l} past each
 * end and {@code w} past each side.
 *
 * <p>Every solver packs the solving frame {@code (L + 2l) x (W + 2w) x H}, whose origin is the
 * corner of the overhang zone, so the deck lies on {@code [l, l + L] x [w, w + W]} and every
 * coordinate stays non-negative. Only the deck carries weight: a placement on the floor rests on
 * its overlap with the deck, which {@code minimum_support_ratio} and the centre-of-gravity rule
 * judge exactly as they judge a supporting box; at a ratio of 0 nothing is enforced. The packed
 * pallet is billed and handed up at the size it reached: its declared footprint grown by the
 * overhang actually used past each edge. Exact integers throughout.
 */
public final class PalletOverhang {
    private PalletOverhang() {
    }

    /**
     * The container every solver packs: a standing bag turned to its W x H x L frame, a pallet with
     * a limit widened to the frame carrying its deck, else itself. A frame is marked as one, so a
     * second call returns it unchanged. O(1).
     */
    public static Container solvingFrame(Container container) {
        if (FlatBag.STANDING.equals(container.bagOrientation()) && !container.uprightFrame()) {
            return container.upright();
        }
        if (container.palletOverhangLimit().isEmpty()) {
            return container;
        }
        OverhangLimit limit = container.palletOverhangLimit().get();
        Dimensions inner = container.innerDimensions();
        long overhangX = limit.length().ticks();
        long overhangY = limit.width().ticks();
        Dimensions frame = Dimensions.ofTicks(inner.length().ticks() + 2 * overhangX,
                inner.width().ticks() + 2 * overhangY, inner.height().ticks());
        Deck deck = new Deck(overhangX, overhangY, inner.length().ticks(), inner.width().ticks());
        return container.framed(frame, Optional.of(deck));
    }

    /**
     * A solving frame's container as declared, without the overhang zone: the rung a pallet trial
     * packs first. O(1).
     */
    public static Container deckAlone(Container frame) {
        return frame.framed(frame.declaredInner(), Optional.empty());
    }

    /**
     * The shift that seats a frame trial's load with the least overhang, {@code {dx, dy}}. Per
     * axis: flush with the deck's near edge when the load is no longer than the deck, else
     * centred on the deck with an odd tick past the far edge. Either way the load stays inside
     * the frame, since its span is at most the deck plus both allowances. O(p); zero for none.
     */
    public static long[] centringOffset(Deck deck, List<AxisAlignedBox> boxes) {
        if (boxes.isEmpty()) {
            return new long[] {0, 0};
        }
        long lowX = Long.MAX_VALUE;
        long lowY = Long.MAX_VALUE;
        long highX = Long.MIN_VALUE;
        long highY = Long.MIN_VALUE;
        for (AxisAlignedBox box : boxes) {
            lowX = Math.min(lowX, box.origin().x());
            lowY = Math.min(lowY, box.origin().y());
            highX = Math.max(highX, box.x2());
            highY = Math.max(highY, box.y2());
        }
        return new long[] {seat(deck.x(), deck.length(), lowX, highX), seat(deck.y(), deck.width(), lowY, highY)};
    }

    private static long seat(long start, long length, long low, long high) {
        long span = high - low;
        long target = span <= length ? start : start - Math.floorDiv(span - length, 2);
        return target - low;
    }

    /** The area of a floor placement's footprint that rests on the deck, exactly. O(1). */
    public static BigInteger deckContactArea(Deck deck, AxisAlignedBox box) {
        long dx = Math.min(box.x2(), deck.x2()) - Math.max(box.origin().x(), deck.x());
        long dy = Math.min(box.y2(), deck.y2()) - Math.max(box.origin().y(), deck.y());
        return dx > 0 && dy > 0 ? BigInteger.valueOf(dx).multiply(BigInteger.valueOf(dy)) : BigInteger.ZERO;
    }

    /** The support ratio a placement on the floor reports: whole without a deck. O(1). */
    public static double floorSupportRatio(Optional<Deck> deck, AxisAlignedBox box) {
        if (deck.isEmpty()) {
            return 1.0;
        }
        return ExactInteger.quotient(deckContactArea(deck.get(), box), box.dimensions().baseArea());
    }

    /**
     * How far the boxes pass the deck in total along each axis, both ends then both sides,
     * {@code {x, y}}. O(p); zero for none.
     */
    public static long[] overhangUsed(Deck deck, List<AxisAlignedBox> boxes) {
        long lowX = deck.x();
        long lowY = deck.y();
        long highX = deck.x2();
        long highY = deck.y2();
        for (AxisAlignedBox box : boxes) {
            lowX = Math.min(lowX, box.origin().x());
            lowY = Math.min(lowY, box.origin().y());
            highX = Math.max(highX, box.x2());
            highY = Math.max(highY, box.y2());
        }
        return new long[] {(deck.x() - lowX) + (highX - deck.x2()), (deck.y() - lowY) + (highY - deck.y2())};
    }

    /**
     * The deck grown by the overhang used, at the load's height: the footprint and height the
     * loaded pallet reaches. A packed container holds at least one box. O(p).
     */
    public static Dimensions achievedDimensions(Deck deck, List<AxisAlignedBox> boxes) {
        long[] over = overhangUsed(deck, boxes);
        long height = boxes.stream().mapToLong(AxisAlignedBox::z2).max().orElseThrow();
        return Dimensions.ofTicks(deck.length() + over[0], deck.width() + over[1], height);
    }

    /**
     * Per horizontal axis the larger of the declared footprint, outer if stated, and the deck grown
     * by the overhang used; the declared height. An outer margin is not positioned against the
     * deck, so it is never added to the overhang. O(p).
     */
    public static Dimensions billedDimensions(Container container, Deck deck, List<AxisAlignedBox> boxes) {
        Dimensions base = container.outerDimensions().orElse(container.declaredInner());
        long[] over = overhangUsed(deck, boxes);
        return Dimensions.ofTicks(Math.max(base.length().ticks(), deck.length() + over[0]),
                Math.max(base.width().ticks(), deck.width() + over[1]), base.height().ticks());
    }
}
