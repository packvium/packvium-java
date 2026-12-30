package com.packvium.serialization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.packvium.Packer;
import com.packvium.config.PackingConfig;
import com.packvium.domain.Container;
import com.packvium.domain.FixedPlacement;
import com.packvium.domain.Item;
import com.packvium.domain.Point;
import com.packvium.domain.Rotation;
import com.packvium.unit.Length;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/**
 * Every malformed request of the shared request-error corpus is refused on the object path with
 * the refusal the JSON path gives.
 *
 * <p>Each case is built as objects with {@link RequestDecoder}'s own builders, but without the
 * JSON rules in front of them, and passed to {@link Packer#pack}. A refusal while an object is
 * built must carry the JSON path's exception class, code and reason with an empty field; a refusal
 * from {@code pack} must carry its field and message too. A case with no object form, or whose
 * difference is kept on purpose, is listed below with why; a listed case that starts matching
 * fails, so it has to leave the list. Runs when {@code PACKVIUM_TAG_ROOT} names a checkout of the
 * Packvium suite repository at the tag this release replays.
 */
class RequestObjectsCorpusTest {
    private static final String UNKNOWN_KEY = "an object has no place for a key its class does not declare";
    private static final String COERCED = "the decoder converts it, so the objects it builds are a different, "
            + "valid request";
    private static final String OUTPUT = "the output units are arguments of the result encoder, not part of the "
            + "objects packed";
    private static final String CONSTRUCTOR_FIRST = "two faults: a constructor refuses its own value as the object "
            + "is built, before Packer.pack walks the request in the JSON order";
    private static final String NEGATIVE_POSITION = "a Point cannot hold a negative coordinate; the measure it is "
            + "read with refuses it as negative_measure, where the JSON path names the placement";
    private static final String ENUM = "the object holds an enum constant, which cannot hold a stranger";
    private static final String UNITS = "the request's length unit is an argument of each measure, not an object";
    private static final String BOOLEAN = "a Java boolean holds only true or false";
    private static final String SEED = "a PackingConfig holds the seed as a long, which cannot hold it; the decoder "
            + "that builds it refuses it first";
    private static final String NOT_HELD = "a Length or Weight holds a long, which cannot hold this many ticks";
    private static final String LONG_QUANTITY = "an Item holds its quantity as a long, which cannot hold it; the "
            + "decoder that builds it refuses it first";
    private static final String EXACT_LONG = "JavaScript has already rounded a JSON number past 2^53 - 1, so the JSON "
            + "path asks for a string; an object holds the exact long, a valid weight";
    private static final String NOT_A_BOX = "an obstacle's origin, or its list of more boxes, that is not one has no "
            + "object form";
    private static final String TAG_SET = "an Item or a Container holds its tag lists as sets of strings, built from "
            + "a list before any rule of the request is applied";
    private static final String TEXT = "the object holds a String, which cannot hold a number or a list";
    private static final String GEOMETRY_FIRST = "the constructor measures the box against its container or its own "
            + "height before Packer.pack reads the ceiling";

    /** Cases with no object form: the value cannot be held, or the decoder changes it. */
    private static final Map<String, String> NOT_OBJECTS = notObjects();

    /** Cases the object path answers differently on purpose. */
    private static final Map<String, String> DIFFERENT_ON_PURPOSE = differentOnPurpose();

    /** Pinned, so the skip set cannot grow without this line changing too. */
    private static final int SKIPPED = 204;

    private static Map<String, String> differentOnPurpose() {
        Map<String, String> cases = new LinkedHashMap<>();
        cases.put("configuration-objective-unknown", "an unknown objective keeps UnknownObjectiveException");
        cases.put("configuration-solver-unknown", "an unknown solver keeps UnknownSolverException");
        cases.put("container-access-direction-unknown", "an unknown direction keeps its own refusal");
        cases.put("item-accepts-stacking-groups-entry-empty", "a set's index counts in code-point order");
        cases.put("an-item-id-before-its-quantity", CONSTRUCTOR_FIRST);
        cases.put("item-ids-before-containers", CONSTRUCTOR_FIRST);
        cases.put("container-ids-before-fixed-placements", CONSTRUCTOR_FIRST);
        cases.put("currency-before-configuration", CONSTRUCTOR_FIRST);
        cases.put("container-gusseted-bag-side-gusset-depth-past-the-ceiling", GEOMETRY_FIRST);
        for (String field : List.of("container.made_to_measure.increment.height",
                "container.made_to_measure.increment.length", "container.made_to_measure.minimum.height",
                "container.made_to_measure.minimum.length", "container.made_to_measure.minimum.width",
                "container.obstacles.dimensions.length", "container.obstacles.origin.x",
                "container.obstacles.origin.y", "container.obstacles.origin.z", "item.nesting_height")) {
            cases.put(field + "=2^53 ticks", GEOMETRY_FIRST);
        }
        return cases;
    }

