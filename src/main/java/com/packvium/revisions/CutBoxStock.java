package com.packvium.revisions;

import com.packvium.domain.MadeToMeasure;
import com.packvium.domain.Sides;
import com.packvium.support.CanonicalJson;
import com.packvium.support.JsonValue;
import com.packvium.support.MeasureReading;
import com.packvium.support.SortKey;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Made-to-measure boxes a replan cannot recut. A box that holds a fixed placement was cut for the
 * approved plan, so the revision turns it into a stock container at the size the approved
 * artifact records; new boxes are still cut to measure.
 *
 * <p>Works on a request tree already deep-copied by its caller, and mutates it freely.
 */
final class CutBoxStock {
    private static final List<String> SIDES = List.of("length", "width", "height");

    private CutBoxStock() {
    }

    /** Whether a fixed placement names a made-to-measure container type. O(C + F). */
    static boolean holdsCutBoxes(Map<?, ?> request) {
        if (!(request.get("containers") instanceof List<?> containers)
                || !(request.get("fixed_placements") instanceof List<?> fixed)) {
            return false;
        }
        Map<String, Map<Object, Object>> machines = machines(containers);
        return fixed.stream().anyMatch(entry -> entry instanceof Map<?, ?> placement
                && placement.get("container_type") instanceof String type && machines.containsKey(type));
    }

    /**
     * {@code derived} with every made-to-measure box that holds a fixed placement made a stock
     * container: instance {@code n} of type {@code T}, the {@code n}-th container of type
     * {@code T} in the artifact in result order, becomes {@code T@<revision>#<n>}, a copy of
     * {@code T} without {@code made_to_measure}, quantity 1, at the cut inner and outer size,
     * price and tare, each in ticks, following {@code T}. Its fixed placements move to its
     * instance 1, and {@code T}'s stated quantity loses the boxes taken ({@code T} is dropped at
     * zero). O(C + F + A) for containers, fixed placements and the artifact's containers.
     */
    static Map<Object, Object> stocked(Map<Object, Object> derived, Object artifact, long revision) {
        if (!(derived.get("fixed_placements") instanceof List<?> fixed)
                || !(derived.get("containers") instanceof List<?> containers)) {
            return derived;
        }
        Map<String, Map<Object, Object>> machines = machines(containers);
        Map<String, List<Map<Object, Object>>> stocked = new LinkedHashMap<>();
        Map<String, Map<Object, Object>> named = new LinkedHashMap<>();
        Map<String, List<Object>> cuts = null;
        for (Object raw : fixed) {
            if (!(raw instanceof Map<?, ?> placement) || !(placement.get("container_type") instanceof String machineId)
                    || !machines.containsKey(machineId)) {
                continue;
            }
            Optional<Long> instance = JsonValue.integer(
                    placement.containsKey("container_instance") ? placement.get("container_instance") : 1L);
            String stockId = machineId + "@" + revision + "#" + instance.map(String::valueOf).orElse("None");
            if (!named.containsKey(stockId)) {
                if (cuts == null) {
                    cuts = cutBoxes(artifact);
                }
                Map<Object, Object> box = stockBox(derived, machines.get(machineId), stockId,
                        cutInner(cuts, machineId, instance));
                named.put(stockId, box);
                stocked.computeIfAbsent(machineId, unused -> new ArrayList<>()).add(box);
            }
            Map<Object, Object> entry = mutable(placement);
            entry.put("container_type", stockId);
            entry.put("container_instance", 1L);
            // A stated id named the cut box's instance of the machine, which this request no
            // longer has; admission would refuse it as a mismatch.
            entry.remove("placement_id");
        }
        if (named.isEmpty()) {
            return derived;
        }
        refuseClash(named.keySet(), containers);
        derived.put("containers", rebuilt(containers, stocked));
        return derived;
    }

    private static Map<String, Map<Object, Object>> machines(List<?> containers) {
        Map<String, Map<Object, Object>> machines = new LinkedHashMap<>();
        for (Object entry : containers) {
            if (entry instanceof Map<?, ?> container && container.get("id") instanceof String id
                    && container.get("made_to_measure") != null) {
                machines.put(id, mutable(container));
            }
        }
        return machines;
    }

