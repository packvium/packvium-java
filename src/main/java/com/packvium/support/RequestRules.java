package com.packvium.support;

import com.packvium.domain.FlatBag;
import com.packvium.domain.HullShape;
import com.packvium.domain.MadeToMeasure;
import com.packvium.domain.Rotation;
import com.packvium.domain.Sides;
import com.packvium.serialization.InvalidRequestException;
import com.packvium.support.MeasureReading.Kind;
import com.packvium.support.MeasureReading.Verdict;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * The request schema's rules, walked over the decoded JSON before any model is built.
 *
 * <p>The first violation wins, in the order every engine follows -- units, output, currency, configuration,
 * items, item ids, containers, container ids -- and is refused with the same reason, JSON Pointer and message the Python engine
 * raises. O(size of the request), plus
 * O(t log t) to walk an object of t tag limits in code-point order.
 */
public final class RequestRules {
    public static final List<String> SOLVER_PROFILES = List.of("fast", "balanced", "quality", "exact_small");
    public static final List<String> OBJECTIVES = List.of("default", "lowest_cost", "shipping_cost",
            "lowest_landed_cost", "open_dimension_height", "maximum_value", "maximum_volume");
    public static final List<String> ACCESS_DIRECTIONS = List.of("+x", "-x", "+y", "-y", "+z", "-z");
    /** The schema's closed vocabularies, each refused as {@code not_allowed} like the two above. */
    public static final List<String> SOLVERS = List.of("grid", "extreme_points", "homogeneous_blocks", "layer",
            "maximal_spaces", "exact_small");
    /** The unit codes the schema names wherever it asks for a unit by itself: an output or a dimensional-weight unit. */
    public static final List<String> LENGTH_UNITS = List.of("mm", "cm", "m", "in", "ft");
    public static final List<String> WEIGHT_UNITS = List.of("mg", "g", "kg", "oz", "lb");
    public static final List<String> GROUND_CONTACT_RULES = List.of("free", "covered", "single", "multiple");
    public static final List<String> SHAPE_TYPES = List.of("rigid_cuboid", "convex_hull", "compressible");

    /** Shared with {@link RequestObjects}, which walks the same fields over a request of objects. */
    static final List<Map.Entry<String, Long>> CONFIGURATION_INTEGERS = List.of(
            Map.entry("time_limit_ms", 1L), Map.entry("alternatives", 1L), Map.entry("max_containers", 1L),
            Map.entry("exact_item_limit", 1L), Map.entry("multi_start_orders", 1L),
            Map.entry("max_candidates_per_item", 1L), Map.entry("max_candidate_points", 16L),
            Map.entry("container_plan_beam_width", 1L), Map.entry("container_plan_node_limit", 1L),
            Map.entry("dimensional_weight_divisor", 1L),
            // D-5: a seed is any exact integer, so its floor is the range's own.
            Map.entry("seed", -CanonicalJson.MAX_EXACT_MAGNITUDE));
    static final List<String> EFFORT_LIMITS = List.of("max_candidates_evaluated", "max_placement_attempts",
            "max_search_nodes", "max_restarts");
    /** Every key the request schema's {@code configuration} declares; it sets {@code additionalProperties: false}. */
    private static final Set<String> CONFIGURATION_FIELDS = Set.of(
            "alternatives", "clearance", "container_plan_beam_width", "container_plan_node_limit",
            "dimensional_weight_divisor", "dimensional_weight_length_unit", "dimensional_weight_weight_unit",
            "effort_budget", "exact_item_limit", "max_candidate_points", "max_candidates_per_item", "max_containers",
            "minimum_support_ratio", "multi_start_orders", "objective", "require_placement_coordinates", "seed",
            "solver_profile", "solvers", "time_limit_ms");
    private static final List<String> SIDES = List.of("length", "width", "height");
    /** The item fields the request schema types {@code boolean}, in schema order. */
    private static final List<String> ITEM_TAG_LISTS = List.of("tags", "incompatible_tags", "eligible_container_tags");
    private static final List<String> ITEM_BOOLEANS = List.of("keep_upright", "stackable", "must_be_on_floor");
    private static final List<String> AXES = List.of("x", "y", "z");
    private static final String WEIGHT_UNIT = "g";
    /** A length every engine holds exactly: 2^53 - 1 ticks. */
    public static final BigInteger MAX_LENGTH_TICKS = MeasureReading.ceiling(Kind.LENGTH);
    /** A weight, and every item's weight times its quantity plus the heaviest tare: a signed long. */
    public static final BigInteger MAX_WEIGHT_TICKS = MeasureReading.ceiling(Kind.WEIGHT);
    /**
     * Every engine solves one instance per unit and lists each unpacked one, so the request's units
     * in all are capped where every engine can still answer (owner decision, 2026-12-16).
     */
    public static final long MAX_ITEM_UNITS = 1_000_000L;
    /** What one box may enclose, in cubic ticks: the largest volume a bound can sum. */
    public static final BigInteger MAX_VOLUME_TICKS3 = BigInteger.TEN.pow(30);
    /** Container fields a flat bag refuses, in reporting order. */
    static final List<String> BAG_EXCLUSIONS = List.of("obstacles", "axles", "access_directions",
            "max_stack_density", "outer_dimensions", "void_fill_reserve_ratio", "made_to_measure",
            "pallet_overhang_limit");
    /** The two axes {@code pallet_overhang_limit} requires, in the order they are checked. */
    private static final List<String> PALLET_OVERHANG_FIELDS = List.of("length", "width");
    /** Every key the request schema's {@code made_to_measure} declares; it sets {@code additionalProperties: false}. */
    private static final Set<String> MADE_TO_MEASURE_FIELDS = Set.of("cost_per_square_metre_minor", "increment",
            "minimum", "outer_allowance", "tare_per_square_metre");

    private RequestRules() {
    }

    /** Refuse the request with its first violation, or return. */
    public static void check(Object data) {
        Map<?, ?> request = objectAt(data, "");
        String unit = units(request.get("units"));
        output(request.get("output"));
        Object currency = request.get("currency");
        if (currency != null) {
            currencyCode(currency, "/currency");
        }
        configuration(request.get("configuration"), unit);
        List<?> items = requiredList(request, "items", "");
        for (int index = 0; index < items.size(); index++) {
            item(items.get(index), "/items/" + index, unit);
        }
        requireUniqueIds(identifiers(items), "items");
        List<?> containers = requiredList(request, "containers", "");
        for (int index = 0; index < containers.size(); index++) {
            container(containers.get(index), "/containers/" + index, unit, (String) currency);
        }
        requireUniqueIds(identifiers(containers), "containers");
        totalWeight(items, containers, unit);
        totalMoney(items, containers, unit);
        List<Long> quantities = new ArrayList<>(items.size());
        for (Object raw : items) {
            Object quantity = ((Map<?, ?>) raw).get("quantity");
            quantities.add(quantity == null ? 1L : JsonValue.integer(quantity).orElseThrow());
        }
        totalItemUnits(quantities);
        totalBilledWeight((Map<?, ?>) request.get("configuration"), items, containers, unit);
    }

