package com.packvium.algorithm;

import com.packvium.constraint.internal.LoadSupportGraph;
import com.packvium.domain.AxisAlignedBox;
import com.packvium.domain.ItemInstance;
import com.packvium.domain.PalletOverhang;

public final class SupportCalculator {
    private SupportCalculator() {
    }

    /**
     * Reported support fraction, from resting contact with other placements only; on the floor,
     * whole, or a pallet deck's share of the footprint.
     */
    public static double ratio(ContainerState state, ItemInstance item, Candidate candidate) {
        AxisAlignedBox box = new AxisAlignedBox(candidate.point(), candidate.envelopeDimensions());
        if (candidate.point().z() == 0) {
            return PalletOverhang.floorSupportRatio(state.container.deck(), box);
        }
        var support = LoadSupportGraph.candidateView(state.placements, item, box);
        return support.ratio(candidate.envelopeDimensions());
    }
}
