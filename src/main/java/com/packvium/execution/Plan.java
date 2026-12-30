package com.packvium.execution;

import com.packvium.support.CanonicalJson;
import com.packvium.support.JsonValue;
import com.packvium.support.PythonRepr;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * An execution plan derived from an already validated packing result.
 *
 * <p>Every Packvium engine builds the same plan, <strong>byte for byte</strong> in
 * {@link #canonicalJson}.
 * That bar is why several things here look more careful than they need to for Java alone:
 * integers are checked rather than trusted, keys are emitted in a fixed order, and no value is
 * ever formatted through a locale-sensitive path.
 *
 * <p>The adapter imports no solver and no validator, holds no registry and reads no clock.
 * Everything it emits is a function of the request and result it was handed -- the decoded
 * JSON values {@link com.packvium.serialization.JsonReader} yields, or the map
 * {@link com.packvium.serialization.ResultEncoder} builds -- and the plan is an immutable
 * tree of the same kind.
 *
 * <p>Two rules do most of the work, and both are about not quietly becoming a decision-maker:
 * authoritative solver facts and human-readable text are separated in the <em>output</em>
 * rather than only in the prose, and every presentation string names the fields it came from.
 * {@link #build} is O(p + u + a·s) for p placements, u unplaced items and a alternatives with
 * score vectors of length s, plus O(p log p) per injected loading order for its permutation
 * check.
 */
public final class Plan {
    /**
     * The plan's own format tag. Not the packing schema's version, and it does not move with
     * it: a result can gain fields without changing what a plan says.
     */
    public static final String FORMAT = "packvium-execution-plan/v1";

    /**
     * What a {@code score} index means is a property of the request's objective, which this
     * adapter does not know. Naming an index it cannot explain would be inventing meaning.
     */
    public static final String UNNAMED_AXIS = "unnamed objective axis";

    private static final List<String> AXES = List.of("x", "y", "z");
    private static final BigInteger LONG_MIN = BigInteger.valueOf(Long.MIN_VALUE);
    private static final BigInteger LONG_MAX = BigInteger.valueOf(Long.MAX_VALUE);

    private Plan() {
    }

    /**
     * A placement reference every Packvium engine agrees on, for one placement in one container.
     *
     * <p>{@code containerIndex} is the container's position, never its {@code id}:
     * the shared canonical projection of a result drops ids, because an id is "an instance count rather than a semantic property". Position
     * is read from {@code ticks}, the exact integer, and never from {@code value}, the
     * rendering the same {@code exactScalar} also carries.
     */
    public static Map<String, Object> placementReference(int containerIndex, Map<String, ?> placement) {
        return reference(containerIndex, placement);
    }

    /**
     * The reference's checks in its order: the placement an object, {@code position} present and
     * an object, {@code item_type}, {@code orientation}, then each axis present and an object with
     * a {@code ticks} that is an exact integer. A missing or non-object field is refused by its
     * path inside the placement, as the reference words it. O(1).
     */
    private static Map<String, Object> reference(int containerIndex, Object value) {
        Map<?, ?> placement = object(value, "placement");
        Map<?, ?> position = object(field(placement, "position", "position"), "position");
        Object itemType = field(placement, "item_type", "item_type");
        Object orientation = field(placement, "orientation", "orientation");
        Map<String, Object> ticks = new LinkedHashMap<>();
        for (String axis : AXES) {
            String path = "position." + axis;
            Map<?, ?> scalar = object(field(position, axis, path), path);
            ticks.put(axis, exactInteger(field(scalar, "ticks", path + ".ticks"), path + ".ticks"));
        }
        Map<String, Object> reference = new LinkedHashMap<>();
        reference.put("container_index", (long) containerIndex);
        reference.put("item_type", frozen(itemType));
        reference.put("orientation", frozen(orientation));
        reference.put("position_ticks", Collections.unmodifiableMap(ticks));
        return Collections.unmodifiableMap(reference);
    }

    /** {@code holder[key]}, refused by {@code path} when absent; a present null is returned. O(1). */
    private static Object field(Map<?, ?> holder, String key, String path) {
        if (!holder.containsKey(key)) {
            throw missing(path);
        }
        return holder.get(key);
    }

    /** {@code value} when it is a JSON object; a null or any other value is a missing field. O(1). */
    private static Map<?, ?> object(Object value, String path) {
        if (value instanceof Map<?, ?> members) {
            return members;
        }
        throw missing(path);
    }

    private static ExecutionPlanException missing(String path) {
        return new ExecutionPlanException(
                "placement is missing a field the reference is built from: " + PythonRepr.string(path));
    }

    /** {@link #build(Map, Map, Map)} with no engine-computed loading order for any container. */
    public static Map<String, Object> build(Map<String, ?> request, Map<String, ?> result) {
        return build(request, result, Map.of());
    }

    /**
     * Derive the execution plan for one validated result.
     *
     * @param loadingOrders container index to the engine-computed order its placements load in
     */
    public static Map<String, Object> build(Map<String, ?> request, Map<String, ?> result,
            Map<Integer, List<Integer>> loadingOrders) {
        Objects.requireNonNull(request, "request");
        if (result.get("status") == null) {
            throw new ExecutionPlanException("a result without a status is not a validated result");
        }
        List<?> containers = list(result.get("containers"), "containers");
        List<Object> winnerScore = scores(result.get("score"));

        List<Object> planContainers = new ArrayList<>(containers.size());
        for (int index = 0; index < containers.size(); index++) {
            Map<?, ?> container = map(containers.get(index), "containers[]");
            List<?> placements = list(container.get("placements"), "placements");
            Map<String, Object> facts = new LinkedHashMap<>();
            facts.put("container_type", frozen(container.get("container_type")));
            facts.put("placement_count", (long) placements.size());
            facts.put("volume_utilization", frozen(container.get("volume_utilization")));
            Map<String, Object> planContainer = new LinkedHashMap<>();
            planContainer.put("container_index", (long) index);
            planContainer.put("facts", Collections.unmodifiableMap(facts));
            planContainer.putAll(steps(index, placements, loadingOrders.get(index)));
            planContainers.add(Collections.unmodifiableMap(planContainer));
        }

        List<Object> unplaced = new ArrayList<>();
        for (Object entry : list(result.get("unpacked_items"), "unpacked_items")) {
            unplaced.add(unplacedEntry(map(entry, "unpacked_items[]")));
        }

        List<?> offered = list(result.get("alternatives"), "alternatives");
        List<Object> alternatives = new ArrayList<>(offered.size());
        for (int index = 0; index < offered.size(); index++) {
            alternatives.add(alternative(index, winnerScore, map(offered.get(index), "alternatives[]")));
        }

        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("status", frozen(result.get("status")));
        facts.put("score", winnerScore);
        facts.put("feasibility", frozen(result.get("feasibility")));
        facts.put("optimality", frozen(result.get("optimality")));
        facts.put("container_count", (long) containers.size());

        Map<String, Object> plan = new LinkedHashMap<>();
        plan.put("format", FORMAT);
        plan.put("objective", frozen(result.get("objective")));
        plan.put("facts", Collections.unmodifiableMap(facts));
        plan.put("containers", Collections.unmodifiableList(planContainers));
        // Often empty, and not for one reason. Four produce an empty list: the `fast` profile
        // runs a single solver, stops the start loop once the grid lattice packs
        // everything, only one start completed, or `alternatives: 1` -- the cap counts the
        // winner. An empty list is well-formed and is never an error.
        plan.put("alternatives", Collections.unmodifiableList(alternatives));
        plan.put("unplaced", Collections.unmodifiableList(unplaced));
        return Collections.unmodifiableMap(plan);
    }

    /**
     * The one byte-comparable spelling of a plan: RFC 8785, shared with the operational artifact
     * and the same in every engine.
     *
     * <p>Cross-language equality is asserted on this string rather than on a parsed tree, so
     * key order and whitespace cannot make two identical plans look different. Until 1.3.0 this
     * was Python's {@code json.dumps(sort_keys=True)}: the same bytes for every plan the corpus
     * produces, but not for a key outside the Basic Multilingual Plane or a float, where the
     * four adapters disagreed. O(N + K log K), as {@link CanonicalJson#encode} is.
     *
     * @throws com.packvium.support.CanonicalJsonException when a value has no canonical spelling
     */
    public static String canonicalJson(Map<String, ?> plan) {
        return CanonicalJson.encode(plan);
    }

    /**
     * The operator sequence for one container, or an honest absence of one.
     *
     * <p>The engines compute a loading order from domain objects this adapter never sees, so
     * it is injected: a caller who has the order passes it, one who does not gets none.
     * Falling back to the order placements happen to appear in would present an artifact of
     * how the solver walked its candidates as a safe order to lift boxes in.
     */
    private static Map<String, Object> steps(int containerIndex, List<?> placements, List<Integer> loadingOrder) {
        List<Object> steps = new ArrayList<>(placements.size());
        if (loadingOrder == null) {
            for (Object placement : placements) {
                steps.add(Map.of("placement", stepReference(containerIndex, placement)));
            }
            return orderedSteps("unavailable", steps);
        }
        if (!isPermutation(loadingOrder, placements.size())) {
            throw new ExecutionPlanException("loading order for container " + containerIndex
                    + " is not a permutation of its " + placements.size() + " placements");
        }
        for (int step = 0; step < loadingOrder.size(); step++) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("sequence", (long) step + 1);
            entry.put("placement", stepReference(containerIndex, placements.get(loadingOrder.get(step))));
            steps.add(Collections.unmodifiableMap(entry));
        }
        return orderedSteps("loading", steps);
    }

    /**
     * {@link #placementReference} plus the result placement's {@code placement_id}, copied rather
     * than derived, when the result carries one. A canonical projection (a golden) has no ids, so
     * its plan keeps the bytes it always had. A lock set read from a plan takes the id from here.
     */
    private static Map<String, Object> stepReference(int containerIndex, Object value) {
        Map<String, Object> reference = reference(containerIndex, value);
        Map<?, ?> placement = (Map<?, ?>) value; // reference() has refused anything but an object
        if (!placement.containsKey("placement_id")) {
            return reference;
        }
        Object identifier = placement.get("placement_id");
        if (!(identifier instanceof String text) || text.isEmpty()) {
            throw new ExecutionPlanException("placement_id " + CanonicalJson.spelling(identifier)
                    + " is not a non-empty string");
        }
        Map<String, Object> carried = new LinkedHashMap<>(reference);
        carried.put("placement_id", text);
        return Collections.unmodifiableMap(carried);
    }

    private static Map<String, Object> orderedSteps(String order, List<Object> steps) {
        Map<String, Object> sequence = new LinkedHashMap<>();
        sequence.put("order", order);
        sequence.put("steps", Collections.unmodifiableList(steps));
        return sequence;
    }

    private static boolean isPermutation(List<Integer> order, int size) {
        List<Integer> sorted = new ArrayList<>(order);
        sorted.sort(null);
        if (sorted.size() != size) {
            return false;
        }
        for (int index = 0; index < size; index++) {
            if (sorted.get(index) != index) {
                return false;
            }
        }
        return true;
    }

    private static Map<String, Object> unplacedEntry(Map<?, ?> item) {
        Object level = member(item.get("proof"), "level");
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("item_type", frozen(item.get("item_type")));
        facts.put("reason", frozen(item.get("reason")));
        // Carried through unchanged. Softening `observed` into "could not fit" would turn an
        // honest limit into a false certainty.
        facts.put("proof_level", frozen(level));
        facts.put("details", frozen(list(item.get("details"), "details")));
        String summary = "Not packed: " + Objects.toString(item.get("reason"), "") + " ("
                + Objects.toString(level, "") + ").";
        return entry(facts, summary, List.of("unpacked_items[].reason", "unpacked_items[].proof.level"));
    }

    private static Map<String, Object> alternative(int index, List<Object> winnerScore, Map<?, ?> alternative) {
        List<Object> score = scores(alternative.get("score"));
        Map<String, Object> difference = firstDifference(winnerScore, score);
        String summary = difference == null
                ? "This option scored identically to the chosen one on every objective axis; "
                        + "the score does not record why one was taken."
                : "This option differs first at objective axis " + difference.get("index") + " (" + UNNAMED_AXIS
                        + "): chosen " + difference.get("winner") + ", this " + difference.get("alternative") + ".";
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("alternative_index", (long) index);
        facts.put("score", score);
        facts.put("status", frozen(alternative.get("status")));
        facts.put("first_difference", difference);
        // Deliberately not "it lost because it is taller". The solver recorded a score, not a
        // cause; naming a cause would be a claim nothing in the result supports.
        return entry(facts, summary, List.of("score", "alternatives[].score"));
    }

    private static Map<String, Object> entry(Map<String, Object> facts, String summary, List<String> cites) {
        Map<String, Object> presentation = new LinkedHashMap<>();
        presentation.put("summary", summary);
        presentation.put("cites", cites);
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("facts", Collections.unmodifiableMap(facts));
        entry.put("presentation", Collections.unmodifiableMap(presentation));
        return Collections.unmodifiableMap(entry);
    }

    /**
     * The first index at which two score vectors differ, and by how much.
     *
     * <p>Never a blended number. The portfolio compared these lexicographically, so the first
     * differing index <em>is</em> the decision; weighting the vector would replace a decision
     * that was made with one that was not.
     */
    private static Map<String, Object> firstDifference(List<Object> winner, List<Object> loser) {
        int shared = Math.min(winner.size(), loser.size());
        for (int index = 0; index < shared; index++) {
            BigInteger chosen = wide(winner.get(index));
            BigInteger other = wide(loser.get(index));
            if (!chosen.equals(other)) {
                Map<String, Object> difference = new LinkedHashMap<>();
                difference.put("index", (long) index);
                difference.put("winner", winner.get(index));
                difference.put("alternative", loser.get(index));
                difference.put("difference", exact(other.subtract(chosen)));
                return Collections.unmodifiableMap(difference);
            }
        }
        if (winner.size() != loser.size()) {
            throw new ExecutionPlanException("score vectors of different length cannot be compared lexicographically");
        }
        return null;
    }

    /**
     * A result's or an alternative's score: absent or null reads as empty, a list as its exact
     * integers, and anything else is refused rather than read -- unlike the other lists, an empty
     * value such as {@code 0} or {@code ""} is refused too, as the reference refuses it.
     * A fraction is refused rather than truncated: {@code int()} once turned 12.7 into 12 and
     * printed a different score. O(s).
     */
    private static List<Object> scores(Object value) {
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof List<?> entries)) {
            throw new ExecutionPlanException("score must be a list of exact integers");
        }
        List<Object> out = new ArrayList<>(entries.size());
        for (Object element : entries) {
            out.add(exactInteger(element, "score"));
        }
        return Collections.unmodifiableList(out);
    }

    /** One entry {@link #scores} has already held to an exact integer, widened for subtraction. */
    private static BigInteger wide(Object entry) {
        return entry instanceof BigInteger big ? big : BigInteger.valueOf((Long) entry);
    }

    /**
     * A score entry or a coordinate in ticks, refused unless it is an exact integer: never a
     * boolean, a fraction or a string. A whole fraction (12.0) is that integer, because JavaScript
     * cannot tell the two apart once the text is parsed. An integer past 64 bits is carried as the
     * exact value, never wrapped, so the canonical writer refuses it as
     * {@code number_out_of_range}, as it refuses one past 2^53. O(1).
     */
    private static Number exactInteger(Object value, String what) {
        if (value instanceof Long || value instanceof Integer) {
            return ((Number) value).longValue();
        }
        if (value instanceof BigInteger big) {
            return big.bitLength() < Long.SIZE ? (Number) big.longValue() : big;
        }
        Optional<Long> whole = JsonValue.integer(value);
        if (whole.isPresent()) {
            return whole.get();
        }
        throw new ExecutionPlanException(
                what + " must be an exact integer, got " + PythonRepr.string(spelling(value)));
    }

    /** Python's {@code str()} of the refused value; a {@code double} only a direct caller can pass. */
    private static String spelling(Object value) {
        return value instanceof Double floating ? PythonRepr.floating(floating) : PythonRepr.str(value);
    }

    private static long exact(BigInteger value) {
        if (value.compareTo(LONG_MIN) < 0 || value.compareTo(LONG_MAX) > 0) {
            throw new ExecutionPlanException("integer " + value + " is outside the 64-bit range");
        }
        return value.longValue();
    }

    /**
     * A JSON array as a list, and an absent one as empty. The Python engine reads these fields as
     * {@code list(value or ())}, so the other empty values -- {@code {}}, {@code ""}, {@code 0},
     * {@code false} -- are empty too, as PHP's {@code Plan::sequence} has read them since 1.3.0;
     * any other non-list has no entries to describe.
     */
    private static List<?> list(Object value, String field) {
        if (value instanceof List<?> elements) {
            return elements;
        }
        if (isEmptyValue(value)) {
            return List.of();
        }
        throw new ExecutionPlanException("'" + field + "' must be a list, got " + describe(value));
    }

    private static boolean isEmptyValue(Object value) {
        return value == null || Boolean.FALSE.equals(value) || "".equals(value)
                || (value instanceof Map<?, ?> members && members.isEmpty())
                || (value instanceof Long number && number == 0) || (value instanceof Integer number && number == 0)
                || (value instanceof BigInteger number && number.signum() == 0)
                || (value instanceof BigDecimal number && number.signum() == 0);
    }

    private static Map<?, ?> map(Object value, String field) {
        if (value instanceof Map<?, ?> members) {
            return members;
        }
        throw new ExecutionPlanException("'" + field + "' must be an object, got " + describe(value));
    }

    /** One member of an object, or null when the value is no object or lacks it, as {@code ??} reads it. */
    private static Object member(Object value, String name) {
        return value instanceof Map<?, ?> members ? members.get(name) : null;
    }

    private static String describe(Object value) {
        return value == null ? "null" : value.getClass().getSimpleName();
    }

    /** A deep, unmodifiable copy of a value carried through, so the plan never aliases the caller's tree. */
    private static Object frozen(Object value) {
        if (value instanceof Map<?, ?> members) {
            Map<String, Object> copy = new LinkedHashMap<>();
            members.forEach((name, member) -> copy.put(name.toString(), frozen(member)));
            return Collections.unmodifiableMap(copy);
        }
        if (value instanceof List<?> elements) {
            List<Object> copy = new ArrayList<>(elements.size());
            elements.forEach(element -> copy.add(frozen(element)));
            return Collections.unmodifiableList(copy);
        }
        return value;
    }
}
