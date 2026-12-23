package com.packvium.algorithm;

import com.packvium.config.PackingConfig;
import com.packvium.constraint.VolumeReserve;
import com.packvium.domain.Container;
import com.packvium.domain.Item;
import com.packvium.domain.ItemInstance;
import com.packvium.domain.ShapeType;
import com.packvium.unit.Weight;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.function.Function;

/**
 * Lower bounds on the objective vector, and the gap against an incumbent.
 *
 * <p>The mathematics is shared by every Packvium engine. This is a port of the Python
 * implementation, and the test suite checks it against the vectors Python computed for
 * the same inputs.
 *
 * <p>Arithmetic. A container's volume in ticks passes a 64-bit integer well before it reaches a
 * realistic size -- a one-metre cube is 4.1e21 cubic ticks -- so every volume, weight sum,
 * capacity and selected cost here is a {@link BigInteger}. Counts and the two
 * parts-per-million keys return to {@code long} only after the common portable-result ceiling
 * has been checked.
 *
 * <p>What it proves. These bounds relax geometry away entirely, and that is why attaining one is a
 * proof about the packing: every packing the request admits is a solution of the relaxation, so
 * none scores below its optimum, and a validated packing that attains the bound is optimal among
 * them. The proof covers only the rules this library models and only the result's own objective;
 * where the bound is missed, the gap is an upper limit on what a longer search could gain, not a
 * claim that the gain exists.
 *
 * <p>Which instances, and when. The bound is a property of the request: {@code Packer} computes it
 * once per pack through {@link #forRequest}, over every instance the request declares -- fixed
 * placements included -- before the first solver runs, so it never depends on which solver won,
 * how many starts ran or how much of the deadline was left.
 *
 * <p>Complexity. {@code O(n log n + c log c)} time and {@code O(n + c)} space for {@code n}
 * instances and {@code c} container types: one sort of the volumes, one of the weights, one of
 * the container types by cost. No geometry is touched and no candidate position is generated.
 *
 * <p>Package. {@code com.packvium.algorithm} is internal, deliberately: a lower bound is solver
 * machinery, and only the result's {@code optimality} fields carry what it states.
 */
public final class ObjectiveBounds {
    /** Parts per million, the scale keys 3 and 4 of the objective are carried at. */
    public static final long PPM = 1000000;

    /**
     * Every sum in the bound path must stay below this.
     *
     * <p>Declared rather than inherited: PHP's native integers silently become doubles on
     * overflow, JavaScript's stop being exact past 2^53, Python's are unbounded and Rust's
     * {@code i128} wraps. If each refused at its own limit the engines would disagree about
     * which requests are answerable. Keys 3 and 4 multiply a summed volume by {@code PPM}, so
     * {@code 10^30 * 10^6} sits about 170-fold inside {@code i128}.
     */
    public static final BigInteger MAX_BOUND_SUM = new BigInteger("1000000000000000000000000000000");

    /** Largest result integer every binding can carry without changing its value. */
    public static final BigInteger MAX_BOUND_VALUE = BigInteger.valueOf(9007199254740991L);

    /**
     * The objectives a bound is stated for, and where each reads its bounds: the position in
     * {@link #compute}'s default-order vector of each of the objective's own score keys, or the
     * one key only that objective ranks by. {@code lowest_cost} scores cost ahead of the container
     * count, and the permuted vector is still a bound. {@code shipping_cost} and
     * {@code lowest_landed_cost} rank what a carrier bills second, which needs the configuration's
     * dimensional-weight divisor and units as well as the request.
     */
    private static final Map<String, List<KeySource>> OBJECTIVE_ORDERS = Map.of(
            "default", List.of(at(0), at(1), at(2), at(3), at(4)),
            "lowest_cost", List.of(at(0), at(2), at(1), at(3), at(4)),
            "maximum_value", List.of(at(0), Term.VALUE_FORGONE, at(1), at(2), at(3)),
            "open_dimension_height", List.of(at(0), Term.ACHIEVED_HEIGHT, at(1), at(2), at(3)),
            "maximum_volume", List.of(Term.UNPACKED_VOLUME_PPM, at(0), at(1), at(2), at(3)),
            "shipping_cost", List.of(at(0), Term.BILLED_WEIGHT, at(1), at(3), at(4)),
            BilledBounds.LANDED, List.of(at(0), Term.LANDED_CHARGE, at(1), at(3), at(4)));

