package com.packvium.validation;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * The optimality bound and gap, recomputed from the request: {@code optimality.lower_bound} is the
 * recomputed prefix, the gap agrees with it and the score, no score falls below it, and
 * {@code optimal} / {@code proven_optimal} are claimed only by attainment.
 *
 * <p>The reference's own copy of the bound formulas and their one refusal predicate, shared with
 * nothing in this engine ({@code com.packvium.algorithm.ObjectiveBounds} is what it checks). Exact
 * at any size: every value is a {@link BigInteger}, and a quantity of a million is one run of
 * values, not a million entries. O(t log t + c log c) for {@code t} item types and {@code c}
 * container types, O(t + c) memory, once per result.
 */
final class Bound {
    /**
     * Where each covered objective reads {@code (L0, L1, L2, L3, L4)} in its own score order, a
     * named term standing for the one key only that objective ranks by.
     */
    private static final Map<String, List<Key>> ORDERS = Map.of(
            "default", List.of(at(0), at(1), at(2), at(3), at(4)),
            "lowest_cost", List.of(at(0), at(2), at(1), at(3), at(4)),
            "maximum_value", List.of(at(0), term("value_forgone"), at(1), at(2), at(3)),
            "open_dimension_height", List.of(at(0), term("achieved_height"), at(1), at(2), at(3)),
            "maximum_volume", List.of(term("unpacked_volume_ppm"), at(0), at(1), at(2), at(3)),
            "shipping_cost", List.of(at(0), term("billed_weight"), at(1), at(3), at(4)),
            "lowest_landed_cost", List.of(at(0), term("landed_charge"), at(1), at(3), at(4)));
    /** The objectives whose own key is what a carrier bills. */
    private static final Set<String> BILLED = Set.of("shipping_cost", "lowest_landed_cost");
    private static final BigInteger MAX_BOUND_SUM = BigInteger.TEN.pow(30);
    private static final BigInteger MAX_BOUND_VALUE = BigInteger.valueOf(9007199254740991L);
    private static final BigInteger SCORE_SCALE = BigInteger.valueOf(1_000_000);
    private static final List<String> GAP_FIELDS = List.of("gap_key", "absolute_gap", "relative_gap");

    private Bound() {
    }

    /** One score position: a bound entry by index, or the named term when {@code term} is set. */
    private record Key(int position, String term) {
    }

    /** The request as the bound reads it: runs sorted ascending, and every container type. */
    private record Inputs(List<Run> volumes, List<Run> weights, boolean shrinks, List<Type> types) {
    }

    private static Key at(int position) {
        return new Key(position, null);
    }

    private static Key term(String name) {
        return new Key(-1, name);
    }

    /** Values sorted ascending, each with how many instances carry it. */
    record Run(BigInteger value, BigInteger count) {
    }

    /** One container type as the bound reads it, null wherever the request sets no limit. */
    private record Type(BigInteger innerVolume, BigInteger baseArea, BigInteger height, BigInteger usable,
            BigInteger costMinor, BigInteger payload, BigInteger maxItems, BigInteger quantity) {
    }

    /** The first position where the score leaves the bound, and whether it is above (1) or below (-1). */
    private record Departure(int key, int sign) {
    }

    /** The bound in the objective's score order, or null with the reason none is stated. */
    private record Stated(List<BigInteger> bound, String withheld) {
    }