    private static Map<String, String> notObjects() {
        Map<String, String> cases = new LinkedHashMap<>();
        cases.put("request-not-object", "a request that is not an object has no objects");
        cases.put("items-missing", "Packer.pack takes the items as an argument");
        cases.put("items-not-list", "Packer.pack takes the items as a list of Item");
        cases.put("item-not-object", "an item that is not an object is not an Item");
        cases.put("containers-missing", "Packer.pack takes the containers as an argument");
        cases.put("configuration-not-object", "a configuration that is not an object is not a PackingConfig");
        cases.put("effort-not-object", "an effort budget that is not an object is not an EffortBudget");
        cases.put("container-made-to-measure-not-object", "a machine that is not an object is not a MadeToMeasure");
        cases.put("container-deformable-boundary-not-object", "the object holds the bag's kind, not a block");
        cases.put("container-deformable-boundary-kind-missing", "the object holds the bag's kind, not a block");
        cases.put("item-id-missing", "Item requires an id");
        cases.put("item-dimensions-missing", "Item requires dimensions");
        cases.put("item-side-missing", "Dimensions requires all three sides");
        cases.put("container-made-to-measure-minimum-missing", "MadeToMeasure requires a minimum");
        cases.put("container-made-to-measure-increment-missing", "MadeToMeasure requires an increment");
        cases.put("rate-brackets-not-list", "RateTable holds its brackets as a list");
        cases.put("solver-profile-unknown", "SolverProfile has no such constant");
        cases.put("configuration-key-unknown-before-bad-value", "SolverProfile has no such constant, and " + UNKNOWN_KEY);
        for (String name : List.of("configuration-key-unknown", "configuration-key-unknown-null",
                "configuration-key-unknown-escaped", "configuration-keys-unknown-first-in-code-point-order",
                "effort-key-unknown", "container-deformable-boundary-key-unknown",
                "container-made-to-measure-key-unknown", "unknown-configuration-key-before-its-values",
                "an-unknown-boundary-key-before-a-missing-gusset", "container-gusseted-bag-key-unknown",
                "container-pallet-overhang-limit-key-unknown")) {
            cases.put(name, UNKNOWN_KEY);
        }
        cases.put("unsupported-before-units", "an unsupported field has no object form");
        cases.put("unsupported-before-an-item", "an unsupported field has no object form");
        cases.put("container-flat-bag-with-access-directions", "an empty list is how an object leaves the field out");
        cases.put("container-flat-bag-orientation", "bagOrientation defaults to flat, so a flat bag that names it "
                + "cannot be told apart from one that does not");
        cases.put("item-hull-vertices-not-list", "an Item holds its hull vertices as a list of points; a number is "
                + "not one");
        // F-2: an Item and a Container hold their tag lists as sets of strings.
        for (String name : List.of("item-tags-not-list", "item-incompatible-tags-not-list",
                "item-eligible-container-tags-not-list", "container-tags-not-list", "item-tag-lists-before-booleans",
                "item-hull-vertices-before-tag-lists", "container-tag-limits-before-tags")) {
            cases.put(name, TAG_SET);
        }
        cases.put("item-incompatible-tags-entry-null", "a set of tags cannot hold null");
        // F-10: a list field written as an object keyed "0", "1", ...; the objects hold lists.
        for (String name : List.of("item-allowed-rotations-index-keyed-object", "item-tags-index-keyed-object", "container-access-directions-index-keyed-object", "items-index-keyed-object")) {
            cases.put(name, "a Map where a list belongs; the objects are built from lists, not maps");
        }
        // F-1: a Point holds a long of ticks, which cannot hold these coordinates.
        for (String name : List.of("fixed-position-whole-number-past-2^53", "fixed-position-whole-number-past-2^63",
                "fixed-position-1e300", "fixed-placement-id-beside-a-whole-number-past-2^53")) {
            cases.put(name, NOT_HELD);
        }
        cases.put("fixed-position-negative-past-2^53", NEGATIVE_POSITION);
        for (String name : List.of("item-id-number", "item-quantity-text", "item-accepts-stacking-groups-not-list",
                "container-access-directions-not-list", "effort-limit-text", "item-stacking-group-number",
                "item-accepts-stacking-groups-entry-number", "item-tags-entry-number",
                "item-eligible-container-tags-entry-number", "container-tags-entry-number")) {
            cases.put(name, COERCED);
        }
        for (String spelling : List.of("2^63+1", "2^64+1", "1e300", "-1e300", "7.5", "\"7\"", "true",
                "0.5", "1e-1", "[]", "{}", "[7]", "{\"value\":7}", "\"\"", "false", "-(2^63+1)", "-1e22",
                "1e16", "123456789012345678901234567890")) {
            cases.put("configuration.seed=" + spelling, SEED);
        }
        for (String spelling : List.of("2^64+1", "-(2^64+1)", "10^308", "-10^308")) {
            cases.put("item.quantity=" + spelling, LONG_QUANTITY);
        }
        cases.put("item.dimensions.length=2^64+1", NOT_HELD);
        cases.put("item.dimensions.length=10^308", NOT_HELD);
        cases.put("container-pallet-overhang-limit-not-object", "a limit that is not an object is not an OverhangLimit");
        cases.put("container-pallet-overhang-limit-length-missing", "OverhangLimit requires a length");
        cases.put("container-pallet-overhang-limit-width-missing", "OverhangLimit requires a width");
        for (String name : List.of("currency-list", "currency-number", "rate-table-currency-number",
                "fixed-placement-id-not-a-string")) {
            cases.put(name, TEXT);
        }
        cases.put("fixed-position-unparsable", "a Point holds integer ticks, not text");
        for (String axis : List.of("x", "y", "z")) {
            cases.put("fixed_placements.position." + axis + "=\"-1\"", NEGATIVE_POSITION);
            cases.put("fixed_placements.position." + axis + "=-1", NEGATIVE_POSITION);
        }
        for (String name : List.of("item-allowed-rotations-not-list", "item-allowed-rotation-unknown",
                "item-allowed-rotation-lowercase", "item-shape-type-unknown", "fixed-orientation-unknown",
                "configuration-solvers-not-list", "fixed-orientation-reflection-on-a-hull",
                "item-allowed-rotation-legacy-spelled-signed-on-a-hull", "item-allowed-rotation-reflection-on-a-hull",
                "item-allowed-rotation-signed-beside-an-unknown-shape")) {
            cases.put(name, ENUM);
        }
        for (String name : List.of("output-not-object", "output-length-unit-unknown", "output-weight-unit-unknown",
                "output-before-configuration", "output-before-currency")) {
            cases.put(name, OUTPUT);
        }
        // The request's length unit is an argument of each measure, not an object of its own.
        cases.put("units-not-object", UNITS);
        cases.put("units-list", UNITS);
        for (String name : List.of("units-weight", "units-unknown-key", "units-unknown-key-null",
                "units-unknown-keys-first-in-code-point-order", "unknown-units-key-before-its-length")) {
            cases.put(name, UNITS);
        }
        for (String value : List.of("text", "text-true", "zero", "one", "list")) {
            for (String name : List.of("keep-upright", "stackable", "must-be-on-floor")) {
                cases.put("item-" + name + "-" + value, BOOLEAN);
            }
            cases.put("configuration-require-placement-coordinates-" + value, BOOLEAN);
        }
        for (String name : List.of("an-item-quantity-before-its-booleans", "item-booleans-in-schema-order",
                "configuration-boolean-before-effort-budget", "configuration-boolean-before-items",
                "item-boolean-before-empty-rotations")) {
            cases.put(name, BOOLEAN);
        }
        for (String field : List.of("container.made_to_measure.tare_per_square_metre", "container.max_payload",
                "container.max_stack_density", "container.tare_weight", "item.max_top_load", "item.weight")) {
            cases.put(field + "=2^63 ticks", NOT_HELD);
            cases.put(field + "=2^53 as a number", EXACT_LONG);
        }
        for (String name : List.of("item-length-fraction-far-longer-numerator",
                "item-side-beyond-native-integers", "item-side-vast-mixed-fraction",
                "item-side-vast-with-a-unit-suffix", "item-side-whole-beyond-exact", "item-side-5000-digits",
                "item-side-5000-digit-numerator", "item-length-json-number-1e21", "item-weight-json-number-beyond-i64")) {
            cases.put(name, NOT_HELD);
        }
        for (String value : List.of("empty-string", "false", "nonempty-list", "zero")) {
            cases.put("obstacle-origin-" + value, NOT_A_BOX);
            cases.put("obstacle-additional-origin-" + value, NOT_A_BOX);
        }
        cases.put("axles-not-list", "a Container holds its axles as a pair of Axle");
        cases.put("axles-empty", "a Container holds its axles as a pair of Axle");
        cases.put("axles-one", "a Container holds its axles as a pair of Axle");
        cases.put("axles-three", "a Container holds its axles as a pair of Axle");
        cases.put("axles-entry-not-object", "an axle that is not an object is not an Axle");
        cases.put("axles-position-missing", "Axle requires a position");
        cases.put("axles-position-null", "Axle requires a position");
        cases.put("axles-position-not-measure", "a list is no Length, so no Axle can be built from it");
        cases.put("obstacle-additional-boxes-not-list", NOT_A_BOX);
        return cases;
    }