    /**
     * The keys that only rank packings of equal count and cost: unused volume and stack height.
     */
    private static final Set<KeySource> GEOMETRIC_TIE_BREAKS = Set.of(at(3), at(4));

    /** The objectives whose own key is what a carrier bills. */
    private static final Set<String> BILLED_OBJECTIVES = Set.of("shipping_cost", BilledBounds.LANDED);

    private static final BigInteger BIG_PPM = BigInteger.valueOf(PPM);
    private static final BigInteger LONG_MAX = BigInteger.valueOf(Long.MAX_VALUE);

    /** One instance as the formulas consume it; only {@code maximum_value}'s key reads its value. */
    public record NormalisedInstance(BigInteger volume, long weight, boolean shrinks, long value) {
    }

    /** One container type as the formulas consume it. */
    public record NormalisedContainer(
            BigInteger usable,
            BigInteger inner,
            BigInteger baseArea,
            long height,
            Optional<Long> payload,
            Optional<Long> maxItems,
            Optional<Long> quantity,
            long costMinor) {
    }

    /** Where an objective reads one score key's bound. */
    private sealed interface KeySource permits Position, Term {
    }

    /** A position in {@link #compute}'s default-order vector. */
    private record Position(int index) implements KeySource {
    }

    /** The one key an objective ranks by and the default does not. */
    private enum Term implements KeySource {
        VALUE_FORGONE,
        ACHIEVED_HEIGHT,
        UNPACKED_VOLUME_PPM,
        BILLED_WEIGHT,
        LANDED_CHARGE
    }

    /**
     * The default vector with the intermediates the objective-only keys reuse rather than
     * recompute: the ascending volumes and weights, the shrink flag, the floors and the volume
     * capacity total, empty when unbounded.
     */
    private record Evaluation(long[] vector, List<BigInteger> volumes, List<Long> weights, boolean shrinks,
            List<BigInteger> areas, Optional<BigInteger> capacity) {
    }

    private ObjectiveBounds() {
    }

    private static Position at(int index) {
        return new Position(index);
    }

    /**
     * Refuse a sum past the declared ceiling instead of carrying it further.
     *
     * <p>A structured refusal rather than a number: the alternative is the failure Baldacci et
     * al. document for floating-point bin-packing solvers, a bound that is quietly wrong and
     * carries no signal that it is.
     */
    private static BigInteger guard(BigInteger total, String quantity) {
        if (total.compareTo(MAX_BOUND_SUM) > 0) {
            throw new BoundOverflowException(
                    quantity + " sums past the " + MAX_BOUND_SUM
                            + " ceiling the bound path declares; refusing rather than returning a number"
                            + " no engine can agree on");
        }
        return total;
    }

    /** A capacity total is guarded only when it is a number: an unbounded one is not. */
    private static Optional<BigInteger> guardFinite(Optional<BigInteger> total) {
        total.ifPresent(value -> guard(value, "container capacity"));
        return total;
    }

    /** Refuse a result before PHP or JavaScript can round it on a binding boundary. */
    static long guardOutput(BigInteger value, String quantity) {
        if (value.compareTo(MAX_BOUND_VALUE) > 0) {
            throw new BoundOverflowException(
                    quantity + " bound is " + value + ", above the " + MAX_BOUND_VALUE
                            + " exact portable result ceiling");
        }
        return value.longValue();
    }

    /**
     * The request's bound in {@code objective}'s own score order, without a configuration: a billed
     * objective's bound needs one, so it is withheld here. See
     * {@link #forRequest(List, List, String, PackingConfig)}.
     *
     * @param instances every instance the request declares, fixed placements included
     * @param containers every type the request may open
     */
    public static Optional<long[]> forRequest(List<ItemInstance> instances, List<Container> containers,
            String objective) {
        return forRequest(instances, containers, objective, Optional.empty());
    }

