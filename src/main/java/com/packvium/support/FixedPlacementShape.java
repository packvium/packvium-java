package com.packvium.support;

import com.packvium.domain.PlacementId;
import com.packvium.domain.Point;
import com.packvium.domain.Rotation;
import com.packvium.validation.FixedPlacementException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

/**
 * The schema's shape of a request's {@code fixed_placements}, checked before anything is parsed.
 *
 * <p>Every Packvium engine checks the same shape. Nothing is coerced:
 * {@code "1"}, {@code true} and {@code 1.9} are not container instances, and a list is not a
 * position. The first entry out of shape is the refusal, {@code invalid_fixed_placement} with
 * reason {@code malformed} and the pointer of the bad value, spelled as every engine spells it.
 */
public final class FixedPlacementShape {
    /** The orientation rule as the request-error tables word a closed vocabulary. */
    public static String orientationRule(boolean hull) {
        return "must be one of " + CanonicalJson.spelling(Rotation.vocabulary(hull));
    }

    private static final List<String> REQUIRED = List.of("item_type", "container_type", "orientation");
    private static final List<String> FIELDS = List.of("item_type", "container_type", "orientation",
            "container_instance", "position", "placement_id");
    private static final List<String> AXES = List.of("x", "y", "z");

    private FixedPlacementShape() {
    }

