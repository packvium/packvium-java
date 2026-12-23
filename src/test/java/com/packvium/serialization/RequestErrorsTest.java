package com.packvium.serialization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.packvium.config.EffortBudget;
import com.packvium.config.PackingConfig;
import com.packvium.config.SolverProfile;
import com.packvium.support.RequestRules;
import com.packvium.unit.Length;
import com.packvium.unit.Weight;
import com.packvium.validation.FixedPlacementException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Structured request errors: one type, a closed reason, and the pointer of the bad value. Cases and
 * expected values are Python's {@code test_request_errors.py} at tag v1.4.0; the full cross-engine
 * list is the request-error conformance run.
 */
// The edits address a tree `mutable` built, whose every object is a Map<String, Object>.
@SuppressWarnings("unchecked")
class RequestErrorsTest {
    private static final List<String> REASONS = List.of("missing_field", "wrong_type", "below_minimum",
            "above_maximum", "negative_measure", "invalid_unit", "duplicate_id", "not_allowed", "invalid_value");

    private static Map<String, Object> request() {
        return mutable(JsonReader.parse("{\"items\":[{\"id\":\"cube\",\"quantity\":2,\"weight\":\"1000\","
                + "\"dimensions\":{\"length\":\"100\",\"width\":\"100\",\"height\":\"100\"}}],"
                + "\"containers\":[{\"id\":\"box\",\"quantity\":2,"
                + "\"inner_dimensions\":{\"length\":\"200\",\"width\":\"100\",\"height\":\"200\"}}],"
                + "\"configuration\":{\"solver_profile\":\"fast\"}}"));
    }

    private static InvalidRequestException refusal(Consumer<Map<String, Object>> edit) {
        Map<String, Object> data = request();
        edit.accept(data);
        return assertThrows(InvalidRequestException.class, () -> RequestPacker.pack(data));
    }

