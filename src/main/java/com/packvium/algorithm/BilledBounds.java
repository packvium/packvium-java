package com.packvium.algorithm;

import com.packvium.config.PackingConfig;
import com.packvium.domain.Container;
import com.packvium.domain.RateTable;
import com.packvium.unit.Weight;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * The bounds on the two keys a carrier bills: {@code shipping_cost}'s summed billed weight and
 * {@code lowest_landed_cost}'s summed charge.
 *
 * <p>Each is conditional on the keys before it, as {@link ObjectiveBounds}' are: it holds for every
 * packing that leaves exactly {@code unpacked} instances behind and opens at least {@code opened}
 * containers. Where the inventory cannot carry such a packing at a price it lists, the bound is
 * withheld with {@link BoundWithheldException} rather than stated.
 */
final class BilledBounds {
    static final String LANDED = "lowest_landed_cost";

    private static final BigInteger TICKS_PER_G = BigInteger.valueOf(Weight.TICKS_PER_G);

    /** One container a bracket can bill: its charge, payload and instance count at most. */
    private record Offer(long charge, BigInteger carried, long count, Optional<Long> quantity) {
    }

    /** One offer as a covering problem reads it: what it costs and how much of the need it covers. */
    private record Cover(long cost, BigInteger capacity, Optional<Long> quantity) {
    }

    private BilledBounds() {
    }

    /**
     * Each type's {@link Billing}, from the objective's divisor and units.
     *
     * <p>A rigid container is billed on its declared outer size, else its declared inner one; a
     * pallet whose load overhangs is billed larger per side, never smaller, and dimensional weight
     * only grows with each side, so the declared size is a floor. A bag is billed on the package
     * its contents make, which can be smaller than declared, so its floor is 0. {@code O(c b)} for
     * {@code b} brackets per type.
     */
    static List<Billing> billingFor(List<Container> containers, PackingConfig config) {
        if (config.dimensionalWeightDivisor().isEmpty()) {
            throw new BoundWithheldException("a billed objective needs configuration.dimensional_weight_divisor");
        }
        long divisor = config.dimensionalWeightDivisor().get();
        boolean landed = LANDED.equals(config.objective());
        List<Billing> billings = new ArrayList<>(containers.size());
        for (Container container : containers) {
            BigInteger dimensional = container.isFlatBag() ? BigInteger.ZERO
                    : container.outerDimensions().orElse(container.declaredInner()).dimensionalWeightTicks(divisor,
                            config.dimensionalWeightLengthUnit(), config.dimensionalWeightWeightUnit());
            List<Billing.Bracket> brackets = landed
                    ? container.rateTable().map(BilledBounds::brackets).orElse(List.of())
                    : List.of();
            billings.add(new Billing(BigInteger.valueOf(container.tareWeight().ticks()), dimensional, brackets));
        }
        return billings;
    }

    /**
     * The rate table as brackets; the charge at a bracket's bound is that bracket's charge, since
     * the bound is the heaviest weight it prices.
     */
    private static List<Billing.Bracket> brackets(RateTable table) {
        List<Billing.Bracket> brackets = new ArrayList<>(table.weightBracketsG().size());
        for (long bound : table.weightBracketsG()) {
            brackets.add(new Billing.Bracket(BigInteger.valueOf(bound).multiply(TICKS_PER_G),
                    table.chargeMinorOrEmpty(bound)));
        }
        return brackets;
    }

    /**
     * {@code shipping_cost}'s second key, summed billed weight in ticks.
     *
     * <p>Each opened container is billed {@code max(tare + payload, dimensional)}, at least its
     * floor, and a sum of maxima is at least either sum on its own, so the two can be taken over
     * different types. Every term is non-negative, so opening more only adds. {@code O(c log c)}
     * after the caller's sort.
     *
     * @param weights every instance's weight, ascending
     * @param quantities each billed type's inventory, empty when unlimited
     */
    static long billedWeightBound(List<Long> weights, List<Billing> billings, List<Optional<Long>> quantities,
            long unpacked, long opened) {
        if (opened == 0) {
            return 0;
        }
        Optional<BigInteger> floors = smallestFromInventory(billings.stream().map(Billing::floor).toList(),
                quantities, opened);
        Optional<BigInteger> tares = smallestFromInventory(billings.stream().map(Billing::tare).toList(),
                quantities, opened);
        if (floors.isEmpty() || tares.isEmpty()) {
            throw new BoundWithheldException("the inventory holds fewer containers than must be opened");
        }
        BigInteger payload = BigInteger.ZERO;
        for (long weight : weights.subList(0, (int) (weights.size() - unpacked))) {
            payload = payload.add(BigInteger.valueOf(weight));
        }
        return ObjectiveBounds.guardOutput(floors.get().max(tares.get().add(payload)), "billed weight");
    }