    /** The reference's {@code _check_optimality_bound}. Absence of the field is never an issue. */
    static void check(Object request, Object result, Ordered<ItemSpec> items, Ordered<ContainerSpec> containers,
            List<BigInteger> score, List<ResultIssue> issues) {
        Object fact = Json.at(result, "optimality");
        Stated stated = stated(request, Json.at(result, "status"), items, containers);
        List<BigInteger> bound = stated.bound();
        Departure departure = bound == null ? null : departure(score, bound);
        boolean below = departure != null && departure.sign() < 0;
        if (below) {
            int key = departure.key();
            issues.add(new ResultIssue("score_below_bound",
                    "score[" + key + "] is " + score.get(key) + ", below its lower bound " + bound.get(key)));
        }
        Object emitted = Json.get(fact, "lower_bound");
        if (emitted != null && departure != null
                && score.get(departure.key()).subtract(bound.get(departure.key())).compareTo(MAX_BOUND_VALUE) > 0) {
            issues.add(new ResultIssue("optimality_gap_mismatch", "the gap exceeds the portable result ceiling"));
        }
        List<BigInteger> counts = emitted == null ? null : wellFormed(emitted);
        if (emitted == null) {
            if (reportsGap(fact)) {
                issues.add(new ResultIssue("optimality_gap_mismatch", "a gap is reported without lower_bound"));
            }
        } else if (counts == null) {
            issues.add(new ResultIssue("optimality_bound_mismatch",
                    "lower_bound must be a list of 1 to 5 non-negative integers"));
        } else if (bound == null) {
            issues.add(new ResultIssue("optimality_bound_mismatch",
                    "lower_bound is reported where no bound is stated: " + stated.withheld()));
        } else if (below) {
            issues.add(new ResultIssue("optimality_bound_mismatch",
                    "lower_bound is reported for a score below the recomputed bound"));
        } else {
            checkReported(counts, score, bound, departure, fact, issues);
        }
        boolean attained = bound != null && departure == null;
        checkClaims(result, fact, attained, counts != null && counts.equals(score), issues);
    }

    /** {@code [L0, L1, L2, L3, L4]}, or null where the one refusal predicate withholds the bound. */
    private static List<BigInteger> lowerBound(List<Run> volumes, List<Run> weights, boolean shrinks,
            List<Type> containers) {
        List<BigInteger> quantities = column(containers, Type::quantity);
        List<BigInteger> guarded = new ArrayList<>(List.of(sum(volumes), sum(weights)));
        guarded.add(capacityTotal(column(containers, Type::usable), quantities));
        guarded.add(capacityTotal(column(containers, Type::payload), quantities));
        guarded.add(capacityTotal(column(containers, Type::maxItems), quantities));
        if (guarded.stream().anyMatch(total -> total != null && total.compareTo(MAX_BOUND_SUM) > 0)) {
            return null;
        }
        BigInteger count = count(volumes);
        BigInteger placeable = BigInteger.ZERO;
        if (!containers.isEmpty()) {
            placeable = count;
            if (!shrinks) {
                placeable = placeable.min(fit(volumes, guarded.get(2)));
            }
            placeable = placeable.min(fit(weights, guarded.get(3)));
            if (guarded.get(4) != null) {
                placeable = placeable.min(guarded.get(4));
            }
        }
        BigInteger opened = containerBound(volumes, weights, shrinks, placeable, containers);
        List<BigInteger> bound = List.of(count.subtract(placeable), opened, costBound(containers, opened),
                unusedBound(volumes, shrinks, placeable, containers, opened),
                heightBound(volumes, shrinks, placeable, containers, opened));
        return bound.stream().anyMatch(value -> value.compareTo(MAX_BOUND_VALUE) > 0) ? null : bound;
    }

    private static Stated stated(Object request, Object status, Ordered<ItemSpec> items,
            Ordered<ContainerSpec> containers) {
        Object name = Json.field(Json.field(request, "configuration", Map.of()), "objective", "default");
        List<Key> order = name instanceof String text ? ORDERS.get(text) : null;
        if (order == null) {
            return new Stated(null, "objective " + PyFormat.repr(name) + " has no bound");
        }
        if (containers.values().stream().anyMatch(spec -> spec.madeToMeasure() != null)) {
            return new Stated(null, "a container is made to measure");
        }
        if (Json.isText(status, "infeasible")) {
            return new Stated(null, "status is 'infeasible'");
        }
        if (Json.isText(status, "invalid_result")) {
            return new Stated(null, "status is 'invalid_result'");
        }
        Inputs inputs = inputs(items, containers);
        List<BigInteger> bound = lowerBound(inputs.volumes(), inputs.weights(), inputs.shrinks(), inputs.types());
        if (bound == null) {
            return new Stated(null, "the request is past a declared ceiling");
        }
        BigInteger billed = null;
        if (BILLED.contains(name)) {
            billed = BilledTerm.of((String) name, Json.field(request, "configuration", Map.of()),
                    containers.values(), inputs.volumes(), inputs.weights(), inputs.shrinks(), bound);
            if (billed == null) {
                return new Stated(null, "no priceable inventory carries a packing that attains the count bound");
            }
        }
        List<BigInteger> ordered = new ArrayList<>(order.size());
        for (Key key : order) {
            ordered.add(key.term() == null ? bound.get(key.position())
                    : billed != null ? billed
                    : objectiveTerm(key.term(), items, inputs, bound.get(0)));
        }
        if (ordered.stream().anyMatch(value -> value.compareTo(MAX_BOUND_VALUE) > 0)) {
            return new Stated(null, "the " + name + " key is past the portable ceiling");
        }
        return new Stated(ordered, "");
    }