    static Stream<Arguments> malformed() {
        return Stream.of(
                Arguments.of(item("quantity", 0L), "below_minimum", "/items/0/quantity", "must be at least 1"),
                Arguments.of(item("quantity", "2"), "wrong_type", "/items/0/quantity", "must be an integer"),
                Arguments.of(item("quantity", BigInteger.TWO.pow(53)), "above_maximum", "/items/0/quantity",
                        "must be at most 9007199254740991"),
                Arguments.of(item("quantity", BigInteger.TWO.pow(60).negate()), "below_minimum", "/items/0/quantity",
                        "must be at least 1"),
                Arguments.of(side("width", "-1"), "negative_measure", "/items/0/dimensions/width", "cannot be negative"),
                Arguments.of(side("width", Map.of("value", "1", "unit", "furlong")), "invalid_unit",
                        "/items/0/dimensions/width", "has an unknown unit \"furlong\""),
                Arguments.of(side("width", Map.of("unit", "mm")), "wrong_type", "/items/0/dimensions/width",
                        "must be a measure"),
                Arguments.of(side("width", new BigDecimal("1.5")), "wrong_type", "/items/0/dimensions/width",
                        "must be a measure"),
                Arguments.of((Consumer<Map<String, Object>>) data -> dimensions(data).remove("height"), "missing_field",
                        "/items/0/dimensions/height", "is required"),
                Arguments.of((Consumer<Map<String, Object>>) data -> items(data).add(mutable(items(data).get(0))),
                        "duplicate_id", "/items/1/id", "repeats the id \"cube\""),
                Arguments.of(item("minimum_support_ratio", 2L), "above_maximum", "/items/0/minimum_support_ratio",
                        "must be at most 1"),
                Arguments.of(item("minimum_support_ratio", "x"), "wrong_type", "/items/0/minimum_support_ratio",
                        "must be a number"),
                Arguments.of(item("compression_ratio", -1L), "below_minimum", "/items/0/compression_ratio",
                        "must be at least 0"),
                Arguments.of(container("tag_limits", Map.of("a/b~c", 0L)), "below_minimum",
                        "/containers/0/tag_limits/a~1b~0c", "must be at least 1"),
                Arguments.of(container("tag_limits", Map.of("b", 0L, "10", 0L)), "below_minimum",
                        "/containers/0/tag_limits/10", "must be at least 1"),
                Arguments.of(container("rate_table", Map.of("prices_minor", List.of(1L, -2L))), "below_minimum",
                        "/containers/0/rate_table/prices_minor/1", "must be at least 0"),
                Arguments.of(container("obstacles", List.of(Map.of("id", "o", "origin", Map.of("z", "-1"),
                        "dimensions", Map.of("length", "1", "width", "1", "height", "1")))), "negative_measure",
                        "/containers/0/obstacles/0/origin/z", "cannot be negative"),
                Arguments.of(top("units", Map.of("length", 5L)), "invalid_unit", "/units/length",
                        "has an unknown unit 5"),
                Arguments.of(top("items", Map.of("cube", 1L)), "wrong_type", "/items", "must be a list"),
                Arguments.of((Consumer<Map<String, Object>>) data -> ((List<Object>) data.get("items")).add("slab"), "wrong_type", "/items/1",
                        "must be an object"),
                Arguments.of(item("id", 7L), "wrong_type", "/items/0/id", "must be a string"),
                Arguments.of(side("width", "ten"), "wrong_type", "/items/0/dimensions/width", "must be a measure"),
                Arguments.of(side("width", Map.of("value", List.of(1L))), "wrong_type", "/items/0/dimensions/width",
                        "must be a measure"),
                Arguments.of(side("width", Map.of("value", "1", "unit", 3L)), "invalid_unit",
                        "/items/0/dimensions/width", "has an unknown unit 3"),
                Arguments.of(container("rate_table", Map.of("weight_brackets_g", 5L)), "wrong_type",
                        "/containers/0/rate_table/weight_brackets_g", "must be a list"),
                Arguments.of(container("obstacles", List.of(Map.of("id", "o",
                        "dimensions", Map.of("length", "1", "width", "1")))), "missing_field",
                        "/containers/0/obstacles/0/dimensions/height", "is required"),
                Arguments.of(configuration("solver_profile", "fastest"), "not_allowed", "/configuration/solver_profile",
                        "must be one of [\"fast\",\"balanced\",\"quality\",\"exact_small\"]"),
                Arguments.of(configuration("effort_budget", Map.of("max_restarts", 0L)), "below_minimum",
                        "/configuration/effort_budget/max_restarts", "must be at least 1"),
                Arguments.of(configuration("max_containers", -1L), "below_minimum", "/configuration/max_containers",
                        "must be at least 1"),
                // 1.5: the schema closes `configuration` and `effort_budget`, and names every
                // objective and access direction.
                Arguments.of(configuration("top_k", 2L).andThen(configuration("profile", "balanced")), "not_allowed",
                        "/configuration/profile", "is not a known field"),
                Arguments.of(configuration("effort_budget", Map.of("max_nodes", 1L)), "not_allowed",
                        "/configuration/effort_budget/max_nodes", "is not a known field"),
                Arguments.of(configuration("parallel", true), "not_allowed", "/configuration/parallel",
                        "is not a known field"),
                Arguments.of(configuration("objective", "cheapest"), "not_allowed", "/configuration/objective",
                        "must be one of [\"default\",\"lowest_cost\",\"shipping_cost\",\"lowest_landed_cost\","
                                + "\"open_dimension_height\",\"maximum_value\",\"maximum_volume\"]"),
                Arguments.of(container("access_directions", List.of("upwards")), "not_allowed",
                        "/containers/0/access_directions/0", "must be one of [\"+x\",\"-x\",\"+y\",\"-y\",\"+z\",\"-z\"]"),
                Arguments.of(container("access_directions", "+x"), "wrong_type", "/containers/0/access_directions",
                        "must be a list"),
                Arguments.of(side("width", Map.of("value", new BigDecimal("0.5"))), "wrong_type",
                        "/items/0/dimensions/width", "must be a measure"),
                Arguments.of(container("access_directions", Arrays.asList("+x", null)), "not_allowed",
                        "/containers/0/access_directions/1",
                        "must be one of [\"+x\",\"-x\",\"+y\",\"-y\",\"+z\",\"-z\"]"),
                // F-2: a tag is a string, refused at its entry rather than by the model.
                Arguments.of(item("tags", List.of(List.of())), "wrong_type", "/items/0/tags/0", "must be a string"),
                Arguments.of(item("tags", List.of(Map.of("k", 1L))), "wrong_type", "/items/0/tags/0",
                        "must be a string"));
    }