    @Test
    void theSkipSetIsPinnedAndNamesOnlyCorpusCases() throws IOException {
        Map<String, Object> corpus = corpus();
        Map<String, String> skips = skips();
        assertTrue(NOT_OBJECTS.keySet().stream().noneMatch(DIFFERENT_ON_PURPOSE::containsKey));
        assertTrue(corpus.keySet().containsAll(skips.keySet()), "a skip names no corpus case");
        assertEquals(SKIPPED, skips.size());
        assertTrue(corpus.size() - SKIPPED > 100, "the corpus quietly emptied itself");
    }

    @Test
    void theObjectPathRefusesAsTheJsonPathDoes() throws IOException {
        List<String> differences = new ArrayList<>();
        for (Map.Entry<String, Object> entry : corpus().entrySet()) {
            if (skips().containsKey(entry.getKey())) {
                continue;
            }
            Outcome outcome = outcome(entry.getValue());
            if (!outcome.same()) {
                differences.add(entry.getKey() + ": " + outcome);
            }
        }
        assertEquals(List.of(), differences);
    }

    @Test
    void aSkippedCaseStillDiffers() throws IOException {
        List<String> matching = new ArrayList<>();
        for (Map.Entry<String, Object> entry : corpus().entrySet()) {
            if (skips().containsKey(entry.getKey()) && outcome(entry.getValue()).same()) {
                matching.add(entry.getKey());
            }
        }
        assertEquals(List.of(), matching, "a skip that matches has been fixed, and must leave its list");
    }