    /**
     * The key only one objective ranks by, each conditional on {@code L0} like the five: the least
     * value forgone and the least summed top of a packing leaving {@code unpacked} behind, and the
     * least unpacked share of requested volume any packing scores. O(t log t + c).
     */
    private static BigInteger objectiveTerm(String name, Ordered<ItemSpec> items, Inputs inputs,
            BigInteger unpacked) {
        if (name.equals("value_forgone")) {
            return smallest(valueRuns(items), unpacked);
        }
        if (inputs.shrinks()) {
            return BigInteger.ZERO;
        }
        List<Run> volumes = inputs.volumes();
        if (name.equals("achieved_height")) {
            BigInteger placed = count(volumes).subtract(unpacked);
            List<BigInteger> floors = positive(column(inputs.types(), Type::baseArea));
            return placed.signum() > 0 && !floors.isEmpty()
                    ? Exact.ceilDiv(smallest(volumes, placed), maximum(floors)) : BigInteger.ZERO;
        }
        BigInteger requested = sum(volumes);
        BigInteger capacity = capacityTotal(column(inputs.types(), Type::usable),
                column(inputs.types(), Type::quantity));
        if (requested.signum() == 0 || capacity == null) {
            return BigInteger.ZERO;
        }
        return Exact.ceilDiv(requested.subtract(capacity).max(BigInteger.ZERO).multiply(SCORE_SCALE), requested);
    }

    /** Each item type's value, an absent or zero one as 0, sorted ascending (stable). */
    private static List<Run> valueRuns(Ordered<ItemSpec> items) {
        List<Run> values = new ArrayList<>();
        for (ItemSpec spec : items.values()) {
            BigInteger value = Json.truthy(spec.value()) ? Json.integer(spec.value(), "value") : BigInteger.ZERO;
            values.add(new Run(value, Json.integer(spec.quantity(), "quantity")));
        }
        values.sort(Comparator.comparing(Run::value));
        return values;
    }

    /** The request as the bound reads it, every instance (fixed ones included) and every type, bounded. */
    private static Inputs inputs(Ordered<ItemSpec> items, Ordered<ContainerSpec> containers) {
        List<Run> volumes = new ArrayList<>();
        List<Run> weights = new ArrayList<>();
        boolean shrinks = false;
        for (ItemSpec spec : items.values()) {
            BigInteger quantity = Json.integer(spec.quantity(), "quantity");
            List<BigInteger> sides = spec.dimensions();
            volumes.add(new Run(sides.get(0).multiply(sides.get(1)).multiply(sides.get(2)), quantity));
            weights.add(new Run(spec.weight(), quantity));
            shrinks = shrinks || quantity.signum() > 0 && (spec.nestingHeight() != null || spec.isConvexHull()
                    || Json.isText(spec.shapeType(), "compressible"));
        }
        List<Type> types = new ArrayList<>();
        for (ContainerSpec spec : containers.values()) {
            types.add(new Type(spec.volume(), spec.inner().get(0).multiply(spec.inner().get(1)), spec.inner().get(2),
                    usable(spec), spec.costMinor(), spec.maxPayload(), spec.maxItems(), spec.quantity()));
        }
        Comparator<Run> byValue = Comparator.comparing(Run::value);
        volumes.sort(byValue);
        weights.sort(byValue);
        return new Inputs(volumes, weights, shrinks, types);
    }