    /** Refusals the model raises after the rules, spelt as the reference spells them. */
    static Stream<Arguments> modelRefusals() {
        Map<String, Object> pillar = Map.of("id", "p", "origin", Map.of("x", "190"),
                "dimensions", Map.of("length", "10", "width", "10", "height", "10"));
        Map<String, Object> noId = new LinkedHashMap<>(pillar);
        noId.remove("id");
        return Stream.of(
                Arguments.of(container("obstacles", List.of(noId)), "'id'"),
                Arguments.of(container("rate_table", Map.of("prices_minor", List.of(500L))), "'weight_brackets_g'"),
                Arguments.of(container("rate_table", Map.of("weight_brackets_g", List.of(1000L))), "'prices_minor'"),
                Arguments.of(item("id", ""), "item id is required"),
                // The reference names the model's field, not the request's.
                Arguments.of(item("compression_ratio", new BigDecimal("0.5")),
                        "compression_ratio_ppm is not part of a rigid_cuboid item"),
                Arguments.of(item("compression_ratio", new BigDecimal("0.5"))
                        .andThen(item("shape_type", "rigid_cuboid")),
                        "compression_ratio_ppm is not part of a rigid_cuboid item"),
                Arguments.of(container("id", ""), "container id is required"));
    }

    /** What the model alone used to refuse, the rules now refuse at its field. */
    static Stream<Arguments> ruleRefusals() {
        Map<String, Object> pillar = Map.of("id", "p", "origin", Map.of("x", "190"),
                "dimensions", Map.of("length", "10", "width", "10", "height", "10"));
        return Stream.of(
                Arguments.of(side("width", "0"), "/items/0/dimensions/width", "must be positive"),
                Arguments.of(container("inner_dimensions", Map.of("length", "1", "width", "100", "height", "200"))
                        .andThen(container("obstacles", List.of(pillar))), "/containers/0/obstacles/0",
                        "lies outside inner_dimensions"));
    }

    @ParameterizedTest
    @MethodSource("ruleRefusals")
    void whatTheRulesRefuseNamesItsField(Consumer<Map<String, Object>> edit, String field, String detail) {
        InvalidRequestException error = refusal(edit);
        assertEquals(List.of("invalid_value", field, detail), List.of(error.reason(), error.field(), error.detail()));
    }

    @Test
    void anObstacleAxisThatIsNullStartsAtZero() {
        Map<String, Object> origin = new LinkedHashMap<>();
        origin.put("x", null);
        Map<String, Object> pillar = Map.of("id", "p", "origin", origin,
                "dimensions", Map.of("length", "10", "width", "10", "height", "10"));
        Map<String, Object> data = request();
        container("obstacles", List.of(pillar)).accept(data);
        assertTrue(RequestPacker.pack(data).containsKey("status"));
    }

    /**
     * A seed is an exact integer (D-5): what Python's {@code int()} used to read, a boolean,
     * a fraction or text, is refused at its pointer like any other configuration integer.
     */
    static Stream<Object> notSeeds() {
        return Stream.of(true, false, new BigDecimal("1.5"), " -1 ", "1_000", "x", List.of(1L), Map.of("value", "1"));
    }

    /** The solver list is a closed vocabulary: anything but a list of its names is refused at its pointer. */
    static Stream<Arguments> notBooleans() {
        Stream.Builder<Arguments> cases = Stream.builder();
        for (Object value : List.of("no", "true", 0L, 1L, List.of())) {
            for (String name : List.of("keep_upright", "stackable", "must_be_on_floor")) {
                cases.add(Arguments.of(item(name, value), "/items/0/" + name));
            }
            cases.add(Arguments.of(configuration("require_placement_coordinates", value),
                    "/configuration/require_placement_coordinates"));
        }
        return cases.build();
    }

