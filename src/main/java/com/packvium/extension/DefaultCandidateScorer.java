package com.packvium.extension;

import com.packvium.algorithm.ContainerState;
import com.packvium.domain.Dimensions;
import com.packvium.domain.Point;
import com.packvium.support.ExactInteger;
import com.packvium.support.SortKey;
import java.math.BigInteger;

/** Prefers low, tight placements. Every component is an exact integer, past a long too. */
public final class DefaultCandidateScorer implements CandidateScorer {
    @Override
    public SortKey score(ContainerState state, Point point, Dimensions envelope) {
        Dimensions inner = state.container.innerDimensions();
        long newHeight = Math.max(state.maxZ, point.z() + envelope.height().ticks());
        long rx = inner.length().ticks() - (point.x() + envelope.length().ticks());
        long ry = inner.width().ticks() - (point.y() + envelope.width().ticks());
        long rz = inner.height().ticks() - (point.z() + envelope.height().ticks());
        return SortKey.of(point.z(), newHeight, roomLeft(rx, ry, rz), point.y(), point.x());
    }

    /**
     * {@code rx * ry + rz}, the score's room-left term: a long while it fits one, its exact value
     * past that, which {@link SortKey} orders by value whatever its type. O(1).
     */
    public static Number roomLeft(long rx, long ry, long rz) {
        if (ExactInteger.productFits(Math.abs(rx), Math.abs(ry))) {
            long area = rx * ry;
            long sum = area + rz;
            if (((area ^ sum) & (rz ^ sum)) >= 0) {
                return sum;
            }
        }
        return BigInteger.valueOf(rx).multiply(BigInteger.valueOf(ry)).add(BigInteger.valueOf(rz));
    }
}
