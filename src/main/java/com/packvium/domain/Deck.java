package com.packvium.domain;

/**
 * The weight-bearing footprint inside a pallet's solving frame, in frame ticks. Set only by
 * {@link PalletOverhang#solvingFrame}.
 */
public record Deck(long x, long y, long length, long width) {
    public long x2() {
        return x + length;
    }

    public long y2() {
        return y + width;
    }

    /** The deck as a one-tick slab on the floor: only its footprint is ever read. */
    public AxisAlignedBox asBox() {
        return new AxisAlignedBox(new Point(x, y, 0), Dimensions.ofTicks(length, width, 1));
    }
}