    /** Only JSON true or false: a truthiness reading would pack "no" as yes. */
    @ParameterizedTest
    @MethodSource("notBooleans")
    void aBooleanFieldRefusesAnythingButABoolean(Consumer<Map<String, Object>> edit, String field) {
        InvalidRequestException error = refusal(edit);
        assertEquals(List.of("wrong_type", field, "must be a boolean"),
                List.of(error.reason(), error.field(), error.detail()));
    }

    @Test
    void nullUnitsReadAsTheirDefaults() {
        Map<String, Object> nullLength = new LinkedHashMap<>();
        nullLength.put("length", null);
        Map<String, Object> nullOutput = new LinkedHashMap<>();
        nullOutput.put("length_unit", null);
        nullOutput.put("weight_unit", null);
        Map<String, Object> data = request();
        data.put("units", nullLength);
        data.put("output", nullOutput);
        assertTrue(RequestPacker.pack(data).containsKey("status"));
    }

    static Stream<Arguments> solverLists() {
        String names = "must be one of [\"grid\",\"extreme_points\",\"homogeneous_blocks\",\"layer\","
                + "\"maximal_spaces\",\"exact_small\"]";
        return Stream.of(
                Arguments.of(1L, "wrong_type", "/configuration/solvers", "must be a list"),
                Arguments.of(true, "wrong_type", "/configuration/solvers", "must be a list"),
                Arguments.of("x", "wrong_type", "/configuration/solvers", "must be a list"),
                Arguments.of(Map.of(), "wrong_type", "/configuration/solvers", "must be a list"),
                Arguments.of(List.of("grid", 3L), "not_allowed", "/configuration/solvers/1", names));
    }

    @ParameterizedTest
    @MethodSource("solverLists")
    void aSolverListOutsideTheVocabularyIsRefusedAtItsPointer(Object solvers, String reason, String field,
            String detail) {
        InvalidRequestException error = refusal(configuration("solvers", solvers));
        assertEquals(List.of(reason, field, detail), List.of(error.reason(), error.field(), error.detail()));
    }

    @ParameterizedTest
    @MethodSource("notSeeds")
    void aSeedThatIsNotAnIntegerIsRefusedAtItsPointer(Object seed) {
        InvalidRequestException error = refusal(configuration("seed", seed));
        assertEquals(List.of("wrong_type", "/configuration/seed", "must be an integer"),
                List.of(error.reason(), error.field(), error.detail()));
    }

    @Test
    void anEmptySolverListIsAnswered() {
        Map<String, Object> data = request();
        configuration("solvers", List.of()).accept(data);
        assertTrue(RequestPacker.pack(data).containsKey("status"));
    }

    @ParameterizedTest
    @MethodSource("modelRefusals")
    void whatOnlyTheModelRefusesReadsAsTheReferenceReadsIt(Consumer<Map<String, Object>> edit, String detail) {
        InvalidRequestException error = refusal(edit);
        assertEquals(List.of("invalid_value", "", "invalid_request: " + detail),
                List.of(error.reason(), error.field(), error.getMessage()));
    }

    @Test
    void anObstacleWhoseIdIsNullIsAnswered() {
        Map<String, Object> obstacle = new LinkedHashMap<>(Map.of("origin", Map.of("x", "190"),
                "dimensions", Map.of("length", "10", "width", "10", "height", "10")));
        obstacle.put("id", null);
        Map<String, Object> data = request();
        list(data, "containers").get(0).put("obstacles", List.of(obstacle));
        assertTrue(RequestPacker.pack(data).containsKey("status"));
    }

    /** A negative measure is refused for its sign, however far past the 64-bit tick range it is. */
    static Stream<Arguments> farNegative() {
        Object huge = BigInteger.TWO.pow(60).negate().longValueExact();
        return Stream.of(
                Arguments.of(item("weight", huge), "/items/0/weight"),
                Arguments.of(side("length", huge), "/items/0/dimensions/length"),
                Arguments.of(configuration("clearance", huge), "/configuration/clearance"),
                Arguments.of(container("max_payload", huge), "/containers/0/max_payload"),
                Arguments.of(container("max_payload", BigInteger.TWO.pow(70).negate()), "/containers/0/max_payload"),
                Arguments.of(container("obstacles", List.of(Map.of("id", "o", "origin", Map.of("x", huge),
                        "dimensions", Map.of("length", "1", "width", "1", "height", "1")))),
                        "/containers/0/obstacles/0/origin/x"));
    }

