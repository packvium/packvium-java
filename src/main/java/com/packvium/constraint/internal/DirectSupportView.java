package com.packvium.constraint.internal;

import com.packvium.domain.AxisAlignedBox;
import com.packvium.domain.Dimensions;
import com.packvium.support.ExactInteger;
import java.math.BigInteger;
import java.util.List;

/**
 * Positive-area direct supporters of one candidate, in placement-index order.
 *
 * <p>{@code supportingArea} is the summed contact area while it fits a {@code long}; past that
 * it reads {@link Long#MAX_VALUE} and {@code wideSupportingArea} holds the exact sum.
 */
public record DirectSupportView(
        List<Integer> supporterIndexes,
        List<AxisAlignedBox> supporterBoxes,
        long supportingArea,
        BigInteger wideSupportingArea) {

    public DirectSupportView {
        supporterIndexes = List.copyOf(supporterIndexes);
        supporterBoxes = List.copyOf(supporterBoxes);
    }

    public BigInteger exactSupportingArea() {
        return wideSupportingArea != null ? wideSupportingArea : BigInteger.valueOf(supportingArea);
    }

    /**
     * The share of {@code envelope}'s base that rests on the supporters: the correctly rounded
     * quotient of the two exact areas, as the reference divides them. O(1) while both fit a
     * {@code long}.
     */
    public double ratio(Dimensions envelope) {
        if (wideSupportingArea == null && envelope.baseAreaFitsLong()) {
            return ExactInteger.quotient(supportingArea, envelope.baseAreaTicks());
        }
        return ExactInteger.quotient(exactSupportingArea(), envelope.baseArea());
    }
}
