package com.packvium.validation;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * The billed key of {@code shipping_cost} or {@code lowest_landed_cost}, recomputed from the
 * request alone, or null when no priceable inventory carries a packing that leaves exactly
 * {@code L0} behind.
 *
 * <p>Each opened container bills at least {@code max(tare, dimensional)} -- the dimensional weight
 * of its declared outer size, else its declared floor and height, and 0 for a bag, whose billed
 * package can be smaller -- and at least its tare plus what it carries. A rate-table bracket is
 * reachable from a floor within it; there a container carries at most the bracket's bound less
 * its tare (and its {@code max_payload}), so at most the lightest-first count under that, its
 * usable volume and {@code max_items}. The cheapest reachable charge over the {@code L1}
 * containers, the cheapest cover of the placed weight and of the placed count each bound the
 * charge; the largest is stated. O(c b t + c b log(c b)) for {@code t} runs and {@code b} brackets
 * per type.
 */
final class BilledTerm {
    private static final BigInteger THOUSAND = BigInteger.valueOf(1000);

    /** A value repeated {@code quantity} times, null when unlimited. */
    private record Stock(BigInteger value, BigInteger quantity) {
    }

    /** What one bracket offers a covering problem: its cost, how much it covers, how many exist. */
    private record Offer(BigInteger cost, BigInteger capacity, BigInteger quantity) {
    }

    private BilledTerm() {
    }

    static BigInteger of(String objective, Object configuration, List<ContainerSpec> specs, List<Bound.Run> volumes,
            List<Bound.Run> weights, boolean shrinks, List<BigInteger> bound) {
        Object divisor = Json.get(configuration, "dimensional_weight_divisor");
        if (divisor == null) {
            return null;
        }
        String lengthUnit = Json.text(Json.get(configuration, "dimensional_weight_length_unit", "in"),
                "dimensional_weight_length_unit");
        String weightUnit = Json.text(Json.get(configuration, "dimensional_weight_weight_unit", "lb"),
                "dimensional_weight_weight_unit");
        BigInteger unpacked = bound.get(0);
        BigInteger opened = bound.get(1);
        BigInteger placed = Bound.count(volumes).subtract(unpacked);
        BigInteger perUnit = Json.pyInt(divisor, "dimensional_weight_divisor");
        List<BigInteger> floors = new ArrayList<>(specs.size());
        for (ContainerSpec spec : specs) {
            BigInteger dimensional = spec.flatBag() ? BigInteger.ZERO
                    : ObjectiveCheck.dimensionalWeight(declaredSize(spec), perUnit, lengthUnit, weightUnit);
            floors.add(spec.tareWeight().max(dimensional));
        }
        if (objective.equals("shipping_cost")) {
            return shippingCost(specs, floors, weights, placed, opened);
        }
        return landedCharge(specs, floors, volumes, weights, shrinks, placed, opened);
    }

    /** The declared outer size, else the declared floor and height. */
    private static List<BigInteger> declaredSize(ContainerSpec spec) {
        if (spec.outer() != null) {
            return spec.outer();
        }
        if (spec.deck() == null) {
            return spec.inner();
        }
        return List.of(spec.deck().length(), spec.deck().width(), spec.inner().get(2));
    }

    private static BigInteger shippingCost(List<ContainerSpec> specs, List<BigInteger> floors, List<Bound.Run> weights,
            BigInteger placed, BigInteger opened) {
        if (opened.signum() == 0) {
            return BigInteger.ZERO;
        }
        List<Stock> byFloor = new ArrayList<>();
        List<Stock> byTare = new ArrayList<>();
        for (int index = 0; index < specs.size(); index++) {
            byFloor.add(new Stock(floors.get(index), specs.get(index).quantity()));
            byTare.add(new Stock(specs.get(index).tareWeight(), specs.get(index).quantity()));
        }
        BigInteger floor = leastOfInventory(byFloor, opened);
        BigInteger tare = leastOfInventory(byTare, opened);
        if (floor == null || tare == null) {
            return null;
        }
        return floor.max(tare.add(Bound.smallest(weights, placed)));
    }