    @ParameterizedTest
    @MethodSource("farNegative")
    void aFarNegativeMeasureIsNegative(Consumer<Map<String, Object>> edit, String field) {
        InvalidRequestException error = refusal(edit);
        assertEquals(List.of("negative_measure", field, "cannot be negative"),
                List.of(error.reason(), error.field(), error.detail()));
    }

    @Test
    void aFarNegativeFixedCoordinateIsNegative() {
        InvalidRequestException error = refusal(top("fixed_placements", List.of(Map.of("item_type", "cube",
                "container_type", "box", "orientation", "LWH",
                "position", Map.of("x", BigInteger.TWO.pow(60).negate().longValueExact())))));
        assertEquals("invalid_fixed_placement: fixed_placements[0].position.x cannot be negative", error.getMessage());
        assertEquals("malformed", error.reason());
    }

    @ParameterizedTest
    @MethodSource("malformed")
    void aMalformedRequestNamesTheValueAndTheRule(Consumer<Map<String, Object>> edit, String reason, String field,
            String detail) {
        InvalidRequestException error = refusal(edit);
        assertEquals(List.of("invalid_request", reason, field, detail),
                List.of(error.errorCode(), error.reason(), error.field(), error.detail()));
        assertEquals("invalid_request: " + field + ": " + detail, error.getMessage());
        assertTrue(REASONS.contains(error.reason()));
    }

    @Test
    void theErrorIsStillAnIllegalArgumentExceptionForExistingCallers() {
        assertTrue(refusal(item("quantity", 0L)) instanceof IllegalArgumentException);
    }

    @Test
    void aRequestThatIsNotAnObjectIsRefusedAsAWhole() {
        InvalidRequestException error = assertThrows(InvalidRequestException.class,
                () -> RequestPacker.pack(List.of(request())));
        assertEquals(List.of("", "invalid_request: must be an object"), List.of(error.field(), error.getMessage()));
    }

    @Test
    void whatTheRulesDoNotNameStillArrivesAsARequestError() {
        // A model rule the schema does not state: a hull must enclose some volume.
        InvalidRequestException error = refusal(data -> {
            items(data).get(0).put("shape_type", "convex_hull");
            items(data).get(0).put("hull_vertices", List.of(vertex("0", "0"), vertex("100", "0"), vertex("0", "100"),
                    vertex("100", "100")));
        });
        assertEquals(List.of("invalid_request", "invalid_value", "", "invalid_request: convex hull vertices are coplanar"
                + " and enclose no volume"), List.of(error.errorCode(), error.reason(), error.field(), error.getMessage()));
    }

    @Test
    void anEmptyRotationListIsRefusedAtItsPointer() {
        InvalidRequestException error = refusal(item("allowed_rotations", List.of()));
        assertEquals(List.of("invalid_value", "/items/0/allowed_rotations",
                "invalid_request: /items/0/allowed_rotations: must allow at least one rotation after keep_upright"),
                List.of(error.reason(), error.field(), error.getMessage()));
    }

    private static Map<String, Object> vertex(String x, String y) {
        return Map.of("x", x, "y", y, "z", "0");
    }

    @Test
    void aFixedPlacementRefusalIsARequestErrorWithItsOwnCode() {
        InvalidRequestException error = refusal(top("fixed_placements", List.of(Map.of("item_type", "cube",
                "container_type", "box", "orientation", "LWH", "position", Map.of("x", "-5")))));
        assertTrue(error instanceof FixedPlacementException);
        assertEquals(List.of("invalid_fixed_placement", "malformed", "/fixed_placements/0/position/x"),
                List.of(error.errorCode(), error.reason(), error.field()));
        assertEquals("invalid_fixed_placement: fixed_placements[0].position.x cannot be negative", error.getMessage());
    }

