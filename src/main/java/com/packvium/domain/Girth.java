package com.packvium.domain;

/**
 * The two loops of film round a bag's package, as axis pairs of the solving frame.
 *
 * <p>{@code along} is the loop down the length ({@code 2L + K}, compared against the doubled sum of
 * its two extents), {@code across} the loop round the width ({@code W + G}, against their plain
 * sum). Lying flat they are (x, z) and (y, z); standing, (y, z) and (x, y). Built by
 * {@link FlatBag#girthFor}.
 *
 * @param alongFirst the first axis of the loop down the length
 * @param alongSecond the second axis of the loop down the length
 * @param alongLimit {@code 2L + K} in ticks
 * @param acrossFirst the first axis of the loop round the width
 * @param acrossSecond the second axis of the loop round the width
 * @param acrossLimit {@code W + G} in ticks
 */
public record Girth(int alongFirst, int alongSecond, long alongLimit, int acrossFirst, int acrossSecond,
        long acrossLimit) {

    /**
     * Whether a package of extents (a, b, c) passes both loops. The rigid boundary is the caller's
     * own check and stays where it already is; only the two sums are new. O(1).
     */
    public boolean admits(Sides extent) {
        return 2 * (extent.get(alongFirst) + extent.get(alongSecond)) <= alongLimit
                && extent.get(acrossFirst) + extent.get(acrossSecond) <= acrossLimit;
    }
}