    /**
     * The request's bound in {@code objective}'s own score order, or empty where none is stated.
     *
     * <p>Empty for an objective with no bound, for a billed objective without a dimensional-weight
     * divisor or whose inventory cannot carry, at a price it lists, a packing that attains the
     * unpacked-count bound, for a request with a {@code made_to_measure}
     * container (the unused-volume key would read the machine maximum while the score reads the
     * fabricated box), and for a request past a declared ceiling. The last withholds the bound and
     * nothing else: the pack is still answered, as it was before any bound existed. An objective's
     * own key past the portable ceiling withholds that objective's bound alone. O(c) to refuse,
     * {@link #compute}'s cost otherwise.
     *
     * @param instances every instance the request declares, fixed placements included
     * @param containers every type the request may open
     * @param config the configuration the billed objectives read their divisor and units from
     */
    public static Optional<long[]> forRequest(List<ItemInstance> instances, List<Container> containers,
            String objective, PackingConfig config) {
        return forRequest(instances, containers, objective, Optional.of(config));
    }

    private static Optional<long[]> forRequest(List<ItemInstance> instances, List<Container> containers,
            String objective, Optional<PackingConfig> config) {
        if (!OBJECTIVE_ORDERS.containsKey(objective)
                || containers.stream().anyMatch(container -> container.madeToMeasure().isPresent())) {
            return Optional.empty();
        }
        try {
            List<Billing> billings = BILLED_OBJECTIVES.contains(objective)
                    ? BilledBounds.billingFor(containers, config.orElseThrow(() -> new BoundWithheldException(
                            "a billed objective needs configuration.dimensional_weight_divisor")))
                    : List.of();
            return Optional.of(objectiveVector(normaliseInstances(instances), normaliseContainers(containers),
                    objective, billings));
        } catch (BoundOverflowException | BoundWithheldException withheld) {
            return Optional.empty();
        }
    }

    /**
     * The bound in a covered {@code objective}'s score order, from the numbers
     * {@link #fromNormalised} reads plus each instance's value. Throws
     * {@link BoundOverflowException} where a ceiling withholds it: the one predicate's, or the
     * objective's own key's. {@link #fromNormalised}'s cost plus {@code O(n log L0)} for the value
     * key. A billed objective has no billing here, so its bound is withheld with
     * {@link BoundWithheldException} whenever a container must be opened.
     */
    public static long[] objectiveVector(List<NormalisedInstance> instances, List<NormalisedContainer> containers,
            String objective) {
        return objectiveVector(instances, containers, objective, List.of());
    }

    /**
     * The same bound, with what a carrier can bill each type, in the order of {@code containers}.
     * Throws {@link BoundWithheldException} where a billed objective has no priceable answer to
     * bound. The billed keys add {@code O(n + c b log n + c b log(c b))} for {@code b} brackets per
     * type.
     */
    public static long[] objectiveVector(List<NormalisedInstance> instances, List<NormalisedContainer> containers,
            String objective, List<Billing> billings) {
        List<KeySource> order = OBJECTIVE_ORDERS.get(objective);
        if (order == null) {
            throw new IllegalArgumentException("no bound is stated for objective " + objective);
        }
        Evaluation evaluation = evaluate(instances, containers);
        long[] ordered = new long[order.size()];
        for (int index = 0; index < ordered.length; index++) {
            KeySource source = order.get(index);
            // The interface is sealed to these two, so anything but a position is a term.
            ordered[index] = source instanceof Position position
                    ? evaluation.vector()[position.index()]
                    : objectiveTerm((Term) source, instances, containers, billings, evaluation);
        }
        return ordered;
    }

    /**
     * The bound on the one key an objective ranks by. Each is conditional on the keys before it:
     * the value and height terms hold for every packing that leaves exactly {@code L0} instances
     * behind, and the volume term leads its objective and holds for every packing. No term sorts;
     * the value term selects the {@code L0} smallest values with a bounded heap.
     */
    private static long objectiveTerm(Term term, List<NormalisedInstance> instances,
            List<NormalisedContainer> containers, List<Billing> billings, Evaluation evaluation) {
        long unpacked = evaluation.vector()[0];
        long opened = evaluation.vector()[1];
        return switch (term) {
            case VALUE_FORGONE -> valueForgoneBound(instances, unpacked);
            case ACHIEVED_HEIGHT -> achievedHeightBound(evaluation.volumes(), evaluation.shrinks(),
                    instances.size() - unpacked, evaluation.areas());
            case UNPACKED_VOLUME_PPM -> unpackedVolumeBound(evaluation.volumes(), evaluation.shrinks(),
                    evaluation.capacity());
            case BILLED_WEIGHT -> BilledBounds.billedWeightBound(evaluation.weights(), billings,
                    containers.stream().map(NormalisedContainer::quantity).toList(), unpacked, opened);
            case LANDED_CHARGE -> BilledBounds.landedChargeBound(evaluation.weights(), evaluation.volumes(),
                    evaluation.shrinks(), billings, containers, unpacked, opened);
        };
    }