    @Test
    void aFixedSetThatCannotHoldIsReportedAgainstTheWholeList() {
        Map<String, Object> entry = Map.of("item_type", "cube", "container_type", "box", "orientation", "LWH",
                "position", Map.of("x", "0"));
        InvalidRequestException error = refusal(top("fixed_placements", List.of(entry, entry)));
        assertEquals(List.of("cannot_hold", "/fixed_placements"), List.of(error.reason(), error.field()));
    }

    @Test
    void nullOptionalsAreAbsentAndAValidRequestPasses() {
        Map<String, Object> data = request();
        items(data).get(0).put("max_stacked_items", null);
        items(data).get(0).put("stop_index", null);
        data.put("units", null);
        ((Map<String, Object>) data.get("configuration")).put("effort_budget", null);
        RequestRules.check(data);
        data.put("units", new LinkedHashMap<>());
        RequestRules.check(data);
    }

    @Test
    void aPointerEscapesTildeAndSlash() {
        assertEquals("/containers/0/tag_limits/a~1b~0c", RequestRules.pointer("/containers/0/tag_limits", "a/b~c"));
    }

    @Test
    void anIntegralFloatIsAWholeValueAndAFractionIsRefused() {
        assertEquals(Length.parse(100L).ticks(), Length.parse(new BigDecimal("100.0")).ticks());
        assertEquals(Weight.parse(5L).ticks(), Weight.parse(new BigDecimal("5.0")).ticks());
        assertThrows(IllegalArgumentException.class, () -> Length.parse(new BigDecimal("1.5")));
        assertThrows(IllegalArgumentException.class, () -> Weight.parse(new BigDecimal("1.5")));
        Map<String, Object> data = request();
        items(data).get(0).put("quantity", new BigDecimal("2.0"));
        assertEquals(2, ((List<?>) ((Map<?, ?>) ((List<?>) RequestPacker.pack(data).get("containers")).get(0))
                .get("placements")).size());
    }

    @Test
    void theTypedApiKeepsItsOwnGuards() {
        assertEquals("max_containers must be at least 1", assertThrows(IllegalArgumentException.class,
                () -> PackingConfig.builder(SolverProfile.BALANCED).maxContainers(0L).build()).getMessage());
        assertEquals("effort_budget.max_search_nodes must be at least 1", assertThrows(IllegalArgumentException.class,
                () -> new EffortBudget(Optional.empty(), Optional.empty(), Optional.of(0L), Optional.empty()))
                .getMessage());
    }

    // ------------------------------------------------------------------------------ edits

    /** Without an output block the result is in the request's unit, spelt as an output code. */
    static Stream<Arguments> requestUnits() {
        return Stream.of(Arguments.of("cm", "cm"), Arguments.of("MM", "mm"), Arguments.of("IN", "in"),
                Arguments.of("Inches", "in"), Arguments.of("millimeter", "mm"), Arguments.of("tick", "mm"),
                Arguments.of(" in ", "in"));
    }

    @ParameterizedTest
    @MethodSource("requestUnits")
    void withoutAnOutputBlockTheResultIsInTheRequestUnitSpeltAsItsCode(String requestUnit, String outputUnit) {
        Map<String, Object> data = request();
        data.put("units", Map.of("length", requestUnit));
        Map<?, ?> container = (Map<?, ?>) ((List<?>) RequestPacker.pack(data).get("containers")).get(0);
        assertEquals(outputUnit, ((Map<?, ?>) ((Map<?, ?>) container.get("inner_dimensions")).get("length")).get("unit"));
    }

    static Stream<Object> nestingHeights() {
        return Stream.of("100", Map.of("value", "11", "unit", "cm"));
    }

    @ParameterizedTest
    @MethodSource("nestingHeights")
    void aNestingHeightNotBelowTheHeightIsRefusedAtItsPointer(Object nesting) {
        InvalidRequestException error = refusal(item("nesting_height", nesting));
        assertEquals(List.of("invalid_value", "/items/0/nesting_height", "must be less than the item's height"),
                List.of(error.reason(), error.field(), error.detail()));
    }

    @Test
    void anOutputTickUnitIsRefused() {
        InvalidRequestException error = refusal(top("output", Map.of("length_unit", "ticks")));
        assertEquals(List.of("not_allowed", "/output/length_unit"), List.of(error.reason(), error.field()));
    }

