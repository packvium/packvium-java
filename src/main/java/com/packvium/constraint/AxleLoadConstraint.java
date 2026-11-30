package com.packvium.constraint;

import com.packvium.constraint.internal.AxleTotals;
import com.packvium.domain.Container;
import com.packvium.domain.Placement;
import java.util.List;

/**
 * Rejects a placement that would push either of a two-axle container's axles over its own
 * limit. A no-op unless the container declares axles, so a caller who never
 * configured them sees no new rejection code and no behaviour change.
 *
 * <p>Search evaluates a run of candidates against one placed scene, so the scene's gross weight and
 * moment are summed once per scene (one entry, as {@code PlacedSupportBase} keeps) and each
 * candidate adds only itself: O(1) arithmetic per candidate instead of O(m) exact sums, after an
 * O(m) identity comparison of the placement list. Mutable per-solve state, so one instance must not
 * be shared between concurrent solves.
 */
public final class AxleLoadConstraint implements PlacementConstraint {
    private List<Placement> placements;
    private Container container;
    private AxleTotals base;

    @Override
    public ConstraintResult evaluate(ConstraintContext context) {
        if (context.container().axles().isEmpty()) {
            return ConstraintResult.allow();
        }
        AxleTotals scene = baseFor(context.placements(), context.container());
        return ConstraintResult.of(scene.plus(context.envelopeBox(), context.item().weight().ticks())
                .exceeded(context.container().axles().get()));
    }

    private AxleTotals baseFor(List<Placement> current, Container currentContainer) {
        if (base == null || container != currentContainer || !samePlacements(placements, current)) {
            base = AxleTotals.ofPlacements(current, currentContainer.tareWeight().ticks(),
                    currentContainer.innerDimensions().length().ticks());
            placements = current;
            container = currentContainer;
        }
        return base;
    }

    /** Same elements, same order, compared by identity. O(m), O(1) for the same list. */
    private static boolean samePlacements(List<Placement> left, List<Placement> right) {
        if (left == right) {
            return true;
        }
        if (left.size() != right.size()) {
            return false;
        }
        for (int index = 0; index < left.size(); index++) {
            if (left.get(index) != right.get(index)) {
                return false;
            }
        }
        return true;
    }
}