    /**
     * {@code maximum_value}'s second key: whichever {@code unpacked} instances are left behind,
     * their value is at least that of the {@code unpacked} least valuable. A max-heap keeps the
     * smallest seen so far. O(n log unpacked) time, O(unpacked) space.
     */
    private static long valueForgoneBound(List<NormalisedInstance> instances, long unpacked) {
        if (unpacked <= 0) {
            return 0;
        }
        PriorityQueue<Long> kept = new PriorityQueue<>(Comparator.reverseOrder());
        for (NormalisedInstance instance : instances) {
            kept.add(instance.value());
            if (kept.size() > unpacked) {
                kept.poll();
            }
        }
        BigInteger total = BigInteger.ZERO;
        for (long value : kept) {
            total = total.add(BigInteger.valueOf(value));
        }
        return guardOutput(total, "value forgone");
    }

    /**
     * {@code open_dimension_height}'s second key, the summed tops in ticks. A container holding
     * volume {@code v} on floor {@code A} stands at least {@code v / A} tall, because its
     * placements are disjoint boxes inside {@code A x top}; summed over the opened containers that
     * is at least the placed volume over the widest floor, and the placed volume is at least the
     * {@code placed} smallest. An instance that occupies less than its box breaks the
     * disjoint-boxes step, so the term is dropped. O(n + c).
     */
    private static long achievedHeightBound(List<BigInteger> ascending, boolean shrinks, long placed,
            List<BigInteger> areas) {
        BigInteger widest = areas.stream().reduce(BigInteger.ZERO, BigInteger::max);
        if (shrinks || placed <= 0 || widest.signum() <= 0) {
            return 0;
        }
        return guardOutput(ceilDiv(sum(ascending.subList(0, (int) placed)), widest), "achieved height");
    }

    /**
     * {@code maximum_volume}'s first key: the volume no inventory can hold, as the score's own
     * rounded-up share of the requested volume. The packed volume is at most the summed usable
     * capacity, so at least the rest is left behind whatever the geometry does. Unlimited
     * inventory holds everything, and an instance that occupies less than its box stops nominal
     * volumes summing, so both give 0. The share is at most {@code PPM}. O(n).
     */
    private static long unpackedVolumeBound(List<BigInteger> volumes, boolean shrinks, Optional<BigInteger> capacity) {
        if (shrinks || capacity.isEmpty()) {
            return 0;
        }
        BigInteger requested = sum(volumes);
        if (requested.compareTo(capacity.get()) <= 0) {
            return 0;
        }
        return ceilDiv(requested.subtract(capacity.get()).multiply(BIG_PPM), requested).longValueExact();
    }

    /**
     * Whether {@code score} meets {@code bound} on every key of the objective but the geometric
     * tie-breaks: no search runs for those alone. At most five comparisons, O(1).
     */
    static boolean attainsDecidingKeys(String objective, List<Long> score, long[] bound) {
        List<KeySource> order = OBJECTIVE_ORDERS.get(objective);
        for (int index = 0; index < bound.length; index++) {
            if (!GEOMETRIC_TIE_BREAKS.contains(order.get(index)) && score.get(index) > bound[index]) {
                return false;
            }
        }
        return true;
    }

