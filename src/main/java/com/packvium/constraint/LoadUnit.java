package com.packvium.constraint;

import com.packvium.domain.AxisAlignedBox;
import java.math.BigInteger;
import java.util.Optional;

/**
 * The only facts load propagation needs about a box, real or hypothetical.
 *
 * <p>The compression fields are set only for a {@code compressible} item. Load
 * propagation already computes the cumulative mass above every unit, which is exactly the
 * numerator the pressure model needs, so the crush check rides the graph built anyway.
 * {@code footprintTicks2} is the item's own footprint, which the load presses on: {@code box} is
 * its envelope, grown by the clearance, and carries the support graph. It is set with the
 * compression fields; without it the crush check reads the envelope's footprint.
 */
public record LoadUnit(
        AxisAlignedBox box,
        long weightTicks,
        Optional<Long> maxTopLoadTicks,
        Optional<Long> maxStackedItems,
        String label,
        Optional<String> nestingItemId,
        Optional<Long> nestingHeightTicks,
        Optional<Long> compressionRatioPpm,
        Optional<Long> maxCompressionPressureKpa,
        Optional<BigInteger> footprintTicks2) {

    public LoadUnit(AxisAlignedBox box, long weightTicks, Optional<Long> maxTopLoadTicks,
            Optional<Long> maxStackedItems, String label, Optional<String> nestingItemId,
            Optional<Long> nestingHeightTicks, Optional<Long> compressionRatioPpm,
            Optional<Long> maxCompressionPressureKpa) {
        this(box, weightTicks, maxTopLoadTicks, maxStackedItems, label, nestingItemId, nestingHeightTicks,
                compressionRatioPpm, maxCompressionPressureKpa, Optional.empty());
    }

    public LoadUnit(AxisAlignedBox box, long weightTicks, Optional<Long> maxTopLoadTicks,
            Optional<Long> maxStackedItems, String label, Optional<String> nestingItemId,
            Optional<Long> nestingHeightTicks) {
        this(box, weightTicks, maxTopLoadTicks, maxStackedItems, label, nestingItemId, nestingHeightTicks,
                Optional.empty(), Optional.empty());
    }

    public LoadUnit(AxisAlignedBox box, long weightTicks, Optional<Long> maxTopLoadTicks,
            Optional<Long> maxStackedItems, String label) {
        this(box, weightTicks, maxTopLoadTicks, maxStackedItems, label, Optional.empty(), Optional.empty());
    }
}