    /** The first stock name, in code-point order, that a container already has. */
    private static void refuseClash(Iterable<String> names, List<?> containers) {
        String clash = null;
        for (String name : names) {
            boolean taken = containers.stream().anyMatch(entry -> entry instanceof Map<?, ?> container
                    && name.equals(container.get("id")));
            if (taken && (clash == null || SortKey.compareCodePoints(name, clash) < 0)) {
                clash = name;
            }
        }
        if (clash != null) {
            throw new PlanRevisionException("event_conflict",
                    "a container is already named " + CanonicalJson.spelling(clash));
        }
    }

    private static List<Object> rebuilt(List<?> containers, Map<String, List<Map<Object, Object>>> stocked) {
        List<Object> rebuilt = new ArrayList<>();
        for (Object entry : containers) {
            List<Map<Object, Object>> boxes = entry instanceof Map<?, ?> container
                    && container.get("id") instanceof String id ? stocked.getOrDefault(id, List.of()) : List.of();
            if (boxes.isEmpty()) {
                rebuilt.add(entry);
                continue;
            }
            Map<Object, Object> machine = mutable((Map<?, ?>) entry);
            // No stated integer quantity is unlimited inventory, which keeps the type.
            Optional<Long> quantity = machine.get("quantity") == null
                    ? Optional.empty()
                    : JsonValue.integer(machine.get("quantity"));
            if (quantity.isEmpty() || quantity.get() > boxes.size()) {
                quantity.ifPresent(stated -> machine.put("quantity", stated - boxes.size()));
                rebuilt.add(machine);
            }
            rebuilt.addAll(boxes);
        }
        return rebuilt;
    }

    /** Each container type's raw shapes in artifact order; only a selected one is parsed. O(A). */
    private static Map<String, List<Object>> cutBoxes(Object artifact) {
        Map<String, List<Object>> cuts = new LinkedHashMap<>();
        Object work = artifact instanceof Map<?, ?> document ? document.get("work_order") : null;
        Object geometry = artifact instanceof Map<?, ?> document ? document.get("geometry") : null;
        Object orders = work instanceof Map<?, ?> order ? order.get("containers") : null;
        Object shapes = geometry instanceof Map<?, ?> shape ? shape.get("containers") : null;
        if (!(orders instanceof List<?> orderList) || !(shapes instanceof List<?> shapeList)) {
            return cuts;
        }
        int count = Math.min(orderList.size(), shapeList.size());
        for (int index = 0; index < count; index++) {
            if (orderList.get(index) instanceof Map<?, ?> order && order.get("container_type") instanceof String type) {
                cuts.computeIfAbsent(type, unused -> new ArrayList<>()).add(shapeList.get(index));
            }
        }
        return cuts;
    }

    private static long[] cutInner(Map<String, List<Object>> cuts, String machineId, Optional<Long> instance) {
        List<Object> shapes = cuts.getOrDefault(machineId, List.of());
        if (instance.isPresent() && instance.get() >= 1 && instance.get() <= shapes.size()) {
            Object shape = shapes.get((int) (instance.get() - 1));
            return new long[] {artifactTicks(shape, "length"), artifactTicks(shape, "width"),
                artifactTicks(shape, "height")};
        }
        throw new PlanRevisionException("invalid_artifact", "the approved plan holds no " + machineId + " instance "
                + CanonicalJson.spelling(instance.orElse(null)));
    }

    private static long artifactTicks(Object shape, String axis) {
        Object sides = shape instanceof Map<?, ?> box ? box.get("inner_dimensions") : null;
        Object value = sides instanceof Map<?, ?> inner ? inner.get(axis) : null;
        if (value instanceof String text && !text.isEmpty() && text.chars().allMatch(c -> c >= '0' && c <= '9')
                && new BigInteger(text).compareTo(BigInteger.valueOf(CanonicalJson.MAX_EXACT_MAGNITUDE)) <= 0) {
            return Long.parseLong(text);
        }
        throw new PlanRevisionException("invalid_artifact", "a cut box's " + axis + " is not a tick count");
    }