    /**
     * The {@code optimality} fields one result states against its request's bound, or empty where
     * they are withheld.
     *
     * <p>{@code bound} is in the result's own score order. The prefix runs through the first
     * position the score misses, or is the whole bound when nothing is missed -- the attained case,
     * which carries no gap at all rather than a zero one. A score below its bound means the bound
     * is wrong, and an engine must not publish a claim it has just refuted, so nothing is stated; a
     * gap past the portable result ceiling withholds the statement too. At most five comparisons,
     * O(1).
     */
    public static Optional<Map<String, Object>> statement(List<Long> score, long[] bound) {
        for (int index = 0; index < bound.length; index++) {
            long achieved = score.get(index);
            long least = bound[index];
            if (achieved < least) {
                return Optional.empty();
            }
            if (achieved > least) {
                BigInteger absolute = BigInteger.valueOf(achieved).subtract(BigInteger.valueOf(least));
                if (absolute.compareTo(MAX_BOUND_VALUE) > 0) {
                    return Optional.empty();
                }
                Map<String, Object> fields = new LinkedHashMap<>();
                fields.put("lower_bound", prefix(bound, index + 1));
                fields.put("gap_key", (long) index);
                fields.put("absolute_gap", absolute.longValueExact());
                if (least > 0) {
                    // Unreduced, so the pair reads as (score - bound, bound) by eye.
                    Map<String, Object> relative = new LinkedHashMap<>();
                    relative.put("numerator", absolute.longValueExact());
                    relative.put("denominator", least);
                    fields.put("relative_gap", Collections.unmodifiableMap(relative));
                }
                return Optional.of(fields);
            }
        }
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("lower_bound", prefix(bound, bound.length));
        return Optional.of(fields);
    }

    private static List<Long> prefix(long[] bound, int length) {
        List<Long> prefix = new ArrayList<>(length);
        for (int index = 0; index < length; index++) {
            prefix.add(bound[index]);
        }
        return List.copyOf(prefix);
    }

    /**
     * Every bound for one request, in the default objective's key order.
     *
     * <p>Throws {@link BoundOverflowException} where the one refusal predicate says the request is
     * past a ceiling: the two instance sums and every finite capacity total. Nothing the formulas
     * never form is guarded -- no single type's capacity or cost, no total an unlimited type makes
     * unbounded -- so the same request is refused in every engine.
     *
     * @param instances every quantity-expanded instance the request declares, free and fixed alike
     * @param containers the types the request permits
     */
    public static long[] compute(List<ItemInstance> instances, List<Container> containers) {
        return fromNormalised(normaliseInstances(instances), normaliseContainers(containers));
    }

    private static List<NormalisedInstance> normaliseInstances(List<ItemInstance> instances) {
        List<NormalisedInstance> normalisedInstances = new ArrayList<>(instances.size());
        for (ItemInstance instance : instances) {
            normalisedInstances.add(new NormalisedInstance(
                    instance.item().dimensions().volume(),
                    instance.item().weight().ticks(),
                    occupiesLessThanItsBox(instance.item()),
                    instance.item().value().orElse(0L)));
        }
        return normalisedInstances;
    }

    private static List<NormalisedContainer> normaliseContainers(List<Container> containers) {
        List<NormalisedContainer> normalisedContainers = new ArrayList<>(containers.size());
        for (Container container : containers) {
            normalisedContainers.add(new NormalisedContainer(
                    VolumeReserve.usable(container),
                    container.innerDimensions().volume(),
                    container.innerDimensions().baseArea(),
                    container.innerDimensions().height().ticks(),
                    container.maxPayload().map(Weight::ticks),
                    container.maxItems(),
                    container.quantity(),
                    container.costMinor()));
        }
        return normalisedContainers;
    }

    /**
     * The same bounds, from the numbers the formulas actually consume.
     *
     * <p>This is the shape the shared bounds test data records, so that a
     * port can be held to Python's vectors without first reimplementing a request parser. It
     * takes {@code shrinks} as given rather than deriving it: whether this engine decides that
     * flag correctly for a {@code convex_hull} is asserted separately, in this engine's own
     * tests, so a port cannot pass the arithmetic check by copying a flag it never computes.
     * Each instance's value is not read here.
     */
    public static long[] fromNormalised(List<NormalisedInstance> instances, List<NormalisedContainer> containers) {
        return evaluate(instances, containers).vector();
    }