    /**
     * The items' quantities in all against {@link #MAX_ITEM_UNITS}, checked before any solver makes
     * one instance per unit. Stops at the first quantity that passes it, so the running total never
     * leaves a {@code long}. Shared with {@code RequestObjects}. O(items).
     */
    public static void totalItemUnits(List<Long> quantities) {
        long total = 0;
        for (long quantity : quantities) {
            total += quantity;
            if (total > MAX_ITEM_UNITS) {
                throw refuse("above_maximum", "/items", "must hold at most " + MAX_ITEM_UNITS + " units in all");
            }
        }
    }

    /** The RFC 6901 pointer to one member, escaping {@code ~} and {@code /} in its name. */
    public static String pointer(String base, String name) {
        return base + "/" + name.replace("~", "~0").replace("/", "~1");
    }

    // ---------------------------------------------------------------------------- the rules

    /**
     * The request's length unit, admitted with the ordinary request's error and field before any
     * measure is read: {@code mm} when {@code units} or its {@code length} is absent or null. O(1).
     */
    public static String units(Object raw) {
        if (raw == null) {
            return "mm";
        }
        Map<?, ?> units = objectAt(raw, "/units");
        // {"length": "cm", "weight": "kg"} once read every bare weight as grams; refuse the key.
        knownFields(units, "/units", List.of("length"));
        Object length = units.get("length");
        if (length == null) {
            return "mm";
        }
        if (!(length instanceof String stated) || !MeasureReading.knowsUnit(Kind.LENGTH, stated)) {
            throw refuse("invalid_unit", "/units/length", "has an unknown unit " + CanonicalJson.spelling(length));
        }
        return stated;
    }

    private static void output(Object raw) {
        if (raw == null) {
            return;
        }
        Map<?, ?> output = objectAt(raw, "/output");
        optionalOneOf(output, "length_unit", "/output", LENGTH_UNITS);
        optionalOneOf(output, "weight_unit", "/output", WEIGHT_UNITS);
    }

    private static void configuration(Object raw, String unit) {
        if (raw == null) {
            return;
        }
        String where = "/configuration";
        Map<?, ?> configuration = objectAt(raw, where);
        knownFields(configuration, where, CONFIGURATION_FIELDS);
        optionalOneOf(configuration, "solver_profile", where, SOLVER_PROFILES);
        optionalOneOf(configuration, "objective", where, OBJECTIVES);
        optionalEachOneOf(configuration, "solvers", where, SOLVERS);
        optionalOneOf(configuration, "dimensional_weight_length_unit", where, LENGTH_UNITS);
        optionalOneOf(configuration, "dimensional_weight_weight_unit", where, WEIGHT_UNITS);
        for (Map.Entry<String, Long> rule : CONFIGURATION_INTEGERS) {
            optionalInteger(configuration, rule.getKey(), where, rule.getValue());
        }
        optionalRatio(configuration, "minimum_support_ratio", where, 1L);
        optionalMeasure(configuration, "clearance", where, Kind.LENGTH, unit);
        optionalBoolean(configuration, "require_placement_coordinates", where);
        Object effort = configuration.get("effort_budget");
        if (effort != null) {
            Map<?, ?> budget = objectAt(effort, where + "/effort_budget");
            knownFields(budget, where + "/effort_budget", EFFORT_LIMITS);
            for (String name : EFFORT_LIMITS) {
                optionalInteger(budget, name, where + "/effort_budget", 1);
            }
        }
    }

    private static void item(Object raw, String where, String unit) {
        Map<?, ?> item = objectAt(raw, where);
        requiredString(item, "id", where);
        optionalInteger(item, "quantity", where, 1);
        dimensions(required(item, "dimensions", where), where + "/dimensions", unit);
        optionalMeasure(item, "weight", where, Kind.WEIGHT, WEIGHT_UNIT);
        optionalMeasure(item, "max_top_load", where, Kind.WEIGHT, WEIGHT_UNIT);
        optionalMeasure(item, "nesting_height", where, Kind.LENGTH, unit);
        nestingBelowHeight(item, where, unit);
        optionalInteger(item, "max_stacked_items", where, 1);
        optionalInteger(item, "stop_index", where, 0);
        optionalInteger(item, "value", where, 0);
        optionalInteger(item, "max_compression_pressure_kpa", where, 0);
        optionalRatio(item, "minimum_support_ratio", where, 1L);
        optionalRatio(item, "compression_ratio", where, null);
        Object stackingGroup = item.get("stacking_group");
        if (stackingGroup != null) {
            stackingGroupName(stackingGroup, where + "/stacking_group");
        }
        Object accepts = item.get("accepts_stacking_groups");
        if (accepts != null) {
            List<?> names = listAt(accepts, where + "/accepts_stacking_groups");
            for (int index = 0; index < names.size(); index++) {
                stackingGroupName(names.get(index), where + "/accepts_stacking_groups/" + index);
            }
        }
        Object listed = item.get("allowed_rotations");
        if (listed != null) {
            allowedRotations(listed, where + "/allowed_rotations", "convex_hull".equals(item.get("shape_type")));
        }
        optionalOneOf(item, "ground_contact_rule", where, GROUND_CONTACT_RULES);
        optionalOneOf(item, "shape_type", where, SHAPE_TYPES);
        Object vertices = item.get("hull_vertices");
        if (vertices != null) {
            hullVertexCount(vertices, where + "/hull_vertices");
        }
        for (String name : ITEM_TAG_LISTS) {
            optionalTagList(item, name, where);
        }
        for (String name : ITEM_BOOLEANS) {
            optionalBoolean(item, name, where);
        }
        if (listed != null && !keepsARotation((List<?>) listed, Boolean.TRUE.equals(item.get("keep_upright")))) {
            throw refuse("invalid_value", where + "/allowed_rotations", "must allow at least one rotation after keep_upright");
        }
    }

    /** Only the count: the cap exists so no per-vertex work runs on an oversized hull. O(1). */
    private static void hullVertexCount(Object raw, String field) {
        if (listAt(raw, field).size() > HullShape.MAXIMUM_VERTICES) {
            throw refuse("above_maximum", field, "must have at most " + HullShape.MAXIMUM_VERTICES + " vertices");
        }
    }

    /**
     * Each code from the item's vocabulary: all 24 for a hull, the six legacy codes otherwise. The
     * shape is read as written, so a shape no engine knows is not a hull. O(len(raw)).
     */
    private static void allowedRotations(Object raw, String where, boolean hull) {
        List<?> codes = listAt(raw, where);
        for (int index = 0; index < codes.size(); index++) {
            refuseOrientation(codes.get(index), hull, where + "/" + index, "");
        }
    }