    /** The inner volume less the void-fill reserve, rounded as the score rounds it. */
    static BigInteger usable(ContainerSpec spec) {
        BigInteger volume = spec.volume();
        BigInteger scaled = ContainerCheck.ratioPpm(spec.voidFillReserveRatio());
        BigInteger reserved = Exact.floorDiv(volume, SCORE_SCALE).multiply(scaled)
                .add(Exact.floorDiv(Exact.mod(volume, SCORE_SCALE).multiply(scaled), SCORE_SCALE));
        return volume.subtract(reserved);
    }

    private static List<BigInteger> column(List<Type> containers, Function<Type, BigInteger> field) {
        List<BigInteger> values = new ArrayList<>(containers.size());
        containers.forEach(container -> values.add(field.apply(container)));
        return values;
    }

    private static BigInteger sum(List<Run> runs) {
        BigInteger total = BigInteger.ZERO;
        for (Run run : runs) {
            total = total.add(run.value().multiply(run.count()));
        }
        return total;
    }

    static BigInteger count(List<Run> runs) {
        BigInteger total = BigInteger.ZERO;
        for (Run run : runs) {
            total = total.add(run.count());
        }
        return total;
    }

    /** How many of the smallest values sum to at most {@code capacity}; all of them when unlimited. */
    static BigInteger fit(List<Run> runs, BigInteger capacity) {
        if (capacity == null) {
            return count(runs);
        }
        if (capacity.signum() < 0) {
            return BigInteger.ZERO;
        }
        BigInteger taken = BigInteger.ZERO;
        BigInteger used = BigInteger.ZERO;
        for (Run run : runs) {
            BigInteger room = run.value().signum() == 0 ? run.count()
                    : run.count().min(Exact.floorDiv(capacity.subtract(used), run.value()));
            taken = taken.add(room);
            used = used.add(run.value().multiply(room));
            if (room.compareTo(run.count()) < 0) {
                break;
            }
        }
        return taken;
    }

    /** The sum of the {@code count} smallest values. */
    static BigInteger smallest(List<Run> runs, BigInteger count) {
        BigInteger total = BigInteger.ZERO;
        BigInteger left = count;
        for (Run run : runs) {
            if (left.signum() <= 0) {
                break;
            }
            BigInteger taken = run.count().min(left);
            total = total.add(run.value().multiply(taken));
            left = left.subtract(taken);
        }
        return total;
    }

    private static BigInteger largest(List<Run> runs, BigInteger count) {
        List<Run> descending = new ArrayList<>(runs);
        Collections.reverse(descending);
        return smallest(descending, count);
    }

    /** {@code Sum value * quantity}, or null when unbounded; a type that holds nothing adds 0. */
    private static BigInteger capacityTotal(List<BigInteger> values, List<BigInteger> quantities) {
        BigInteger total = BigInteger.ZERO;
        for (int index = 0; index < values.size(); index++) {
            BigInteger value = values.get(index);
            BigInteger quantity = quantities.get(index);
            if (value == null) {
                return null;
            }
            if (quantity == null) {
                if (value.signum() > 0) {
                    return null;
                }
                continue;
            }
            total = total.add(value.multiply(quantity));
        }
        return total;
    }