    private static Evaluation evaluate(List<NormalisedInstance> instances, List<NormalisedContainer> containers) {
        List<BigInteger> volumes = new ArrayList<>(instances.size());
        List<Long> weights = new ArrayList<>(instances.size());
        boolean shrinks = false;
        for (NormalisedInstance instance : instances) {
            volumes.add(instance.volume());
            weights.add(instance.weight());
            shrinks = shrinks || instance.shrinks();
        }
        Collections.sort(volumes);
        Collections.sort(weights);
        int count = instances.size();

        // The one refusal predicate, on the way in: the two instance sums and every finite
        // capacity total. Every later product is bounded by these times `PPM`, so guarding them
        // here makes the rest safe by derivation. The five results are held to the portable
        // ceiling on the way out.
        guard(sum(volumes), "instance volume");
        guard(sumLongs(weights), "instance weight");
        Optional<BigInteger> volumeCapacity = guardFinite(volumeCapacity(containers));
        Optional<BigInteger> payloadCapacity = guardFinite(nativeCapacity(containers, NormalisedContainer::payload));
        Optional<BigInteger> slotCapacity = guardFinite(nativeCapacity(containers, NormalisedContainer::maxItems));

        long unpacked = unpackedBound(volumes, weights, shrinks, count, volumeCapacity, payloadCapacity,
                slotCapacity);
        long placed = count - unpacked;
        long opened = containerBound(volumes, weights, shrinks, placed, containers);
        BigInteger cost = costBound(containers, opened);
        BigInteger unused = unusedVolumeBound(volumes, shrinks, placed, containers, opened);
        BigInteger height = stackHeightBound(volumes, shrinks, placed, containers, opened);
        long[] vector = {
            guardOutput(BigInteger.valueOf(unpacked), "unpacked count"),
            guardOutput(BigInteger.valueOf(opened), "container count"),
            guardOutput(cost, "opening cost"),
            guardOutput(unused, "unused volume"),
            guardOutput(height, "stack height"),
        };
        List<BigInteger> areas = containers.stream().map(NormalisedContainer::baseArea).toList();
        return new Evaluation(vector, volumes, weights, shrinks, areas, volumeCapacity);
    }

    /**
     * Can this item take up less room than its declared dimensions?
     *
     * <p>Three ways, and each breaks the same argument -- that nominal volumes sum to something
     * a solution must carry. A nested item sinks into the one below it; a {@code convex_hull}
     * occupies its hull and leaves the rest of its bounding box free; a {@code compressible}
     * item gives up height under load. Asking the question once, here, is what stops a future
     * fourth shape from reintroducing the same unsoundness silently.
     */
    static boolean occupiesLessThanItsBox(Item item) {
        if (item.nestingHeight().isPresent()) {
            return true;
        }
        return item.shapeType() == ShapeType.CONVEX_HULL || item.shapeType() == ShapeType.COMPRESSIBLE;
    }

    /** {@code L0}: remove the geometry entirely and ask what the declared resources alone forbid. */
    private static long unpackedBound(List<BigInteger> volumes, List<Long> weights, boolean shrinks, int count,
            Optional<BigInteger> volumeCapacity, Optional<BigInteger> payloadCapacity,
            Optional<BigInteger> slotCapacity) {
        long placeable = count;
        if (!shrinks) {
            placeable = Math.min(placeable, fit(volumes, volumeCapacity));
        }
        placeable = Math.min(placeable, fit(longsToBig(weights), payloadCapacity));
        if (slotCapacity.isPresent()) {
            BigInteger slots = slotCapacity.get();
            placeable = Math.min(placeable,
                    slots.compareTo(BigInteger.valueOf(count)) >= 0 ? count : slots.longValueExact());
        }
        return count - placeable;
    }

    /**
     * {@code L1}: grant every container the largest capacity available, which can only
     * understate how many are needed.
     */
    private static long containerBound(List<BigInteger> volumes, List<Long> weights, boolean shrinks, long placed,
            List<NormalisedContainer> containers) {
        if (placed <= 0 || containers.isEmpty()) {
            return 0;
        }
        long bound = 1;
        int taken = (int) placed;
        if (!shrinks) {
            BigInteger largest = BigInteger.ZERO;
            for (NormalisedContainer container : containers) {
                largest = largest.max(container.usable());
            }
            if (largest.signum() > 0) {
                bound = Math.max(bound, saturate(ceilDiv(sum(volumes.subList(0, taken)), largest)));
            }
        }
        Optional<Long> largestPayload = finiteMax(containers, NormalisedContainer::payload);
        if (largestPayload.isPresent() && largestPayload.get() > 0) {
            BigInteger totalWeight = sumLongs(weights.subList(0, taken));
            bound = Math.max(bound, saturate(ceilDiv(totalWeight, BigInteger.valueOf(largestPayload.get()))));
        }
        Optional<Long> largestSlots = finiteMax(containers, NormalisedContainer::maxItems);
        if (largestSlots.isPresent() && largestSlots.get() > 0) {
            // `(placed - 1) / slots + 1` is the ceiling without the `placed + slots - 1`
            // intermediate, which overflows for a slot limit near the top of the range.
            bound = Math.max(bound, (placed - 1) / largestSlots.get() + 1);
        }
        return bound;
    }