    /** Whether some listed (admitted) code survives keep_upright; an empty list keeps none. */
    private static boolean keepsARotation(List<?> listed, boolean keepUpright) {
        for (Object code : listed) {
            if (!keepUpright || Rotation.fromCode(code).isUpright()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Refuse {@code value} at {@code field} when it cannot orient an item of this shape
     * ({@link Rotation#refusalReason}). {@code subject} names the value inside the detail, the way
     * a fixed placement or a revision event words its own refusals; empty for none. Shared by
     * every field that names a requested item's orientation. O(1).
     */
    public static void refuseOrientation(Object value, boolean hull, String field, String subject) {
        InvalidRequestException refusal = orientationRefusal(value, hull, field, subject, InvalidRequestException::new);
        if (refusal != null) {
            throw refusal;
        }
    }

    /**
     * The refusal {@link #refuseOrientation} raises, built by {@code error}, or null when the value
     * is admitted: callers with their own exception type pass its constructor.
     */
    public static <E extends RuntimeException> E orientationRefusal(Object value, boolean hull, String field,
            String subject, Refusal<E> error) {
        String reason = Rotation.refusalReason(value, hull);
        if (reason == null) {
            return null;
        }
        if (reason.equals("invalid_value")) {
            String rule = Rotation.SIGNED_CODE_NEEDS_A_HULL;
            return error.of(reason, field, subject.isEmpty() ? rule : subject + ": " + rule);
        }
        String rule = "must be one of " + CanonicalJson.spelling(Rotation.vocabulary(hull));
        return error.of(reason, field, subject.isEmpty() ? rule : subject + " " + rule);
    }

    /** Builds a refusal from its reason, field and detail. */
    @FunctionalInterface
    public interface Refusal<E extends RuntimeException> {
        E of(String reason, String field, String detail);
    }

    /** Only JSON {@code true}/{@code false}: a truthiness reading would pack {@code "no"} as yes. O(1). */
    private static void optionalBoolean(Map<?, ?> object, String name, String where) {
        Object value = object.get(name);
        if (value != null && !(value instanceof Boolean)) {
            throw refuse("wrong_type", where + "/" + name, "must be a boolean");
        }
    }

    /**
     * A nested copy sinks by less than its own height, or it would vanish into the one below. Both
     * measures have passed their own rules already, and are compared in ticks. O(1).
     */
    private static void nestingBelowHeight(Map<?, ?> item, String where, String unit) {
        Object nesting = item.get("nesting_height");
        if (nesting == null) {
            return;
        }
        Object height = ((Map<?, ?>) item.get("dimensions")).get("height");
        if (MeasureReading.ticks(nesting, Kind.LENGTH, unit) >= MeasureReading.ticks(height, Kind.LENGTH, unit)) {
            throw refuse("invalid_value", where + "/nesting_height", "must be less than the item's height");
        }
    }

    static void stackingGroupName(Object value, String field) {
        if (!(value instanceof String name)) {
            throw refuse("wrong_type", field, "must be a string");
        }
        if (name.isEmpty()) {
            throw refuse("invalid_value", field, "must not be empty");
        }
    }

    private static void container(Object raw, String where, String unit, String currency) {
        Map<?, ?> container = objectAt(raw, where);
        requiredString(container, "id", where);
        optionalInteger(container, "quantity", where, 1);
        dimensions(required(container, "inner_dimensions", where), where + "/inner_dimensions", unit);
        Object outer = container.get("outer_dimensions");
        if (outer != null) {
            dimensions(outer, where + "/outer_dimensions", unit);
        }
        for (String name : List.of("tare_weight", "max_payload", "max_stack_density")) {
            optionalMeasure(container, name, where, Kind.WEIGHT, WEIGHT_UNIT);
        }
        optionalInteger(container, "max_items", where, 1);
        optionalInteger(container, "cost_minor", where, 0);
        optionalRatio(container, "void_fill_reserve_ratio", where, 1L);
        Object accessDirections = container.get("access_directions");
        if (accessDirections != null) {
            accessDirections(accessDirections, where + "/access_directions");
        }
        Object tagLimits = container.get("tag_limits");
        if (tagLimits != null) {
            tagLimits(tagLimits, where + "/tag_limits");
        }
        optionalTagList(container, "tags", where);
        Object rateTable = container.get("rate_table");
        if (rateTable != null) {
            rateTable(rateTable, where + "/rate_table", currency);
        }
        Object obstacles = container.get("obstacles");
        if (obstacles != null) {
            obstacles(obstacles, where + "/obstacles", unit, sideTicks(container.get("inner_dimensions"), unit));
        }
        Object boundary = container.get("deformable_boundary");
        if (boundary != null) {
            deformableBoundary(container, boundary, where, unit);
        }
        Object machine = container.get("made_to_measure");
        if (machine != null) {
            madeToMeasure(container, machine, where, unit);
        }
        Object overhang = container.get("pallet_overhang_limit");
        if (overhang != null) {
            palletOverhangLimit(container, overhang, where + "/pallet_overhang_limit", unit);
        }
        // Last of the container fields, so an existing error always wins.
        Object axles = container.get("axles");
        if (axles != null) {
            axles(axles, where + "/axles", unit, sideTicks(container.get("inner_dimensions"), unit)[0]);
        }
    }

    /** The front and the rear axle, in that order, on the container's own length. O(1). */
    private static void axles(Object raw, String field, String unit, long length) {
        List<?> axles = listAt(raw, field);
        if (axles.size() != 2) {
            throw refuse("invalid_value", field, "must list exactly the front and the rear axle");
        }
        long[] positions = new long[2];
        for (int index = 0; index < positions.length; index++) {
            String at = field + "/" + index;
            Map<?, ?> axle = objectAt(axles.get(index), at);
            Object position = required(axle, "position", at);
            measure(position, at + "/position", Kind.LENGTH, unit);
            optionalMeasure(axle, "max_load", at, Kind.WEIGHT, WEIGHT_UNIT);
            positions[index] = MeasureReading.ticks(position, Kind.LENGTH, unit);
        }
        if (positions[0] >= positions[1]) {
            throw refuse("invalid_value", field, "must place the front axle nearer the origin than the rear axle");
        }
        if (positions[1] > length) {
            throw refuse("invalid_value", field, "must lie within inner_dimensions length");
        }
    }

    /**
     * Both axes, each a non-negative length, and a solving frame inside the admission ceiling.
     * O(1).
     */
    private static void palletOverhangLimit(Map<?, ?> container, Object raw, String field, String unit) {
        Map<?, ?> limit = objectAt(raw, field);
        knownFields(limit, field, PALLET_OVERHANG_FIELDS);
        for (String axis : PALLET_OVERHANG_FIELDS) {
            measure(required(limit, axis, field), field + "/" + axis, Kind.LENGTH, unit);
        }
        palletFrame(sideTicks(container.get("inner_dimensions"), unit),
                MeasureReading.ticks(limit.get("length"), Kind.LENGTH, unit),
                MeasureReading.ticks(limit.get("width"), Kind.LENGTH, unit), field);
    }

    /**
     * The widened frame a pallet is packed in, held to the same ceiling as any box. Each overhang
     * is at most 2^53 - 1 ticks, so the doubled sum fits a {@code long}. Shared with the object
     * path.
     */
    public static void palletFrame(long[] inner, long overhangLength, long overhangWidth, String field) {
        boxTicks(new long[] {inner[0] + 2 * overhangLength, inner[1] + 2 * overhangWidth, inner[2]}, field);
    }

    /**
     * The bag's own shape top to bottom -- kind, unknown keys, the gussets, the orientation -- then
     * every container field a bag refuses, in order.
     */
    private static void deformableBoundary(Map<?, ?> container, Object raw, String where, String unit) {
        String field = where + "/deformable_boundary";
        Map<?, ?> boundary = objectAt(raw, field);
        Object kind = required(boundary, "kind", field);
        oneOf(kind, field + "/kind", FlatBag.KINDS);
        boolean gusseted = FlatBag.GUSSETED_BAG.equals(kind);
        knownFields(boundary, field, gusseted ? FlatBag.GUSSETED_BAG_FIELDS : List.of("kind"));
        if (gusseted) {
            gussetedBag(container, boundary, field, unit);
        }
        for (String name : BAG_EXCLUSIONS) {
            if (setBesideABag(name, container.get(name))) {
                throw refuse("not_allowed", where + "/" + name, "cannot be combined with deformable_boundary");
            }
        }
    }

    /**
     * The side gusset, then the bottom one, each a positive length within its fold; with neither,
     * the side gusset is reported missing as in 1.10. Then the orientation, and a standing bag's
     * bottom gusset. O(1).
     */
    private static void gussetedBag(Map<?, ?> container, Map<?, ?> boundary, String field, String unit) {
        Object side = boundary.get("side_gusset_depth");
        Object bottom = boundary.get("bottom_gusset_depth");
        if (side == null && bottom == null) {
            required(boundary, "side_gusset_depth", field);
        }
        long[] inner = sideTicks(container.get("inner_dimensions"), unit);
        if (side != null) {
            gussetDepth(side, field + "/side_gusset_depth", inner[1], "exceeds inner_dimensions width", unit);
        }
        if (bottom != null) {
            gussetDepth(bottom, field + "/bottom_gusset_depth", 2 * inner[0], "exceeds twice inner_dimensions length",
                    unit);
        }
        Object orientation = boundary.get("orientation");
        if (orientation == null) {
            return;
        }
        oneOf(orientation, field + "/orientation", FlatBag.ORIENTATIONS);
        if (FlatBag.STANDING.equals(orientation) && bottom == null) {
            throw refuse("missing_field", field + "/bottom_gusset_depth", "is required when orientation is standing");
        }
    }

    /** A length, positive once read in ticks, and no deeper than its fold allows. O(1). */
    private static void gussetDepth(Object value, String field, long deepest, String tooDeep, String unit) {
        measure(value, field, Kind.LENGTH, unit);
        long depth = MeasureReading.ticks(value, Kind.LENGTH, unit);
        if (depth == 0) {
            throw refuse("invalid_value", field, "must be positive");
        }
        if (depth > deepest) {
            throw refuse("invalid_value", field, tooDeep);
        }
    }

    /** An empty obstacle list and a zero reserve change nothing, so only they are let through. */
    static boolean setBesideABag(String name, Object value) {
        if (name.equals("obstacles")) {
            // Already a list here: the obstacle rules ran first.
            return value instanceof List<?> list && !list.isEmpty();
        }
        if (name.equals("void_fill_reserve_ratio")) {
            return value != null && compare(value, 0) > 0;
        }
        return value != null;
    }

    /**
     * The made-to-measure block's shape top to bottom, then each axis's four rules, then
     * the price ceiling. Run after every other container field, so an existing error always wins.
     * O(1); the price is exact, so no product can wrap.
     */
    private static void madeToMeasure(Map<?, ?> container, Object raw, String where, String unit) {
        String field = where + "/made_to_measure";
        Map<?, ?> machine = objectAt(raw, field);
        knownFields(machine, field, MADE_TO_MEASURE_FIELDS);
        for (String name : List.of("minimum", "increment")) {
            required(machine, name, field);
        }
        for (String name : List.of("minimum", "increment", "outer_allowance")) {
            Object sides = machine.get(name);
            if (sides != null) {
                // A made-to-measure step states its own rule for a zero side, below.
                dimensions(sides, field + "/" + name, unit, false);
            }
        }
        optionalInteger(machine, "cost_per_square_metre_minor", field, 0);
        optionalMeasure(machine, "tare_per_square_metre", field, Kind.WEIGHT, WEIGHT_UNIT);
        if (container.get("outer_dimensions") != null) {
            throw refuse("not_allowed", where + "/outer_dimensions", "cannot be combined with made_to_measure");
        }
        long[] inner = sideTicks(container.get("inner_dimensions"), unit);
        long[] minimum = sideTicks(machine.get("minimum"), unit);
        long[] increment = sideTicks(machine.get("increment"), unit);
        for (int axis = 0; axis < 3; axis++) {
            String side = SIDES.get(axis);
            if (minimum[axis] == 0) {
                throw refuse("invalid_value", field + "/minimum/" + side, "must be positive");
            }
            if (increment[axis] == 0) {
                throw refuse("invalid_value", field + "/increment/" + side, "must be positive");
            }
            if (minimum[axis] > inner[axis]) {
                throw refuse("invalid_value", field + "/minimum/" + side, "exceeds inner_dimensions");
            }
            if ((inner[axis] - minimum[axis]) % increment[axis] != 0) {
                throw refuse("invalid_value", field + "/increment/" + side,
                        "does not divide inner_dimensions minus minimum");
            }
        }
        long price = wholeOrZero(machine.get("cost_per_square_metre_minor"));
        long fee = wholeOrZero(container.get("cost_minor"));
        if (MadeToMeasure.boxCostFor(price, fee, new Sides(inner[0], inner[1], inner[2]))
                .compareTo(MadeToMeasure.MAX_EXACT_INTEGER) > 0) {
            throw refuse("invalid_value", field + "/cost_per_square_metre_minor",
                    "prices the largest box above " + CanonicalJson.MAX_EXACT_MAGNITUDE);
        }
    }

    /** An integer the rules above already admitted, or 0 for an absent or falsy one. */
    private static long wholeOrZero(Object value) {
        return value == null ? 0 : JsonValue.integer(value).orElse(0L);
    }

    private static long[] sideTicks(Object raw, String unit) {
        Map<?, ?> sides = (Map<?, ?>) raw;
        long[] ticks = new long[3];
        for (int axis = 0; axis < 3; axis++) {
            ticks[axis] = MeasureReading.ticks(sides.get(SIDES.get(axis)), Kind.LENGTH, unit);
        }
        return ticks;
    }

    private static void accessDirections(Object raw, String where) {
        eachOneOf(raw, where, ACCESS_DIRECTIONS);
    }

    private static void eachOneOf(Object raw, String where, List<String> allowed) {
        List<?> values = listAt(raw, where);
        for (int index = 0; index < values.size(); index++) {
            oneOf(values.get(index), where + "/" + index, allowed);
        }
    }

    private static void dimensions(Object raw, String where, String unit) {
        dimensions(raw, where, unit, true);
    }

    /**
     * A box's three sides, each a measure; a box that holds or is something has no empty side
     * unless {@code positive} is false. What the sides enclose is held to the volume ceiling. O(1).
     */
    private static void dimensions(Object raw, String where, String unit, boolean positive) {
        Map<?, ?> sides = objectAt(raw, where);
        for (String side : SIDES) {
            Object value = required(sides, side, where);
            measure(value, where + "/" + side, Kind.LENGTH, unit);
            if (positive && MeasureReading.ticks(value, Kind.LENGTH, unit) == 0) {
                throw refuse("invalid_value", where + "/" + side, "must be positive");
            }
        }
        boxTicks(sideTicks(sides, unit), where);
    }

    /**
     * A box's sides in ticks, held to the admission ceiling as the request spells them: each side,
     * then what they enclose. Shared with the object path. O(1).
     */
    public static void boxTicks(long[] sides, String where) {
        for (int axis = 0; axis < 3; axis++) {
            lengthTicks(sides[axis], where + "/" + SIDES.get(axis));
        }
        BigInteger volume = BigInteger.valueOf(sides[0]).multiply(BigInteger.valueOf(sides[1]))
                .multiply(BigInteger.valueOf(sides[2]));
        if (volume.compareTo(MAX_VOLUME_TICKS3) > 0) {
            throw refuse("above_maximum", where, "must enclose at most 10^30 cubic ticks");
        }
    }

    /** A length held as ticks, against {@link #MAX_LENGTH_TICKS}. */
    public static void lengthTicks(long ticks, String field) {
        if (BigInteger.valueOf(ticks).compareTo(MAX_LENGTH_TICKS) > 0) {
            throw refuse("above_maximum", field, "must be at most " + MAX_LENGTH_TICKS + " ticks");
        }
    }

    /**
     * Every item's weight times its quantity, plus the heaviest tare, against
     * {@link #MAX_WEIGHT_TICKS}: no container's gross weight can pass it. O(items + containers).
     */
    public static void totalWeightTicks(List<long[]> weightsAndQuantities, List<Long> tares) {
        totalWeight(weightsAndQuantities, tares.stream().map(BigInteger::valueOf));
    }

    /**
     * {@link #totalWeightTicks} over exact tares: a made-to-measure container's is its largest
     * box's, which can pass a {@code long}. Shared with the object path.
     */
    static void totalWeight(List<long[]> weightsAndQuantities, Stream<BigInteger> tares) {
        BigInteger total = BigInteger.ZERO;
        for (long[] entry : weightsAndQuantities) {
            total = total.add(BigInteger.valueOf(entry[0]).multiply(BigInteger.valueOf(entry[1])));
        }
        BigInteger heaviest = tares.reduce(BigInteger.ZERO, BigInteger::max);
        if (total.add(heaviest).compareTo(MAX_WEIGHT_TICKS) > 0) {
            throw refuse("above_maximum", "/items",
                    "must weigh at most " + MAX_WEIGHT_TICKS + " ticks in all, with the heaviest tare");
        }
    }

    /**
     * The request's total weight, read from measures the rules above admitted. A null quantity is
     * the default of one, as the engine reads it.
     */
    private static void totalWeight(List<?> items, List<?> containers, String unit) {
        List<long[]> weights = new ArrayList<>(items.size());
        for (Object raw : items) {
            Map<?, ?> item = (Map<?, ?>) raw;
            Object quantity = item.get("quantity");
            weights.add(new long[] {weightOrZero(item, "weight"),
                    quantity == null ? 1 : JsonValue.integer(quantity).orElseThrow()});
        }
        totalWeight(weights, containers.stream().map(raw -> heaviestTare((Map<?, ?>) raw, unit)));
    }

    /**
     * The most money the containers {@code itemCount} items can open could sum to in a packing
     * score, against 2^53 - 1: container cost first, then the landed charge. An opened container
     * holds at least one item, so at most {@code itemCount} open; the dearest types fill that count
     * first, up to their quantity, and types that tie keep their request order. The bound reads only
     * the request, so whether a request is refused never depends on which packing an engine found.
     * Over unbounded integers, since a quantity and a price near 2^53 multiply past a {@code long}.
     * Shared with the object path. O(c log c) for c container types.
     */
    static void totalMoneyMinor(BigInteger itemCount, List<ContainerMoney> containers) {
        List<Map.Entry<Function<ContainerMoney, BigInteger>, String>> passes = List.of(
                Map.entry(ContainerMoney::cost, "must cost"), Map.entry(ContainerMoney::landed, "must bill"));
        for (Map.Entry<Function<ContainerMoney, BigInteger>, String> pass : passes) {
            Function<ContainerMoney, BigInteger> money = pass.getKey();
            List<ContainerMoney> dearestFirst = new ArrayList<>(containers);
            dearestFirst.sort(Comparator.comparing(money).reversed());
            BigInteger remaining = itemCount;
            BigInteger total = BigInteger.ZERO;
            for (ContainerMoney container : dearestFirst) {
                if (remaining.signum() == 0) {
                    break;
                }
                BigInteger opened = container.quantity().map(BigInteger::valueOf).map(remaining::min).orElse(remaining);
                total = total.add(opened.multiply(money.apply(container)));
                remaining = remaining.subtract(opened);
            }
            if (total.compareTo(BigInteger.valueOf(CanonicalJson.MAX_EXACT_MAGNITUDE)) > 0) {
                throw refuse("above_maximum", "/containers", pass.getValue() + " at most "
                        + CanonicalJson.MAX_EXACT_MAGNITUDE + " minor units in all across the containers the items can open");
            }
        }
    }

    /**
     * The request's money sum, read from fields the rules above admitted. A null quantity is the
     * default of one item and no cap on a container type, as the engine reads them.
     */
    private static void totalMoney(List<?> items, List<?> containers, String unit) {
        BigInteger itemCount = BigInteger.ZERO;
        for (Object raw : items) {
            Object quantity = ((Map<?, ?>) raw).get("quantity");
            itemCount = itemCount.add(BigInteger.valueOf(quantity == null ? 1 : JsonValue.integer(quantity).orElseThrow()));
        }
        List<ContainerMoney> stock = new ArrayList<>(containers.size());
        for (Object raw : containers) {
            stock.add(containerMoney((Map<?, ?>) raw, unit));
        }
        totalMoneyMinor(itemCount, stock);
    }

    /**
     * The request's billed weight sum, read from fields the rules above admitted. A null objective
     * is {@code default}, and null units are inches and pounds, as the engine reads them.
     */
    private static void totalBilledWeight(Map<?, ?> configuration, List<?> items, List<?> containers, String unit) {
        if (configuration == null) {
            return;
        }
        Optional<Long> divisor = configuration.get("dimensional_weight_divisor") == null ? Optional.empty()
                : JsonValue.integer(configuration.get("dimensional_weight_divisor"));
        if (!BilledWeight.bills((String) configuration.get("objective"), divisor)) {
            return;
        }
        BilledWeight.Terms terms = new BilledWeight.Terms(divisor.get(),
                unitOrDefault(configuration, "dimensional_weight_length_unit", "in"),
                unitOrDefault(configuration, "dimensional_weight_weight_unit", "lb"),
                configuration.get("max_containers") == null ? Optional.empty()
                        : JsonValue.integer(configuration.get("max_containers")));
        BigInteger itemCount = BigInteger.ZERO;
        BigInteger itemWeight = BigInteger.ZERO;
        for (Object raw : items) {
            Map<?, ?> item = (Map<?, ?>) raw;
            BigInteger quantity = BigInteger.valueOf(item.get("quantity") == null ? 1
                    : JsonValue.integer(item.get("quantity")).orElseThrow());
            itemCount = itemCount.add(quantity);
            itemWeight = itemWeight.add(quantity.multiply(BigInteger.valueOf(weightOrZero(item, "weight"))));
        }
        List<BilledWeight.Container> stock = new ArrayList<>(containers.size());
        for (Object raw : containers) {
            stock.add(billedContainer((Map<?, ?>) raw, unit));
        }
        totalBilledWeight(itemCount, itemWeight, terms, stock);
    }

    /** Refuse a billed weight sum past 2^63 - 1 ticks. Shared with the object path. O(c log c). */
    static void totalBilledWeight(BigInteger itemCount, BigInteger itemWeight, BilledWeight.Terms terms,
            List<BilledWeight.Container> stock) {
        if (BilledWeight.mostBilled(itemCount, itemWeight, terms, stock).compareTo(BilledWeight.CEILING) > 0) {
            throw refuse("above_maximum", "/containers", "must bill at most " + BilledWeight.CEILING
                    + " weight ticks in all across the containers the items can open");
        }
    }

    private static String unitOrDefault(Map<?, ?> configuration, String name, String fallback) {
        return configuration.get(name) == null ? fallback : (String) configuration.get(name);
    }

    private static BilledWeight.Container billedContainer(Map<?, ?> container, String unit) {
        Object quantity = container.get("quantity");
        Optional<long[]> outer = container.get("outer_dimensions") == null ? Optional.empty()
                : Optional.of(sideTicks(container.get("outer_dimensions"), unit));
        long overhangLength = 0;
        long overhangWidth = 0;
        if (container.get("pallet_overhang_limit") instanceof Map<?, ?> limit) {
            overhangLength = MeasureReading.ticks(limit.get("length"), Kind.LENGTH, unit);
            overhangWidth = MeasureReading.ticks(limit.get("width"), Kind.LENGTH, unit);
        }
        return new BilledWeight.Container(quantity == null ? Optional.empty() : JsonValue.integer(quantity),
                sideTicks(container.get("inner_dimensions"), unit), outer, overhangLength, overhangWidth,
                heaviestTare(container, unit).longValueExact());
    }

    /**
     * What the largest box a machine cuts weighs empty: the declared tare plus its board at
     * {@code rate} ticks per square metre, rounded up. Weight grows with every side, so the machine
     * maximum bounds every box it cuts. O(1).
     */
    static BigInteger largestBoxTare(long rate, long declaredTare, Sides largest) {
        return BigInteger.valueOf(declaredTare)
                .add(MadeToMeasure.perSquareMetre(rate, MadeToMeasure.surfaceArea(largest)));
    }

    /**
     * The most one container of this type can weigh empty, in ticks: its declared tare, and with a
     * machine the board of its largest box as well. O(1).
     */
    private static BigInteger heaviestTare(Map<?, ?> container, String unit) {
        long declared = weightOrZero(container, "tare_weight");
        if (!(container.get("made_to_measure") instanceof Map<?, ?> machine)) {
            return BigInteger.valueOf(declared);
        }
        long[] inner = sideTicks(container.get("inner_dimensions"), unit);
        return largestBoxTare(weightOrZero(machine, "tare_per_square_metre"), declared,
                new Sides(inner[0], inner[1], inner[2]));
    }

    private static ContainerMoney containerMoney(Map<?, ?> container, String unit) {
        long fee = wholeOrZero(container.get("cost_minor"));
        Object machine = container.get("made_to_measure");
        BigInteger cost = BigInteger.valueOf(fee);
        if (machine != null) {
            long[] inner = sideTicks(container.get("inner_dimensions"), unit);
            cost = MadeToMeasure.boxCostFor(wholeOrZero(((Map<?, ?>) machine).get("cost_per_square_metre_minor")), fee,
                    new Sides(inner[0], inner[1], inner[2]));
        }
        BigInteger landed = BigInteger.ZERO;
        if (container.get("rate_table") instanceof Map<?, ?> table && table.get("prices_minor") instanceof List<?> prices) {
            List<Long> admitted = new ArrayList<>(prices.size());
            for (Object price : prices) {
                admitted.add(wholeOrZero(price));
            }
            landed = topBracketLandedMinor(admitted, wholeOrZero(table.get("minimum_charge_minor")),
                    wholeOrZero(table.get("fuel_surcharge_permille")));
        }
        Object quantity = container.get("quantity");
        return new ContainerMoney(quantity == null ? Optional.empty() : JsonValue.integer(quantity), cost, landed);
    }

    private static long weightOrZero(Map<?, ?> holder, String name) {
        Object value = holder.get(name);
        return value == null ? 0 : MeasureReading.ticks(value, Kind.WEIGHT, WEIGHT_UNIT);
    }

    /**
     * Code-point order, as every engine walks them: a JavaScript object puts integer-like keys
     * first, so insertion order would name a different bad tag there.
     */
    private static void tagLimits(Object raw, String where) {
        Map<?, ?> limits = objectAt(raw, where);
        List<String> tags = new ArrayList<>();
        limits.keySet().forEach(tag -> tags.add(tag.toString()));
        tags.sort(SortKey::compareCodePoints);
        for (String tag : tags) {
            integer(limits.get(tag), pointer(where, tag), 1);
        }
    }

    private static void rateTable(Object raw, String where, String currency) {
        Map<?, ?> table = objectAt(raw, where);
        for (Map.Entry<String, Long> rule : List.of(Map.entry("weight_brackets_g", 1L), Map.entry("prices_minor", 0L))) {
            Object values = table.get(rule.getKey());
            if (values == null) {
                continue;
            }
            List<?> list = listAt(values, where + "/" + rule.getKey());
            for (int index = 0; index < list.size(); index++) {
                integer(list.get(index), where + "/" + rule.getKey() + "/" + index, rule.getValue());
            }
        }
        optionalInteger(table, "minimum_charge_minor", where, 0);
        optionalInteger(table, "fuel_surcharge_permille", where, 0);
        Object declared = table.get("currency");
        if (declared != null) {
            rateTableCurrency(declared, where + "/currency", currency);
        }
        Object prices = table.get("prices_minor");
        List<Long> admitted = new ArrayList<>();
        if (prices != null) {
            for (Object price : (List<?>) prices) {
                admitted.add(wholeOrZero(price));
            }
        }
        rateTableCeiling(admitted, wholeOrZero(table.get("minimum_charge_minor")),
                wholeOrZero(table.get("fuel_surcharge_permille")), where);
    }

    /**
     * The dearest bracket's landed cost, fuel surcharge included, against 2^53 - 1: {@code base =
     * max(dearest price, minimum charge)}, {@code landed = base + ceil(base * permille / 1000)},
     * over unbounded integers because the product of two values near 2^53 passes a {@code long}.
     * The same arithmetic as {@link com.packvium.domain.RateTable}'s charge, so no bracket the
     * table can bill passes it. A table with no prices is left to the rules that refuse it. Shared
     * with the object path. O(p) for p prices.
     */
    public static void rateTableCeiling(List<Long> prices, long minimumCharge, long surchargePermille, String where) {
        if (topBracketLandedMinor(prices, minimumCharge, surchargePermille)
                .compareTo(BigInteger.valueOf(CanonicalJson.MAX_EXACT_MAGNITUDE)) > 0) {
            throw refuse("above_maximum", where, "must price its top bracket at most "
                    + CanonicalJson.MAX_EXACT_MAGNITUDE + " minor units with the fuel surcharge");
        }
    }

    /**
     * The most one container on this table can be billed, fuel surcharge included, over unbounded
     * integers; 0 for a table with no prices. O(p) for p prices.
     */
    static BigInteger topBracketLandedMinor(List<Long> prices, long minimumCharge, long surchargePermille) {
        if (prices.isEmpty()) {
            return BigInteger.ZERO;
        }
        BigInteger base = BigInteger.valueOf(Math.max(Collections.max(prices), minimumCharge));
        BigInteger thousand = BigInteger.valueOf(1000);
        BigInteger surcharge = base.multiply(BigInteger.valueOf(surchargePermille)).add(thousand.subtract(BigInteger.ONE))
                .divide(thousand);
        return base.add(surcharge);
    }

    /**
     * An ISO 4217 shape, three ASCII capitals, with no code list: the engines never convert, so a
     * code they do not know is still one they can echo. O(1).
     */
    public static void currencyCode(Object value, String field) {
        if (!(value instanceof String code)) {
            throw refuse("wrong_type", field, "must be a string");
        }
        if (code.length() != 3 || code.chars().anyMatch(letter -> letter < 'A' || letter > 'Z')) {
            throw refuse("invalid_value", field, "must be three capital letters (ISO 4217)");
        }
    }

    /**
     * A rate table prices in the request's currency or says nothing: a table in another one would
     * be ranked as though its minor units were the request's. Shared with the object path. O(1).
     */
    public static void rateTableCurrency(Object value, String field, String currency) {
        currencyCode(value, field);
        if (currency == null) {
            throw refuse("missing_field", "/currency", "is required when a rate_table declares a currency");
        }
        if (!value.equals(currency)) {
            throw refuse("not_allowed", field, "must equal the request currency " + CanonicalJson.spelling(currency));
        }
    }

    private static void obstacles(Object raw, String where, String unit, long[] inner) {
        List<?> entries = listAt(raw, where);
        for (int index = 0; index < entries.size(); index++) {
            String at = where + "/" + index;
            Map<?, ?> obstacle = objectAt(entries.get(index), at);
            placedBox(obstacle, at, unit, inner);
            Object extra = obstacle.get("additional_boxes");
            if (extra != null) {
                String boxes = at + "/additional_boxes";
                List<?> parts = listAt(extra, boxes);
                for (int position = 0; position < parts.size(); position++) {
                    String part = boxes + "/" + position;
                    placedBox(objectAt(parts.get(position), part), part, unit, inner);
                }
            }
        }
    }

    /**
     * An optional {@code origin} and required {@code dimensions}: an obstacle, or one more box of
     * it, which lies inside the container. Each start and side is at most 2^53 - 1 ticks, so their
     * sum fits a {@code long}. O(1).
     */
    private static void placedBox(Map<?, ?> box, String at, String unit, long[] inner) {
        Map<?, ?> point = Map.of();
        if (box.get("origin") != null) {
            point = objectAt(box.get("origin"), at + "/origin");
            for (String axis : AXES) {
                optionalMeasure(point, axis, at + "/origin", Kind.LENGTH, unit);
            }
        }
        dimensions(required(box, "dimensions", at), at + "/dimensions", unit);
        long[] sides = sideTicks(box.get("dimensions"), unit);
        for (int axis = 0; axis < 3; axis++) {
            Object start = point.get(AXES.get(axis));
            long from = start == null ? 0 : MeasureReading.ticks(start, Kind.LENGTH, unit);
            if (from + sides[axis] > inner[axis]) {
                throw refuse("invalid_value", at, "lies outside inner_dimensions");
            }
        }
    }

    // --------------------------------------------------------------------------- primitives

    static void integer(Object value, String field, long minimum) {
        if (JsonValue.integer(value).isEmpty()) {
            refuseNonInteger(value, field, minimum);
        }
        if (JsonValue.integer(value).get() < minimum) {
            throw refuse("below_minimum", field, "must be at least " + minimum);
        }
    }

    /** A whole number past 2^53 - 1 is out of range, not mistyped: say which way. */
    private static void refuseNonInteger(Object value, String field, long minimum) {
        BigInteger whole = JsonValue.wholeNumber(value);
        if (whole != null && whole.compareTo(BigInteger.valueOf(minimum)) < 0) {
            throw refuse("below_minimum", field, "must be at least " + minimum);
        }
        if (whole != null) {
            throw refuse("above_maximum", field, "must be at most " + CanonicalJson.MAX_EXACT_MAGNITUDE);
        }
        throw refuse("wrong_type", field, "must be an integer");
    }

    static void ratio(Object value, String field, Long maximum) {
        if (!JsonValue.isNumber(value)) {
            throw refuse("wrong_type", field, "must be a number");
        }
        if (compare(value, 0) < 0) {
            throw refuse("below_minimum", field, "must be at least 0");
        }
        if (maximum != null && compare(value, maximum) > 0) {
            throw refuse("above_maximum", field, "must be at most " + maximum);
        }
    }

    /** A number against a bound: an integer exactly, a fraction as the double it decodes to. */
    private static int compare(Object number, long bound) {
        if (number instanceof BigDecimal || number instanceof Double) {
            // Plain comparison, so -0.0 is not below zero.
            double value = ((Number) number).doubleValue();
            return value < bound ? -1 : value > bound ? 1 : 0;
        }
        return JsonValue.wholeNumber(number).compareTo(BigInteger.valueOf(bound));
    }

    /**
     * A measure is an integer, a string or {@code {value, unit}}, and never negative; a length is
     * at most {@link #MAX_LENGTH_TICKS} and a weight at most {@link #MAX_WEIGHT_TICKS}.
     */
    private static void measure(Object value, String field, Kind kind, String unit) {
        boolean scalar = value instanceof Long || value instanceof BigInteger || value instanceof String
                || (value instanceof BigDecimal
                        && (JsonValue.integer(value).isPresent() || MeasureReading.isWholeBeyondExact(value)));
        if (!scalar && !(value instanceof Map)) {
            throw refuse("wrong_type", field, "must be a measure");
        }
        if (value instanceof Map<?, ?> object) {
            if (!object.containsKey("value")) {
                throw refuse("wrong_type", field, "must be a measure");
            }
            Object stated = object.containsKey("unit") ? object.get("unit") : unit;
            if (!(stated instanceof String text) || !MeasureReading.knowsUnit(kind, text)) {
                throw refuse("invalid_unit", field, "has an unknown unit " + CanonicalJson.spelling(stated));
            }
        }
        Object amount = value instanceof Map<?, ?> object ? object.get("value") : value;
        if (MeasureReading.isWholeBeyondExact(amount)) {
            wholeBeyondExact(amount, field, kind);
        }
        Verdict verdict = MeasureReading.verdict(value, kind, unit);
        if (verdict == Verdict.NEGATIVE) {
            throw refuse("negative_measure", field, "cannot be negative");
        }
        if (verdict == Verdict.UNREADABLE) {
            throw refuse("wrong_type", field, "must be a measure");
        }
        BigInteger ceiling = MeasureReading.ceiling(kind);
        if (verdict == Verdict.TOO_LARGE
                || BigInteger.valueOf(MeasureReading.ticks(value, kind, unit)).compareTo(ceiling) > 0) {
            throw refuse("above_maximum", field, "must be at most " + ceiling + " ticks");
        }
    }

    /**
     * Past 2^53 - 1 a JSON number is the same whole number to every engine however its parser
     * stored it, and its ticks are past the length ceiling in every unit. JavaScript has already
     * rounded such a number before it reads it, so a weight that large is written as a string.
     */
    private static void wholeBeyondExact(Object amount, String field, Kind kind) {
        if (JsonValue.wholeNumber(amount).signum() < 0) {
            throw refuse("negative_measure", field, "cannot be negative");
        }
        if (kind == Kind.LENGTH) {
            throw refuse("above_maximum", field, "must be at most " + MAX_LENGTH_TICKS + " ticks");
        }
        throw refuse("invalid_value", field, "must be written as a string past " + CanonicalJson.MAX_EXACT_MAGNITUDE);
    }

    static void oneOf(Object value, String field, List<String> allowed) {
        // List.of refuses to look a null up, and null is never an allowed value.
        if (value == null || !allowed.contains(value)) {
            throw refuse("not_allowed", field, "must be one of " + CanonicalJson.spelling(allowed));
        }
    }

    /**
     * The schema closes this object: a key it does not name is refused, never ignored. The first
     * unknown key in code-point order is named, the order every engine can share. O(k log k).
     */
    private static void knownFields(Map<?, ?> object, String where, Collection<String> known) {
        List<String> unknown = JsonValue.namesOutside(object, known);
        if (!unknown.isEmpty()) {
            throw refuse("not_allowed", pointer(where, unknown.get(0)), "is not a known field");
        }
    }

    private static Map<?, ?> objectAt(Object value, String field) {
        if (value instanceof Map<?, ?> object) {
            return object;
        }
        throw refuse("wrong_type", field, "must be an object");
    }

    /** A list of tags, each a string; an empty tag is a tag like any other. O(size). */
    private static void optionalTagList(Map<?, ?> owner, String name, String where) {
        Object tags = owner.get(name);
        if (tags == null) {
            return;
        }
        List<?> listed = listAt(tags, where + "/" + name);
        for (int index = 0; index < listed.size(); index++) {
            if (!(listed.get(index) instanceof String)) {
                throw refuse("wrong_type", where + "/" + name + "/" + index, "must be a string");
            }
        }
    }

    private static List<?> listAt(Object value, String field) {
        if (value instanceof List<?> list) {
            return list;
        }
        throw refuse("wrong_type", field, "must be a list");
    }

    // ----------------------------------------------------------------------------- plumbing

    /** An optional member: absent and null are the default; anything else must pass. */
    private static void optionalInteger(Map<?, ?> object, String name, String where, long minimum) {
        Object value = object.get(name);
        if (value != null) {
            integer(value, where + "/" + name, minimum);
        }
    }

    private static void optionalOneOf(Map<?, ?> object, String name, String where, List<String> allowed) {
        Object value = object.get(name);
        if (value != null) {
            oneOf(value, where + "/" + name, allowed);
        }
    }

    private static void optionalEachOneOf(Map<?, ?> object, String name, String where, List<String> allowed) {
        Object value = object.get(name);
        if (value != null) {
            eachOneOf(value, where + "/" + name, allowed);
        }
    }

    private static void optionalRatio(Map<?, ?> object, String name, String where, Long maximum) {
        Object value = object.get(name);
        if (value != null) {
            ratio(value, where + "/" + name, maximum);
        }
    }

    private static void optionalMeasure(Map<?, ?> object, String name, String where, Kind kind, String unit) {
        Object value = object.get(name);
        if (value != null) {
            measure(value, where + "/" + name, kind, unit);
        }
    }

    private static Object required(Map<?, ?> object, String name, String where) {
        Object value = object.get(name);
        if (value == null) {
            throw refuse("missing_field", where + "/" + name, "is required");
        }
        return value;
    }

    private static List<?> requiredList(Map<?, ?> object, String name, String where) {
        return listAt(required(object, name, where), where + "/" + name);
    }

    private static void requiredString(Map<?, ?> object, String name, String where) {
        if (!(required(object, name, where) instanceof String)) {
            throw refuse("wrong_type", where + "/" + name, "must be a string");
        }
    }

    /** Checked once every entry is well formed, so the later of two equal ids is named. */
    static void requireUniqueIds(List<?> identifiers, String key) {
        Set<Object> seen = new HashSet<>();
        for (int index = 0; index < identifiers.size(); index++) {
            Object identifier = identifiers.get(index);
            if (!seen.add(identifier)) {
                throw refuse("duplicate_id", "/" + key + "/" + index + "/id",
                        "repeats the id " + CanonicalJson.spelling(identifier));
            }
        }
    }

    private static List<Object> identifiers(List<?> entries) {
        List<Object> identifiers = new ArrayList<>(entries.size());
        for (Object entry : entries) {
            identifiers.add(((Map<?, ?>) entry).get("id"));
        }
        return identifiers;
    }

    private static InvalidRequestException refuse(String reason, String field, String detail) {
        return new InvalidRequestException(reason, field, detail);
    }
}