    /** {@code L1}, given {@code L0}: the largest capacity of every kind granted to every container. */
    private static BigInteger containerBound(List<Run> volumes, List<Run> weights, boolean shrinks, BigInteger placed,
            List<Type> containers) {
        if (placed.signum() <= 0 || containers.isEmpty()) {
            return BigInteger.ZERO;
        }
        BigInteger bound = BigInteger.ONE;
        BigInteger largestVolume = maximum(column(containers, Type::usable));
        if (!shrinks && largestVolume.signum() > 0) {
            bound = bound.max(Exact.ceilDiv(smallest(volumes, placed), largestVolume));
        }
        List<BigInteger> payloads = column(containers, Type::payload);
        if (!payloads.contains(null)) {
            BigInteger largestPayload = maximum(payloads);
            if (largestPayload.signum() > 0) {
                bound = bound.max(Exact.ceilDiv(smallest(weights, placed), largestPayload));
            }
        }
        List<BigInteger> slots = column(containers, Type::maxItems);
        if (!slots.contains(null)) {
            BigInteger largestSlots = maximum(slots);
            if (largestSlots.signum() > 0) {
                bound = bound.max(Exact.ceilDiv(placed, largestSlots));
            }
        }
        return bound;
    }

    /** {@code L2}: the {@code opened} cheapest containers the inventory holds, greedily by cost (stable). */
    private static BigInteger costBound(List<Type> containers, BigInteger opened) {
        List<Type> cheapestFirst = new ArrayList<>(containers);
        cheapestFirst.sort(Comparator.comparing(Type::costMinor));
        BigInteger total = BigInteger.ZERO;
        BigInteger left = opened;
        for (Type container : cheapestFirst) {
            if (left.signum() <= 0) {
                break;
            }
            BigInteger taken = container.quantity() == null ? left : container.quantity().min(left);
            total = total.add(container.costMinor().multiply(taken));
            left = left.subtract(taken);
        }
        return total;
    }

    /** {@code L3}: the summed per-container ppm, less the {@code opened - 1} the ceilings can lose. */
    private static BigInteger unusedBound(List<Run> volumes, boolean shrinks, BigInteger placed,
            List<Type> containers, BigInteger opened) {
        List<BigInteger> inner = positive(column(containers, Type::innerVolume));
        if (opened.signum() <= 0 || shrinks || inner.isEmpty()) {
            return BigInteger.ZERO;
        }
        BigInteger smallestInner = inner.stream().reduce(BigInteger::min).orElseThrow();
        BigInteger filled = Exact.ceilDiv(largest(volumes, placed).multiply(SCORE_SCALE), smallestInner);
        return opened.multiply(SCORE_SCALE).subtract(filled).subtract(opened.subtract(BigInteger.ONE))
                .max(BigInteger.ZERO);
    }

    /**
     * {@code L4}: the placed volume over the widest floor, in the tallest container, less the
     * {@code opened - 1} the per-container floors can lose.
     */
    private static BigInteger heightBound(List<Run> volumes, boolean shrinks, BigInteger placed,
            List<Type> containers, BigInteger opened) {
        List<BigInteger> floors = positive(column(containers, Type::baseArea));
        List<BigInteger> heights = positive(column(containers, Type::height));
        if (opened.signum() <= 0 || shrinks || floors.isEmpty() || heights.isEmpty()) {
            return BigInteger.ZERO;
        }
        BigInteger required = Exact.ceilDiv(smallest(volumes, placed), maximum(floors));
        return Exact.floorDiv(required.multiply(SCORE_SCALE), maximum(heights))
                .subtract(opened.subtract(BigInteger.ONE)).max(BigInteger.ZERO);
    }

    private static BigInteger maximum(List<BigInteger> values) {
        return values.stream().reduce(BigInteger::max).orElseThrow();
    }

    private static List<BigInteger> positive(List<BigInteger> values) {
        return values.stream().filter(value -> value != null && value.signum() > 0).toList();
    }

    /** Lexicographic: each bound holds only over packings attaining the ones before it. */
    private static Departure departure(List<BigInteger> score, List<BigInteger> bound) {
        int shared = Math.min(score.size(), bound.size());
        for (int index = 0; index < shared; index++) {
            int order = score.get(index).compareTo(bound.get(index));
            if (order != 0) {
                return new Departure(index, order);
            }
        }
        return null;
    }