    /**
     * {@code L2}: at least {@code L1} containers open, each costing at least the cheapest the
     * inventory still holds.
     *
     * <p>The types are sorted by cost once and taken greedily, {@code min(quantity, still needed)}
     * of each: the sum of the {@code L1} cheapest per-unit entries without building that multiset,
     * {@code O(c log c)}. Ties in cost cannot change the sum.
     */
    private static BigInteger costBound(List<NormalisedContainer> containers, long opened) {
        if (opened <= 0) {
            return BigInteger.ZERO;
        }
        List<NormalisedContainer> cheapestFirst = new ArrayList<>(containers);
        cheapestFirst.sort(Comparator.comparingLong(NormalisedContainer::costMinor));
        long remaining = opened;
        BigInteger selected = BigInteger.ZERO;
        for (NormalisedContainer container : cheapestFirst) {
            if (remaining == 0) {
                break;
            }
            long repeat = container.quantity().map(quantity -> Math.min(quantity, opened)).orElse(opened);
            long take = Math.min(repeat, remaining);
            selected = selected.add(BigInteger.valueOf(container.costMinor()).multiply(BigInteger.valueOf(take)));
            remaining -= take;
        }
        guard(selected, "opening cost");
        return selected;
    }

    /**
     * {@code L3}: the fill is largest when every container is the smallest available and holds
     * the greatest volume that could be placed at all.
     */
    private static BigInteger unusedVolumeBound(List<BigInteger> volumes, boolean shrinks, long placed,
            List<NormalisedContainer> containers, long opened) {
        if (shrinks || opened <= 0 || containers.isEmpty()) {
            return BigInteger.ZERO;
        }
        BigInteger smallest = null;
        for (NormalisedContainer container : containers) {
            if (smallest == null || container.inner().compareTo(smallest) < 0) {
                smallest = container.inner();
            }
        }
        if (smallest.signum() <= 0) {
            return BigInteger.ZERO;
        }
        BigInteger largestPlaced = placed > 0
                ? sum(volumes.subList(volumes.size() - (int) placed, volumes.size()))
                : BigInteger.ZERO;
        BigInteger filled = ceilDiv(largestPlaced.multiply(BIG_PPM), smallest);
        BigInteger bigOpened = BigInteger.valueOf(opened);
        BigInteger maximum = bigOpened.multiply(BIG_PPM).subtract(bigOpened.subtract(BigInteger.ONE));
        if (filled.compareTo(maximum) >= 0) {
            return BigInteger.ZERO;
        }
        return maximum.subtract(filled);
    }

    /**
     * {@code L4}: the volume that must be placed has to stand at least as tall as itself spread
     * across the widest floor available, in the tallest container available.
     *
     * <p>The {@code L1 - 1} correction is the exact worst-case difference between a sum of
     * floors and the floor of a sum, not a cautionary fudge: the objective floors each
     * container's ratio before summing.
     */
    private static BigInteger stackHeightBound(List<BigInteger> volumes, boolean shrinks, long placed,
            List<NormalisedContainer> containers, long opened) {
        if (shrinks || opened <= 0 || containers.isEmpty()) {
            return BigInteger.ZERO;
        }
        BigInteger widest = null;
        long tallest = Long.MIN_VALUE;
        for (NormalisedContainer container : containers) {
            widest = widest == null ? container.baseArea() : widest.max(container.baseArea());
            tallest = Math.max(tallest, container.height());
        }
        if (widest.signum() <= 0 || tallest <= 0) {
            return BigInteger.ZERO;
        }
        BigInteger required = BigInteger.ZERO;
        if (placed > 0) {
            BigInteger total = sum(volumes.subList(0, (int) placed));
            if (total.signum() > 0) {
                required = ceilDiv(total, widest);
            }
        }
        BigInteger ratio = required.multiply(BIG_PPM).divide(BigInteger.valueOf(tallest));
        BigInteger correction = BigInteger.valueOf(opened - 1);
        if (ratio.compareTo(correction) <= 0) {
            return BigInteger.ZERO;
        }
        return ratio.subtract(correction);
    }