    /** The stock container a cut box becomes, priced as a fabricated box is priced. */
    private static Map<Object, Object> stockBox(Map<Object, Object> request, Map<Object, Object> machine,
            String stockId, long[] inner) {
        Map<?, ?> units = object(request.get("units"), "units", true);
        Object unit = units.get("length") == null ? "mm" : units.get("length");
        if (!(unit instanceof String lengthUnit)) {
            throw new PlanRevisionException("invalid_revision",
                    "a made-to-measure container's units.length is not a string");
        }
        Map<?, ?> spec = object(machine.get("made_to_measure"), "made_to_measure", false);
        Map<?, ?> allowance = object(spec.get("outer_allowance"), "outer_allowance", true);
        long[] outer = new long[3];
        for (int index = 0; index < 3; index++) {
            Object side = allowance.get(SIDES.get(index));
            outer[index] = inner[index] + (side == null
                    ? 0
                    : measure(side, MeasureReading.Kind.LENGTH, lengthUnit, "outer_allowance"));
        }
        BigInteger area = MadeToMeasure.surfaceArea(new Sides(inner[0], inner[1], inner[2]));
        long price = integer(spec.get("cost_per_square_metre_minor"), "cost_per_square_metre_minor");
        Object rate = spec.get("tare_per_square_metre");
        long tareRate = rate == null ? 0 : measure(rate, MeasureReading.Kind.WEIGHT, "g", "tare_per_square_metre");
        Object tare = machine.get("tare_weight");
        long declaredTare = tare == null ? 0 : measure(tare, MeasureReading.Kind.WEIGHT, "g", "tare_weight");
        Map<Object, Object> box = new LinkedHashMap<>();
        machine.forEach((name, value) -> {
            if (!"made_to_measure".equals(name)) {
                box.put(name, PlanRevision.thaw(value));
            }
        });
        box.put("id", stockId);
        box.put("quantity", 1L);
        box.put("inner_dimensions", tickBox(inner));
        box.put("outer_dimensions", tickBox(outer));
        long fee = integer(machine.get("cost_minor"), "cost_minor");
        box.put("cost_minor", safeCost(BigInteger.valueOf(fee).add(MadeToMeasure.perSquareMetre(price, area))));
        Map<Object, Object> tareWeight = new LinkedHashMap<>();
        tareWeight.put("value", BigInteger.valueOf(declaredTare).add(MadeToMeasure.perSquareMetre(tareRate, area))
                .toString());
        tareWeight.put("unit", "ticks");
        box.put("tare_weight", tareWeight);
        return box;
    }

    private static Map<?, ?> object(Object value, String name, boolean optional) {
        if (value == null && optional) {
            return Map.of();
        }
        if (!(value instanceof Map<?, ?> object)) {
            throw new PlanRevisionException("invalid_revision",
                    "a made-to-measure container's " + name + " is not an object");
        }
        return object;
    }

    private static long integer(Object value, String name) {
        return JsonValue.integer(value == null ? 0L : value).orElseThrow(() -> new PlanRevisionException(
                "invalid_revision", "a made-to-measure container's " + name + " is not an integer"));
    }

    private static long measure(Object value, MeasureReading.Kind kind, String unit, String name) {
        if (MeasureReading.verdict(value, kind, unit) != MeasureReading.Verdict.READABLE) {
            throw new PlanRevisionException("invalid_revision",
                    "a made-to-measure container's " + name + " is not a measure");
        }
        return MeasureReading.ticks(value, kind, unit);
    }

    private static Map<Object, Object> tickBox(long[] sides) {
        Map<Object, Object> box = new LinkedHashMap<>();
        for (int index = 0; index < 3; index++) {
            Map<Object, Object> side = new LinkedHashMap<>();
            side.put("value", String.valueOf(sides[index]));
            side.put("unit", "ticks");
            box.put(SIDES.get(index), side);
        }
        return box;
    }

    /**
     * The exact cost, or a refusal in the wording of the admission rule: a cut box larger than its
     * machine's own declared size can pass 2^53 - 1, which JavaScript cannot hold exactly.
     */
    private static long safeCost(BigInteger cost) {
        if (cost.compareTo(BigInteger.valueOf(CanonicalJson.MAX_EXACT_MAGNITUDE)) > 0) {
            throw new PlanRevisionException("invalid_revision",
                    "a made-to-measure container's cost_per_square_metre_minor prices the largest box above "
                            + CanonicalJson.MAX_EXACT_MAGNITUDE);
        }
        return cost.longValueExact();
    }

    @SuppressWarnings("unchecked") // The caller's tree was deep-copied into mutable maps.
    private static Map<Object, Object> mutable(Map<?, ?> object) {
        return (Map<Object, Object>) object;
    }
}