    /** {@code lower_bound} as counts when it is a list of 1 to 5 non-negative integers, else null. */
    private static List<BigInteger> wellFormed(Object emitted) {
        if (!Json.isList(emitted)) {
            return null;
        }
        List<?> values = (List<?>) emitted;
        if (values.isEmpty() || values.size() > 5) {
            return null;
        }
        List<BigInteger> counts = new ArrayList<>(values.size());
        for (Object value : values) {
            BigInteger count = Json.strictInt(value);
            if (count == null || count.signum() < 0) {
                return null;
            }
            counts.add(count);
        }
        return counts;
    }

    private static boolean reportsGap(Object fact) {
        return GAP_FIELDS.stream().anyMatch(name -> Json.get(fact, name) != null);
    }

    /** {@code lower_bound} is the recomputed prefix, and the gap agrees with it and the score. */
    private static void checkReported(List<BigInteger> emitted, List<BigInteger> score, List<BigInteger> bound,
            Departure departure, Object fact, List<ResultIssue> issues) {
        List<BigInteger> prefix = bound.subList(0, Math.min(emitted.size(), bound.size()));
        if (!emitted.equals(prefix)) {
            issues.add(new ResultIssue("optimality_bound_mismatch",
                    "reported " + PyFormat.intList(emitted) + ", recomputed " + PyFormat.intList(prefix)));
        }
        int length = bound.size();
        BigInteger gapKey = null;
        BigInteger absolute = null;
        List<BigInteger> relative = null;
        if (departure != null) {
            int key = departure.key();
            length = key + 1;
            gapKey = BigInteger.valueOf(key);
            absolute = score.get(key).subtract(bound.get(key));
            relative = bound.get(key).signum() == 0 ? null : List.of(absolute, bound.get(key));
        }
        if (emitted.size() != length) {
            issues.add(new ResultIssue("optimality_gap_mismatch",
                    "lower_bound has " + emitted.size() + " entries, expected " + length));
        }
        expectCount(fact, "gap_key", gapKey, issues);
        expectCount(fact, "absolute_gap", absolute, issues);
        expectRelative(fact, relative, issues);
    }

    private static void expectCount(Object fact, String name, BigInteger expected, List<ResultIssue> issues) {
        Object actual = Json.get(fact, name);
        boolean matches = expected == null ? actual == null : expected.equals(Json.strictInt(actual));
        if (!matches) {
            issues.add(new ResultIssue("optimality_gap_mismatch",
                    name + " should be " + (expected == null ? "absent" : expected.toString())));
        }
    }

    private static void expectRelative(Object fact, List<BigInteger> expected, List<ResultIssue> issues) {
        Object actual = Json.get(fact, "relative_gap");
        boolean matches = expected == null ? actual == null
                : Json.isDict(actual) && Json.dict(actual).size() == 2
                        && expected.get(0).equals(Json.strictInt(Json.get(actual, "numerator")))
                        && expected.get(1).equals(Json.strictInt(Json.get(actual, "denominator")));
        if (!matches) {
            issues.add(new ResultIssue("optimality_gap_mismatch", "relative_gap should be "
                    + (expected == null ? "absent" : expected.get(0) + "/" + expected.get(1))));
        }
    }

    /** The one route to {@code optimal}: a complete result that attains the recomputed bound. */
    private static void checkClaims(Object result, Object fact, boolean attained, boolean claimsAttainment,
            List<ResultIssue> issues) {
        Object status = Json.at(result, "status");
        boolean complete = Json.truthy(Json.at(result, "complete"));
        if (Json.isText(status, "optimal") && !(complete && attained)) {
            issues.add(new ResultIssue("result_fact_mismatch",
                    "status 'optimal' requires a complete result that attains the recomputed lower bound"));
        }
        if (Json.isText(status, "feasible") && complete && claimsAttainment) {
            issues.add(new ResultIssue("result_fact_mismatch",
                    "status is 'feasible', but the result attains its lower_bound; expected 'optimal'"));
        }
        if (Json.isText(Json.get(fact, "code"), "proven_optimal") && !claimsAttainment) {
            issues.add(new ResultIssue("unproven_optimality_claim",
                    "optimality.code is 'proven_optimal' without an attained lower_bound"));
        }
    }
}