    private static Map<String, String> skips() {
        Map<String, String> skips = new HashMap<>(NOT_OBJECTS);
        skips.putAll(DIFFERENT_ON_PURPOSE);
        return skips;
    }

    private static Map<String, Object> corpus() throws IOException {
        String root = System.getenv("PACKVIUM_TAG_ROOT");
        assumeTrue(root != null, "PACKVIUM_TAG_ROOT not set");
        Path path = Path.of(root, "conformance", "request_errors", "corpus.json");
        assumeTrue(Files.exists(path), "no request-error corpus at the tag");
        Map<?, ?> document = (Map<?, ?>) JsonReader.parse(Files.readString(path, StandardCharsets.UTF_8));
        assertEquals("packvium-request-error-corpus/v1", document.get("format"));
        Map<String, Object> cases = new TreeMap<>();
        for (Object raw : (List<?>) document.get("cases")) {
            Map<?, ?> entry = (Map<?, ?>) raw;
            cases.put((String) entry.get("name"), entry.get("request"));
        }
        return cases;
    }

    private static Outcome outcome(Object request) {
        RuntimeException json = null;
        try {
            RequestPacker.pack(request);
        } catch (RuntimeException error) {
            json = error;
        }
        Objects.requireNonNull(json, "the JSON path answered a malformed request");
        Built built;
        try {
            built = objects(request);
        } catch (RuntimeException error) {
            return new Outcome(json, error, "constructor");
        }
        try {
            new Packer(built.config()).pack(built.items(), built.containers(), built.fixed(), built.currency());
        } catch (RuntimeException error) {
            return new Outcome(json, error, "pack");
        }
        return new Outcome(json, null, "pack");
    }