    /**
     * The entries as JSON gave them; absent or null is none. {@code hullTypes} names the item types
     * that are hulls, the only ones a signed orientation may fix. O(f) for f entries.
     */
    public static List<Map<?, ?>> requireEntries(Object raw, String unit, Set<String> hullTypes) {
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> entries)) {
            throw malformed("fixed_placements is a list", "/fixed_placements");
        }
        List<Map<?, ?>> shaped = new ArrayList<>();
        for (int index = 0; index < entries.size(); index++) {
            shaped.add(requireEntry(entries.get(index), "fixed_placements[" + index + "]", "/fixed_placements/" + index,
                    unit, hullTypes));
        }
        return shaped;
    }

    /**
     * The ids of the requested item types that are {@code convex_hull}, read from JSON items as
     * written; anything that is not an item object names no hull. O(items).
     */
    public static Set<String> hullItemTypes(Object items) {
        Set<String> hulls = new HashSet<>();
        if (items instanceof List<?> entries) {
            for (Object entry : entries) {
                if (entry instanceof Map<?, ?> item && "convex_hull".equals(item.get("shape_type"))
                        && item.get("id") instanceof String id) {
                    hulls.add(id);
                }
            }
        }
        return hulls;
    }

    /**
     * A fixed orientation from its item's vocabulary: an unknown code is {@code malformed} with the
     * vocabulary listed, six codes for a box, and a signed code fixing a non-hull is
     * {@code invalid_value}. Whether the item allows it is the admission check's rule. O(1).
     */
    public static void requireOrientation(Object value, boolean hull, String where, String field) {
        FixedPlacementException refusal = RequestRules.orientationRefusal(value, hull, field, where + ".orientation",
                (reason, at, detail) -> new FixedPlacementException(detail,
                        reason.equals("not_allowed") ? "malformed" : reason, at));
        if (refusal != null) {
            throw refusal;
        }
    }

    /**
     * A fixed placement's optional {@code placement_id} restates the id its result placement will
     * carry, with the position in ticks; null is absent. A non-string is {@code malformed}, like
     * every other shape error here; a string naming another placement is {@code invalid_value}.
     * O(1).
     */
    public static void requirePlacementId(Object value, String containerId, Point position, String itemType,
            String orientation, String where, String field) {
        if (value == null) {
            return;
        }
        String at = field + "/placement_id";
        if (!(value instanceof String stated)) {
            throw malformed(where + ".placement_id is a string", at);
        }
        // A coordinate past 2^53 - 1 has no canonical spelling, and no container holds it: the
        // admission check refuses such an entry as outside_container, so the id is not judged.
        if (Math.max(position.x(), Math.max(position.y(), position.z())) > CanonicalJson.MAX_EXACT_MAGNITUDE) {
            return;
        }
        String expected = PlacementId.of(containerId, position.x(), position.y(), position.z(), itemType, orientation);
        if (!stated.equals(expected)) {
            throw new FixedPlacementException(where + ".placement_id must be " + CanonicalJson.spelling(expected),
                    "invalid_value", at);
        }
    }

    /**
     * A point is an object of {@code x}, {@code y} and {@code z} measures; what a measure is, is
     * the length parser's business, except the values no parser should be handed at all.
     * {@code refuse} builds the caller's own refusal from its message and the pointer of the bad
     * value.
     */
    public static Map<?, ?> requirePoint(Object point, String where, String field,
            BiFunction<String, String, RuntimeException> refuse) {
        if (!(point instanceof Map<?, ?> object)) {
            throw refuse.apply(where + " is a point object", field);
        }
        List<String> unknown = JsonValue.namesOutside(object, AXES);
        if (!unknown.isEmpty()) {
            throw refuse.apply(where + " cannot carry " + CanonicalJson.spelling(unknown), field);
        }
        for (String axis : AXES) {
            Object value = object.get(axis);
            if (object.containsKey(axis) && (value == null || value instanceof Boolean || value instanceof List)) {
                throw refuse.apply(where + "." + axis + " is a measure", field + "/" + axis);
            }
        }
        return object;
    }

    private static Map<?, ?> requireEntry(Object raw, String where, String field, String unit,
            Set<String> hullTypes) {
        if (!(raw instanceof Map<?, ?> entry)) {
            throw malformed(where + " is an object", field);
        }
        List<String> unknown = JsonValue.namesOutside(entry, FIELDS);
        if (!unknown.isEmpty()) {
            throw malformed(where + " cannot carry " + CanonicalJson.spelling(unknown), field);
        }
        List<String> missing = REQUIRED.stream().filter(name -> !entry.containsKey(name)).toList();
        if (!missing.isEmpty()) {
            throw malformed(where + " needs " + CanonicalJson.spelling(missing), field);
        }
        for (String name : List.of("item_type", "container_type")) {
            if (!(entry.get(name) instanceof String text) || text.isEmpty()) {
                throw malformed(where + "." + name + " is a non-empty string", field + "/" + name);
            }
        }
        requireOrientation(entry.get("orientation"), hullTypes.contains(entry.get("item_type")), where,
                field + "/orientation");
        long instance = entry.containsKey("container_instance")
                ? JsonValue.integer(entry.get("container_instance")).orElse(0L)
                : 1;
        if (instance < 1) {
            throw malformed(where + ".container_instance counts from 1", field + "/container_instance");
        }
        Object position = entry.containsKey("position") ? entry.get("position") : Map.of();
        Map<?, ?> point = requirePoint(position, where + ".position", field + "/position",
                FixedPlacementShape::malformed);
        for (String axis : AXES) {
            if (point.containsKey(axis)) {
                requireCoordinate(point.get(axis), where + ".position." + axis, field + "/position/" + axis, unit);
            }
        }
        Point ticks = new Point(coordinate(point, "x", unit), coordinate(point, "y", unit), coordinate(point, "z", unit));
        requirePlacementId(entry.get("placement_id"), entry.get("container_type") + "#" + instance, ticks,
                (String) entry.get("item_type"), (String) entry.get("orientation"), where, field);
        return entry;
    }

    /**
     * A coordinate is read in the request's length unit here, so a negative or unreadable one is
     * refused as a malformed placement rather than surfacing later as a bare parse error.
     */
    private static void requireCoordinate(Object value, String where, String field, String unit) {
        MeasureReading.Verdict verdict = MeasureReading.verdict(value, MeasureReading.Kind.LENGTH, unit);
        if (verdict == MeasureReading.Verdict.NEGATIVE) {
            throw malformed(where + " cannot be negative", field);
        }
        // A coordinate past a long has no position this engine can hold; the reference reads it
        // and refuses the placement later, as outside its container.
        if (verdict == MeasureReading.Verdict.UNREADABLE || verdict == MeasureReading.Verdict.TOO_LARGE) {
            throw malformed(where + " is a measure", field);
        }
    }

    private static long coordinate(Map<?, ?> point, String axis, String unit) {
        return point.containsKey(axis) ? MeasureReading.ticks(point.get(axis), MeasureReading.Kind.LENGTH, unit) : 0;
    }

    private static FixedPlacementException malformed(String detail, String field) {
        return new FixedPlacementException(detail, "malformed", field);
    }
}
