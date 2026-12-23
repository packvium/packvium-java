package com.packvium.support;

import com.packvium.unit.Length;
import com.packvium.unit.Weight;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The weight ceiling of a billing objective: the most weight its score can sum, held to
 * a signed 64-bit integer, which is how every engine adds it. Shared by the JSON rules and the
 * rules a request built from objects is held to, so both refuse with one reason, field and message.
 */
final class BilledWeight {
    private static final Set<String> BILLING_OBJECTIVES = Set.of("shipping_cost", "lowest_landed_cost");
    static final BigInteger CEILING = BigInteger.valueOf(Long.MAX_VALUE);

    /**
     * The objective's divisor, the units its dimensional weight is written in, and the limit on the
     * containers a packing may open when the request sets one.
     */
    record Terms(long divisor, String lengthUnit, String weightUnit, Optional<Long> maxContainers) {
    }

    /**
     * One container type, all in ticks: how many may open (none stated is no cap), its inner box,
     * its declared outer box, its pallet overhang limit and its tare.
     */
    record Container(Optional<Long> quantity, long[] inner, Optional<long[]> outer, long overhangLength,
            long overhangWidth, long tare) {
    }

    private BilledWeight() {
    }

    /**
     * Whether an objective bills a container at its dimensional weight: it needs a divisor. A
     * request may leave the objective out, and an immutable set refuses to be asked about null.
     */
    static boolean bills(String objective, Optional<Long> divisor) {
        return divisor.isPresent() && objective != null && BILLING_OBJECTIVES.contains(objective);
    }

    /**
     * The most weight a billing score can sum, to be held to {@link #CEILING}: every item's weight
     * once, plus what the containers the items can open could bill. An opened container holds at
     * least one item, so at most {@code itemCount} open, and at most {@code maxContainers} when the
     * request sets one; the dearest types fill that count first, up to their quantity. The bound reads only the request, so whether a request is refused never
     * depends on which packing an engine found. Over unbounded integers, since a box's volume times
     * a weight multiplier passes a {@code long}. The caller refuses a sum past the ceiling.
     * O(c log c) for c container types, O(1) extra space for the limit.
     */
    static BigInteger mostBilled(BigInteger itemCount, BigInteger itemWeight, Terms terms, List<Container> containers) {
        List<Billed> billed = new ArrayList<>(containers.size());
        for (Container container : containers) {
            billed.add(new Billed(container.quantity(), billed(container, terms)));
        }
        billed.sort(Comparator.comparing(Billed::billed).reversed());
        BigInteger remaining = terms.maxContainers().map(BigInteger::valueOf).map(itemCount::min).orElse(itemCount);
        BigInteger total = itemWeight;
        for (Billed type : billed) {
            if (remaining.signum() == 0) {
                break;
            }
            BigInteger opened = type.quantity().map(BigInteger::valueOf).map(remaining::min).orElse(remaining);
            total = total.add(opened.multiply(type.billed()));
            remaining = remaining.subtract(opened);
        }
        return total;
    }

    private record Billed(Optional<Long> quantity, BigInteger billed) {
    }

    private static long side(Container container, long[] frame, int axis) {
        return container.outer().map(outer -> Math.max(outer[axis], frame[axis])).orElse(frame[axis]);
    }

    /** The dimensional weight of the largest box a carrier can measure, rounded down, plus the tare. */
    private static BigInteger billed(Container container, Terms terms) {
        long[] frame = {container.inner()[0] + 2 * container.overhangLength(),
                container.inner()[1] + 2 * container.overhangWidth(), container.inner()[2]};
        BigInteger volume = BigInteger.ONE;
        for (int axis = 0; axis < 3; axis++) {
            volume = volume.multiply(BigInteger.valueOf(side(container, frame, axis)));
        }
        BigInteger lengthTicks = BigInteger.valueOf(Length.multiplier(terms.lengthUnit()));
        BigInteger scale = lengthTicks.pow(3).multiply(BigInteger.valueOf(terms.divisor()));
        return volume.multiply(BigInteger.valueOf(Weight.multiplier(terms.weightUnit()))).divide(scale)
                .add(BigInteger.valueOf(container.tare()));
    }
}