    /** The request as objects, built by the decoder's own builders without the rules before them. */
    private static Built objects(Object request) {
        Fields data = new Fields(request, "request");
        String unit = data.child("units").text("length", "mm");
        PackingConfig config = (PackingConfig) builder("config", data.child("configuration"), unit);
        List<Item> items = new ArrayList<>();
        for (Object entry : (List<?>) data.required("items")) {
            items.add((Item) builder("item", new Fields(entry, "item"), unit));
        }
        List<Container> containers = new ArrayList<>();
        for (Object entry : (List<?>) data.required("containers")) {
            containers.add((Container) builder("container", new Fields(entry, "container"), unit));
        }
        List<FixedPlacement> fixed = new ArrayList<>();
        for (Object entry : data.list("fixed_placements")) {
            fixed.add(fixedPlacement(new Fields(entry, "fixed_placement"), unit));
        }
        Object currency = data.raw("currency");
        return new Built(config, items, containers, fixed, currency == null ? null : String.valueOf(currency));
    }

    /** The decoder's placement reader without the shape rules in front of it. */
    private static FixedPlacement fixedPlacement(Fields entry, String unit) {
        Fields position = entry.child("position");
        Point origin = new Point(coordinate(position, "x", unit), coordinate(position, "y", unit),
                coordinate(position, "z", unit));
        Object instance = entry.raw("container_instance");
        Rotation rotation = Rotation.fromCode(entry.raw("orientation"));
        if (rotation == null) {
            throw new IllegalArgumentException("no rotation is named " + entry.raw("orientation"));
        }
        Object placementId = entry.raw("placement_id");
        return new FixedPlacement((String) entry.raw("item_type"), (String) entry.raw("container_type"), origin,
                rotation, instance == null ? 1 : ((Number) instance).longValue(),
                Optional.ofNullable(placementId == null ? null : String.valueOf(placementId)));
    }

    private static long coordinate(Fields position, String axis, String unit) {
        return Length.parse(position.has(axis) ? position.raw(axis) : 0L, unit).ticks();
    }

    private static Object builder(String name, Fields fields, String unit) {
        try {
            Method method = RequestDecoder.class.getDeclaredMethod(name, Fields.class, String.class);
            method.setAccessible(true);
            return method.invoke(null, fields, unit);
        } catch (InvocationTargetException failure) {
            if (failure.getCause() instanceof RuntimeException error) {
                throw error;
            }
            throw new IllegalStateException(failure.getCause());
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private record Built(PackingConfig config, List<Item> items, List<Container> containers,
            List<FixedPlacement> fixed, String currency) {
    }

    private record Outcome(RuntimeException json, RuntimeException objects, String stage) {
        boolean same() {
            if (!(objects instanceof InvalidRequestException error) || !(json instanceof InvalidRequestException wire)
                    || !wire.getClass().isInstance(error)) {
                return false;
            }
            if (!error.errorCode().equals(wire.errorCode()) || !error.reason().equals(wire.reason())) {
                return false;
            }
            if (stage.equals("constructor")) {
                return error.field().isEmpty();
            }
            return error.field().equals(wire.field()) && error.getMessage().equals(wire.getMessage());
        }

        @Override
        public String toString() {
            return "json " + describe(json) + "; objects at " + stage + " " + describe(objects);
        }

        private static String describe(RuntimeException error) {
            if (error == null) {
                return "accepted";
            }
            if (error instanceof InvalidRequestException refusal) {
                return error.getClass().getSimpleName() + "(" + refusal.errorCode() + ", " + refusal.reason() + ", "
                        + refusal.field() + ", " + error.getMessage() + ")";
            }
            return error.getClass().getSimpleName() + "(" + error.getMessage() + ")";
        }
    }
}