    /**
     * {@code lowest_landed_cost}'s second key, the summed carrier charge in minor units.
     *
     * <p>Every opened container is billed in exactly one bracket and pays its charge. A container in
     * bracket {@code (bound, charge)} weighs at most {@code bound}, so it is reachable only when its
     * floor is within it, carries at most {@code bound - tare} of payload (and its
     * {@code max_payload}), and at most as many instances as the lightest-first count under that
     * payload, its usable volume and {@code max_items}. Three relaxations of that assignment hold,
     * and the largest is the bound: the cheapest reachable charge per container over
     * {@code opened} containers; the least cost covering the placed weight; the least cost covering
     * the placed count. Prices need not rise with weight, which is why a bracket is chosen rather
     * than read off the floor. A type no bracket prices offers nothing: a packing that opens one is
     * refused, never returned. {@code O(c b log n + c b log(c b))} for {@code b} brackets per type.
     *
     * @param weights every instance's weight, ascending
     * @param volumes every instance's volume, ascending
     * @param shrinks whether an instance can occupy less than its box, which drops the volume limit
     * @param containers the types, in the same order as {@code billings}
     */
    static long landedChargeBound(List<Long> weights, List<BigInteger> volumes, boolean shrinks,
            List<Billing> billings, List<ObjectiveBounds.NormalisedContainer> containers, long unpacked,
            long opened) {
        long placed = weights.size() - unpacked;
        if (opened == 0 || placed == 0) {
            return 0;
        }
        List<BigInteger> payloadPrefix = prefixSums(weights.stream().map(BigInteger::valueOf).toList());
        Optional<List<BigInteger>> volumePrefix = shrinks ? Optional.empty() : Optional.of(prefixSums(volumes));
        List<BigInteger> cheapest = new ArrayList<>();
        List<Optional<Long>> quantities = new ArrayList<>();
        List<Offer> offers = new ArrayList<>();
        int types = Math.min(billings.size(), containers.size());
        for (int index = 0; index < types; index++) {
            Billing billing = billings.get(index);
            ObjectiveBounds.NormalisedContainer container = containers.get(index);
            List<Billing.Bracket> reachable = billing.brackets().stream()
                    .filter(bracket -> bracket.charge().isPresent() && billing.floor().compareTo(bracket.bound()) <= 0)
                    .toList();
            if (reachable.isEmpty()) {
                continue;
            }
            cheapest.add(BigInteger.valueOf(reachable.stream().mapToLong(b -> b.charge().getAsLong()).min()
                    .getAsLong()));
            quantities.add(container.quantity());
            for (Billing.Bracket bracket : reachable) {
                offers.add(offer(bracket, billing, container, payloadPrefix, volumePrefix));
            }
        }
        Optional<BigInteger> byCount = smallestFromInventory(cheapest, quantities, opened);
        Optional<BigInteger> byWeight = cover(offers.stream()
                .map(offer -> new Cover(offer.charge(), offer.carried(), offer.quantity())).toList(),
                payloadPrefix.get((int) placed - 1));
        Optional<BigInteger> byItems = cover(offers.stream()
                .map(offer -> new Cover(offer.charge(), BigInteger.valueOf(offer.count()), offer.quantity()))
                .toList(), BigInteger.valueOf(placed));
        if (byCount.isEmpty() || byWeight.isEmpty() || byItems.isEmpty()) {
            throw new BoundWithheldException("no priceable inventory carries a packing that attains L0");
        }
        return ObjectiveBounds.guardOutput(byCount.get().max(byWeight.get()).max(byItems.get()), "landed charge");
    }