    /**
     * {@code Sum of usable * quantity}, or empty for an unbounded total.
     *
     * <p>A container with no usable volume adds nothing however many of it there are, which is
     * why an unlimited quantity only makes the total unbounded when the type actually holds
     * something.
     */
    private static Optional<BigInteger> volumeCapacity(List<NormalisedContainer> containers) {
        BigInteger total = BigInteger.ZERO;
        for (NormalisedContainer container : containers) {
            if (container.quantity().isEmpty()) {
                if (container.usable().signum() > 0) {
                    return Optional.empty();
                }
                continue;
            }
            total = total.add(container.usable().multiply(BigInteger.valueOf(container.quantity().get())));
        }
        return Optional.of(total);
    }

    /** {@code Sum of limit * quantity}, or empty when any limit or inventory is undeclared. */
    private static Optional<BigInteger> nativeCapacity(List<NormalisedContainer> containers,
            Function<NormalisedContainer, Optional<Long>> limit) {
        BigInteger total = BigInteger.ZERO;
        for (NormalisedContainer container : containers) {
            Optional<Long> value = limit.apply(container);
            if (value.isEmpty()) {
                return Optional.empty();
            }
            if (container.quantity().isEmpty()) {
                if (value.get() > 0) {
                    return Optional.empty();
                }
                continue;
            }
            total = total.add(BigInteger.valueOf(value.get()).multiply(BigInteger.valueOf(container.quantity().get())));
        }
        return Optional.of(total);
    }

    /** The largest {@code n} such that the {@code n} smallest values sum to at most the capacity. */
    private static long fit(List<BigInteger> ascending, Optional<BigInteger> capacity) {
        if (capacity.isEmpty()) {
            return ascending.size();
        }
        BigInteger used = BigInteger.ZERO;
        for (int taken = 0; taken < ascending.size(); taken++) {
            used = used.add(ascending.get(taken));
            if (used.compareTo(capacity.get()) > 0) {
                return taken;
            }
        }
        return ascending.size();
    }

    /**
     * The largest declared limit, or empty if any type declares none.
     *
     * <p>One unlimited type makes the maximum unbounded and every term conditioned on it
     * vacuous, which is why this collapses to empty rather than ignoring the gap.
     */
    private static Optional<Long> finiteMax(List<NormalisedContainer> containers,
            Function<NormalisedContainer, Optional<Long>> limit) {
        Long best = null;
        for (NormalisedContainer container : containers) {
            Optional<Long> value = limit.apply(container);
            if (value.isEmpty()) {
                return Optional.empty();
            }
            best = best == null ? value.get() : Math.max(best, value.get());
        }
        return Optional.ofNullable(best);
    }

    /** Ceiling of a non-negative quotient; zero stays zero. */
    private static BigInteger ceilDiv(BigInteger numerator, BigInteger denominator) {
        if (numerator.signum() == 0) {
            return BigInteger.ZERO;
        }
        return numerator.subtract(BigInteger.ONE).add(denominator).divide(denominator);
    }

    /**
     * PHP's {@code (int)} on an over-wide decimal string saturates at the native maximum, which
     * the output guard then refuses; saturating here keeps that refusal and its message.
     */
    private static long saturate(BigInteger value) {
        return value.compareTo(LONG_MAX) > 0 ? Long.MAX_VALUE : value.longValue();
    }

    private static BigInteger sum(List<BigInteger> values) {
        BigInteger total = BigInteger.ZERO;
        for (BigInteger value : values) {
            total = total.add(value);
        }
        return total;
    }

    private static BigInteger sumLongs(List<Long> values) {
        BigInteger total = BigInteger.ZERO;
        long running = 0;
        for (long value : values) {
            // Native while exact; the switch happens on the addend that would have wrapped.
            long next = running + value;
            if (((running ^ next) & (value ^ next)) < 0) {
                total = total.add(BigInteger.valueOf(running));
                next = value;
            }
            running = next;
        }
        return total.add(BigInteger.valueOf(running));
    }

    private static List<BigInteger> longsToBig(List<Long> values) {
        List<BigInteger> big = new ArrayList<>(values.size());
        for (long value : values) {
            big.add(BigInteger.valueOf(value));
        }
        return big;
    }
}