    private static Consumer<Map<String, Object>> top(String name, Object value) {
        return data -> data.put(name, value);
    }

    static Stream<Arguments> malformedAxles() {
        Object front = Map.of("position", "10");
        Object rear = Map.of("position", "20");
        String field = "/containers/0/axles";
        return Stream.of(
                Arguments.of(front, "wrong_type", field, "must be a list"),
                Arguments.of(List.of(front), "invalid_value", field, "must list exactly the front and the rear axle"),
                Arguments.of(List.of(front, 20L), "wrong_type", field + "/1", "must be an object"),
                Arguments.of(List.of(Map.of(), rear), "missing_field", field + "/0/position", "is required"),
                Arguments.of(List.of(front, Map.of("position", List.of(20L))), "wrong_type", field + "/1/position",
                        "must be a measure"),
                Arguments.of(List.of(Map.of("position", "10", "max_load", "-1"), rear), "negative_measure",
                        field + "/0/max_load", "cannot be negative"),
                Arguments.of(List.of(front, front), "invalid_value", field,
                        "must place the front axle nearer the origin than the rear axle"),
                Arguments.of(List.of(front, Map.of("position", "201")), "invalid_value", field,
                        "must lie within inner_dimensions length"));
    }

    @ParameterizedTest
    @MethodSource("malformedAxles")
    void malformedAxlesAreRefusedAtTheirPointer(Object axles, String reason, String field, String detail) {
        InvalidRequestException error = refusal(container("axles", axles));
        assertEquals(List.of(reason, field, detail), List.of(error.reason(), error.field(), error.detail()));
    }

    private static Map<String, Object> withCatalogVersion(Object version) {
        Map<String, Object> data = request();
        data.put("catalog_versions_used", List.of(new LinkedHashMap<>(Map.of("catalog_id", "c", "version", version,
                "effective_at", 0L, "resolved_at", 0L))));
        return data;
    }

    @Test
    void aCatalogVersionIsAnIntegerByValueAndOneEveryEngineHolds() {
        for (Object version : List.of(new BigDecimal("2.0"), Long.MAX_VALUE)) {
            Map<?, ?> echoed = (Map<?, ?>) ((List<?>) RequestPacker.pack(withCatalogVersion(version))
                    .get("catalog_versions_used")).get(0);
            assertEquals(version instanceof BigDecimal ? 2L : Long.MAX_VALUE, echoed.get("version"));
        }
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> RequestPacker.pack(withCatalogVersion(BigInteger.TWO.pow(63))));
        assertTrue(refused.getMessage().contains("catalog_versions_used[0].version must be <= 9223372036854775807"),
                refused.getMessage());
    }

    private static Consumer<Map<String, Object>> item(String name, Object value) {
        return data -> items(data).get(0).put(name, value);
    }

    private static Consumer<Map<String, Object>> side(String name, Object value) {
        return data -> dimensions(data).put(name, value);
    }

    private static Consumer<Map<String, Object>> container(String name, Object value) {
        return data -> list(data, "containers").get(0).put(name, value);
    }

    private static Consumer<Map<String, Object>> configuration(String name, Object value) {
        return data -> ((Map<String, Object>) data.get("configuration")).put(name, value);
    }

    private static Map<String, Object> dimensions(Map<String, Object> data) {
        return (Map<String, Object>) items(data).get(0).get("dimensions");
    }

    private static List<Map<String, Object>> items(Map<String, Object> data) {
        return list(data, "items");
    }

    private static List<Map<String, Object>> list(Map<String, Object> data, String name) {
        return (List<Map<String, Object>>) data.get(name);
    }

    /** A deep, mutable copy, every object a {@code Map<String, Object>}. */
    private static <T> T mutable(Object tree) {
        if (tree instanceof Map<?, ?> members) {
            Map<Object, Object> copy = new LinkedHashMap<>();
            members.forEach((name, member) -> copy.put(name, mutable(member)));
            return (T) copy;
        }
        if (tree instanceof List<?> elements) {
            List<Object> copy = new ArrayList<>();
            elements.forEach(element -> copy.add(mutable(element)));
            return (T) copy;
        }
        return (T) tree;
    }
}