    private static Offer offer(Billing.Bracket bracket, Billing billing, ObjectiveBounds.NormalisedContainer container,
            List<BigInteger> payloadPrefix, Optional<List<BigInteger>> volumePrefix) {
        BigInteger carried = bracket.bound().subtract(billing.tare());
        if (container.payload().isPresent()) {
            carried = carried.min(BigInteger.valueOf(container.payload().get()));
        }
        long count = fitPrefix(payloadPrefix, carried);
        if (volumePrefix.isPresent()) {
            count = Math.min(count, fitPrefix(volumePrefix.get(), container.usable()));
        }
        if (container.maxItems().isPresent()) {
            count = Math.min(count, container.maxItems().get());
        }
        return new Offer(bracket.charge().getAsLong(), carried, count, container.quantity());
    }

    /**
     * The sum of the {@code count} smallest of {@code {value repeated quantity}}, or empty when the
     * inventory holds fewer. Sorting the types and taking {@code min(quantity, still needed)} of
     * each is {@code O(c log c)} without building the multiset; ties in value cannot change the sum.
     */
    static Optional<BigInteger> smallestFromInventory(List<BigInteger> values, List<Optional<Long>> quantities,
            long count) {
        List<Integer> order = new ArrayList<>();
        for (int index = 0; index < Math.min(values.size(), quantities.size()); index++) {
            order.add(index);
        }
        order.sort(Comparator.comparing(values::get));
        BigInteger total = BigInteger.ZERO;
        long needed = count;
        for (int index : order) {
            if (needed == 0) {
                break;
            }
            Optional<Long> quantity = quantities.get(index);
            long taken = quantity.isPresent() ? Math.min(quantity.get(), needed) : needed;
            total = total.add(values.get(index).multiply(BigInteger.valueOf(taken)));
            needed -= taken;
        }
        return needed == 0 ? Optional.of(total) : Optional.empty();
    }

    /**
     * The least cost covering {@code need} units, taken fractionally and rounded up, or empty when
     * the offers cannot cover it.
     *
     * <p>A fractional covering problem with one constraint is solved exactly by taking offers in
     * order of cost per unit. Only the last offer is taken in part, so the cost is an integer plus
     * one ceiling and no fraction is carried. Offers of equal cost per unit give the same total in
     * either order. Each offer is limited by its type's whole inventory, which only weakens the
     * bound. {@code O(k log k)} for {@code k} offers.
     */
    private static Optional<BigInteger> cover(List<Cover> offers, BigInteger need) {
        if (need.signum() <= 0) {
            return Optional.of(BigInteger.ZERO);
        }
        List<Cover> ranked = new ArrayList<>(offers.stream().filter(offer -> offer.capacity().signum() > 0).toList());
        ranked.sort((a, b) -> BigInteger.valueOf(a.cost()).multiply(b.capacity())
                .compareTo(BigInteger.valueOf(b.cost()).multiply(a.capacity())));
        BigInteger total = BigInteger.ZERO;
        BigInteger remaining = need;
        for (Cover offer : ranked) {
            BigInteger cost = BigInteger.valueOf(offer.cost());
            if (offer.quantity().isEmpty()
                    || BigInteger.valueOf(offer.quantity().get()).multiply(offer.capacity()).compareTo(remaining) >= 0) {
                return Optional.of(total.add(ceilDiv(cost.multiply(remaining), offer.capacity())));
            }
            BigInteger quantity = BigInteger.valueOf(offer.quantity().get());
            total = total.add(cost.multiply(quantity));
            remaining = remaining.subtract(offer.capacity().multiply(quantity));
        }
        return Optional.empty();
    }

    private static List<BigInteger> prefixSums(List<BigInteger> ascending) {
        List<BigInteger> totals = new ArrayList<>(ascending.size());
        BigInteger running = BigInteger.ZERO;
        for (BigInteger value : ascending) {
            running = running.add(value);
            totals.add(running);
        }
        return totals;
    }

    /** How many prefix sums are at most {@code capacity}, by binary search: {@code O(log n)}. */
    private static long fitPrefix(List<BigInteger> prefix, BigInteger capacity) {
        int low = 0;
        int high = prefix.size();
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (prefix.get(middle).compareTo(capacity) <= 0) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        return low;
    }

    private static BigInteger ceilDiv(BigInteger numerator, BigInteger denominator) {
        BigInteger[] quotient = numerator.divideAndRemainder(denominator);
        return quotient[1].signum() > 0 ? quotient[0].add(BigInteger.ONE) : quotient[0];
    }
}