    private static BigInteger landedCharge(List<ContainerSpec> specs, List<BigInteger> floors, List<Bound.Run> volumes,
            List<Bound.Run> weights, boolean shrinks, BigInteger placed, BigInteger opened) {
        if (opened.signum() == 0 || placed.signum() == 0) {
            return BigInteger.ZERO;
        }
        List<Stock> cheapest = new ArrayList<>();
        List<Offer> byWeight = new ArrayList<>();
        List<Offer> byItems = new ArrayList<>();
        for (int index = 0; index < specs.size(); index++) {
            ContainerSpec spec = specs.get(index);
            BigInteger floor = floors.get(index);
            Object table = Json.truthy(spec.rateTable()) ? spec.rateTable()
                    : Map.of("weight_brackets_g", List.of(), "prices_minor", List.of());
            BigInteger minimum = Json.pyInt(Json.field(table, "minimum_charge_minor", 0L), "minimum_charge_minor");
            BigInteger permille = Json.pyInt(Json.field(table, "fuel_surcharge_permille", 0L), "fuel_surcharge_permille");
            List<?> brackets = Json.items(Json.at(table, "weight_brackets_g"), "weight_brackets_g");
            List<?> prices = Json.items(Json.at(table, "prices_minor"), "prices_minor");
            BigInteger least = null;
            for (int bracket = 0; bracket < brackets.size() && bracket < prices.size(); bracket++) {
                BigInteger limit = Json.pyInt(brackets.get(bracket), "bracket").multiply(Units.TICKS_PER_GRAM);
                if (floor.compareTo(limit) > 0) {
                    continue;
                }
                BigInteger base = Json.pyInt(prices.get(bracket), "price").max(minimum);
                BigInteger charge = base.add(Exact.ceilDiv(base.multiply(permille), THOUSAND));
                BigInteger carried = limit.subtract(spec.tareWeight());
                if (spec.maxPayload() != null) {
                    carried = carried.min(spec.maxPayload());
                }
                BigInteger count = Bound.fit(weights, carried);
                if (!shrinks) {
                    count = count.min(Bound.fit(volumes, Bound.usable(spec)));
                }
                if (spec.maxItems() != null) {
                    count = count.min(spec.maxItems());
                }
                least = least == null ? charge : least.min(charge);
                byWeight.add(new Offer(charge, carried, spec.quantity()));
                byItems.add(new Offer(charge, count, spec.quantity()));
            }
            if (least != null) {
                cheapest.add(new Stock(least, spec.quantity()));
            }
        }
        BigInteger byCount = leastOfInventory(cheapest, opened);
        BigInteger weightCover = fractionalCover(byWeight, Bound.smallest(weights, placed));
        BigInteger itemCover = fractionalCover(byItems, placed);
        if (byCount == null || weightCover == null || itemCover == null) {
            return null;
        }
        return byCount.max(weightCover).max(itemCover);
    }

    /** The {@code count} smallest of {@code {value repeated quantity}}, summed; null if fewer exist. */
    private static BigInteger leastOfInventory(List<Stock> stock, BigInteger count) {
        List<Stock> ascending = new ArrayList<>(stock);
        ascending.sort(Comparator.comparing(Stock::value));
        BigInteger total = BigInteger.ZERO;
        BigInteger left = count;
        for (Stock entry : ascending) {
            if (left.signum() <= 0) {
                break;
            }
            BigInteger taken = entry.quantity() == null ? left : entry.quantity().min(left);
            total = total.add(entry.value().multiply(taken));
            left = left.subtract(taken);
        }
        return left.signum() > 0 ? null : total;
    }

    /**
     * Least cost covering {@code need} from offers taken fractionally, rounded up; greedy by cost
     * per unit is optimal for one covering constraint. Only the last offer is taken in part, so the
     * total is a whole sum plus one ceiling and no fraction is carried.
     */
    private static BigInteger fractionalCover(List<Offer> offers, BigInteger need) {
        if (need.signum() <= 0) {
            return BigInteger.ZERO;
        }
        List<Offer> ranked = new ArrayList<>(offers.stream().filter(offer -> offer.capacity().signum() > 0).toList());
        ranked.sort((a, b) -> a.cost().multiply(b.capacity()).compareTo(b.cost().multiply(a.capacity())));
        BigInteger total = BigInteger.ZERO;
        BigInteger remaining = need;
        for (Offer offer : ranked) {
            if (offer.quantity() == null || offer.quantity().multiply(offer.capacity()).compareTo(remaining) >= 0) {
                return total.add(Exact.ceilDiv(offer.cost().multiply(remaining), offer.capacity()));
            }
            total = total.add(offer.cost().multiply(offer.quantity()));
            remaining = remaining.subtract(offer.capacity().multiply(offer.quantity()));
        }
        return null;
    }
}
