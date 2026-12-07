package com.packvium.algorithm;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.packvium.algorithm.ObjectiveBounds.NormalisedContainer;
import com.packvium.algorithm.ObjectiveBounds.NormalisedInstance;
import com.packvium.config.PackingConfig;
import com.packvium.config.SolverProfile;
import com.packvium.domain.Container;
import com.packvium.domain.Dimensions;
import com.packvium.domain.Item;
import com.packvium.domain.ItemInstance;
import com.packvium.domain.PackingRequest;
import com.packvium.domain.ShapeType;
import com.packvium.serialization.JsonReader;
import com.packvium.serialization.RequestPacker;
import com.packvium.unit.Length;
import com.packvium.unit.Rounding;
import com.packvium.unit.Weight;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;

/** Expected vectors and refusals were produced by the PHP engine at tag v1.0.0. */
class ObjectiveBoundsTest {
    private static final Item CUBES = Item.builder("A", Dimensions.mm(50, 50, 50))
            .weight(Weight.of(400, "g", Rounding.NEAREST)).quantity(3).build();
    private static final Item NESTING = Item.builder("N", Dimensions.mm(50, 50, 50))
            .weight(Weight.of(400, "g", Rounding.NEAREST)).quantity(3)
            .nestingHeight(Length.mm(10)).build();
    private static final Container SMALL = Container.builder("C", Dimensions.mm(100, 100, 100))
            .maxPayload(Weight.of(1000, "g", Rounding.NEAREST)).quantity(1L).maxItems(2L)
            .costMinor(5).voidFillReserveRatio(0.1).build();
    private static final Container TALL = Container.builder("D", Dimensions.mm(60, 60, 120)).costMinor(3).build();

    @Test
    void computesTheReferenceVectorsFromARequest() {
        assertArrayEquals(new long[] {1, 1, 5, 750000, 250000}, bounds(List.of(CUBES), List.of(SMALL)));
        assertArrayEquals(new long[] {0, 1, 3, 131944, 312500}, bounds(List.of(CUBES), List.of(SMALL, TALL)));
        assertArrayEquals(new long[] {0, 1, 3, 0, 0}, bounds(List.of(NESTING), List.of(SMALL, TALL)));
        assertArrayEquals(new long[] {0, 1, 3, 0, 0}, bounds(List.of(CUBES, NESTING), List.of(TALL)));
    }

    @Test
    void everyShapeThatShrinksIsFlagged() {
        assertTrue(ObjectiveBounds.occupiesLessThanItsBox(NESTING));
        assertEquals(false, ObjectiveBounds.occupiesLessThanItsBox(CUBES));
        Item compressible = Item.builder("P", Dimensions.mm(10, 10, 10))
                .shapeType(ShapeType.COMPRESSIBLE).compressionRatioPpm(500000L).maxCompressionPressureKpa(10L).build();
        assertTrue(ObjectiveBounds.occupiesLessThanItsBox(compressible));
    }

    @Test
    void anAttainedScoreStatesTheWholeBoundAndNoGap() {
        assertEquals(Map.of("lower_bound", List.of(0L, 1L, 0L, 5L, 7L)),
                ObjectiveBounds.statement(List.of(0L, 1L, 0L, 5L, 7L), new long[] {0, 1, 0, 5, 7}).orElseThrow());
    }

    @Test
    void aMissedPositionEndsThePrefixAndCarriesTheUnreducedGap() {
        Map<String, Object> stated = ObjectiveBounds.statement(List.of(0L, 2L, 9L, 9L, 9L),
                new long[] {0, 1, 0, 5, 7}).orElseThrow();
        assertEquals(List.of(0L, 1L), stated.get("lower_bound"));
        assertEquals(1L, stated.get("gap_key"));
        assertEquals(1L, stated.get("absolute_gap"));
        assertEquals(Map.of("numerator", 1L, "denominator", 1L), stated.get("relative_gap"));
    }

    @Test
    void aGapOverAZeroBoundHasNoRelativeGap() {
        Map<String, Object> stated = ObjectiveBounds.statement(List.of(3L, 1L, 0L, 0L, 0L),
                new long[] {0, 1, 0, 0, 0}).orElseThrow();
        assertEquals(0L, stated.get("gap_key"));
        assertEquals(false, stated.containsKey("relative_gap"));
    }

    @Test
    void aScoreBelowItsBoundStatesNothing() {
        assertTrue(ObjectiveBounds.statement(List.of(0L, 0L, 0L, 0L, 0L), new long[] {0, 1, 0, 0, 0}).isEmpty());
    }

    @Test
    void lowestCostReadsTheCostBoundAheadOfTheCount() {
        long[] defaultOrder = bounds(List.of(CUBES), List.of(SMALL, TALL));
        long[] lowestCost = ObjectiveBounds.forRequest(new PackingRequest(List.of(CUBES), List.of(SMALL, TALL))
                .instances(), List.of(SMALL, TALL), "lowest_cost").orElseThrow();
        assertArrayEquals(new long[] {defaultOrder[0], defaultOrder[2], defaultOrder[1], defaultOrder[3],
            defaultOrder[4]}, lowestCost);
    }

    @Test
    void anObjectiveWithoutABoundStatesNone() {
        assertTrue(ObjectiveBounds.forRequest(new PackingRequest(List.of(CUBES), List.of(SMALL)).instances(),
                List.of(SMALL), "shipping_cost").isEmpty());
    }

    @Test
    void aRequestPastTheCeilingIsAnsweredWithoutABound() {
        // 2^100 cubic ticks is past the 10^30 the bound path declares.
        Item huge = Item.builder("H", Dimensions.ofTicks(1L << 40, 1L << 20, 1L << 40)).build();
        Container room = Container.builder("R", Dimensions.ofTicks(1L << 40, 1L << 20, 1L << 40)).build();
        assertTrue(ObjectiveBounds.forRequest(new PackingRequest(List.of(huge), List.of(room)).instances(),
                List.of(room), "default").isEmpty());
    }

    /** Eight cubes fill the box exactly: the score attains the bound, the one route to optimal. */
    @Test
    void aResultThatAttainsItsBoundIsOptimal() {
        Map<String, Object> result = RequestPacker.pack(JsonReader.parse(eightCubes("\"objective\": \"default\"")));
        assertEquals("optimal", result.get("status"));
        Map<?, ?> optimality = (Map<?, ?>) result.get("optimality");
        assertEquals("proven_optimal", optimality.get("code"));
        assertEquals(result.get("score"), optimality.get("lower_bound"));
        assertEquals(false, optimality.containsKey("gap_key"));
    }

    /** {@code maximum_value} states its own key's bound: nothing is left behind, so none is forgone. */
    @Test
    void anObjectiveWithItsOwnKeyIsProvenOptimal() {
        Map<String, Object> result = RequestPacker.pack(JsonReader.parse(
                eightCubes("\"objective\": \"maximum_value\"")));
        assertEquals("optimal", result.get("status"));
        assertEquals(result.get("score"), ((Map<?, ?>) result.get("optimality")).get("lower_bound"));
    }

    /** The billed key needs the configuration's divisor; without one there is no number to bound. */
    @Test
    void aBilledObjectiveWithoutItsDivisorGetsNone() {
        List<Container> box = List.of(Container.builder("box", Dimensions.mm(30, 30, 30)).build());
        List<ItemInstance> items = new PackingRequest(
                List.of(Item.builder("i", Dimensions.mm(10, 10, 10)).quantity(2).build()), box).instances();
        for (String objective : List.of("shipping_cost", "lowest_landed_cost")) {
            assertTrue(ObjectiveBounds.forRequest(items, box, objective).isEmpty(), objective);
            assertTrue(ObjectiveBounds.forRequest(items, box, objective,
                    PackingConfig.builder(SolverProfile.BALANCED).objective(objective).build()).isEmpty(), objective);
        }
    }

    /**
     * A 200 x 100 x 100 mm box at 5000 cm/kg is 0.4 kg dimensional; two 1 kg bricks and a 300 g
     * tare bill 2.3 kg actual, so the bound is the actual weight, and attained.
     */
    @Test
    void shippingCostBillsAtLeastTheFloorAndAtLeastTarePlusPayload() {
        Map<String, Object> result = billed("shipping_cost", """
                [{"id": "box", "tare_weight": "300 g",
                  "inner_dimensions": {"length": "200", "width": "100", "height": "100"}}]""", brick(2, 1000));
        assertEquals(List.of(0L, 2300 * Weight.TICKS_PER_G), lowerBound(result).subList(0, 2));
        assertEquals("optimal", result.get("status"));
    }

    /** A 400 mm cube is 12.8 kg dimensional at 5000 cm/kg, above one light brick and its tare. */
    @Test
    void shippingCostTakesTheDimensionalFloorWhenTheBoxIsBulky() {
        Map<String, Object> result = billed("shipping_cost", """
                [{"id": "bulky", "inner_dimensions": {"length": "400", "width": "400", "height": "400"}}]""",
                brick(1, 100));
        assertEquals(12800 * Weight.TICKS_PER_G, lowerBound(result).get(1));
    }

    /**
     * Two 1000 g bricks cannot share a 1500 g bracket, so two containers pay it twice: the item
     * cover says 200, which the weight cover alone (134) and the count term (100) miss.
     */
    @Test
    void landedCostSeesThatTwoBricksCannotShareABracket() {
        Map<String, Object> result = billed("lowest_landed_cost", """
                [{"id": "snug-dear", "inner_dimensions": {"length": "200", "width": "100", "height": "100"},
                  "rate_table": {"weight_brackets_g": [20000], "prices_minor": [5000]}},
                 {"id": "unit-cheap", "inner_dimensions": {"length": "100", "width": "100", "height": "100"},
                  "rate_table": {"weight_brackets_g": [1500], "prices_minor": [100]}}]""", brick(2, 1000));
        assertEquals(List.of(0L, 200L), lowerBound(result).subList(0, 2));
        assertEquals(200L, ((List<?>) result.get("score")).get(1));
    }

    /**
     * The scene's billed cases, from the corpus and hand-checked examples. Each container carries
     * what a carrier bills -- {@code tare}, {@code dimensional} as a decimal string and
     * {@code brackets} as {@code [bound ticks as a string, charge]} -- so the check is about the
     * arithmetic over those numbers; deriving them from a request is asserted above. Runs when
     * {@code PACKVIUM_TAG_ROOT} names a checkout at v1.11.0 or later.
     */
    @Test
    void matchesTheSharedBilledVectors() throws IOException {
        String root = System.getenv("PACKVIUM_TAG_ROOT");
        assumeTrue(root != null, "PACKVIUM_TAG_ROOT not set");
        Path bounds = Path.of(root, "conformance", "scene", "objective-bounds.json");
        assumeTrue(Files.exists(bounds), "no objective-bounds data at the tag");
        Map<?, ?> document = (Map<?, ?>) JsonReader.parse(Files.readString(bounds, StandardCharsets.UTF_8));
        assumeTrue(document.get("billed") instanceof List<?>, "no billed cases before v1.11.0");
        List<?> billed = (List<?>) document.get("billed");
        assertTrue(billed.size() > 14, "the scene carries too few billed cases");
        for (Object raw : billed) {
            Map<?, ?> scenario = (Map<?, ?>) raw;
            String name = scenario.get("objective") + " " + scenario.get("fixture");
            List<NormalisedInstance> instances = instances(scenario);
            List<NormalisedContainer> containers = containers(scenario);
            assertArrayEquals(longs(scenario.get("bounds")), ObjectiveBounds.fromNormalised(instances, containers),
                    name);
            String objective = (String) scenario.get("objective");
            List<Billing> billings = billings(scenario);
            if (scenario.get("vector") == null) {
                assertThrows(BoundWithheldException.class,
                        () -> ObjectiveBounds.objectiveVector(instances, containers, objective, billings), name);
            } else {
                assertArrayEquals(longs(scenario.get("vector")),
                        ObjectiveBounds.objectiveVector(instances, containers, objective, billings), name);
            }
        }
    }

    private static List<Billing> billings(Map<?, ?> scenario) {
        List<Billing> billings = new ArrayList<>();
        for (Object entry : (List<?>) scenario.get("containers")) {
            Map<?, ?> container = (Map<?, ?>) entry;
            List<Billing.Bracket> brackets = new ArrayList<>();
            for (Object bracket : (List<?>) container.get("brackets")) {
                List<?> pair = (List<?>) bracket;
                brackets.add(new Billing.Bracket(new BigInteger(pair.get(0).toString()),
                        pair.get(1) == null ? OptionalLong.empty() : OptionalLong.of((Long) pair.get(1))));
            }
            billings.add(new Billing(new BigInteger(container.get("tare").toString()),
                    new BigInteger(container.get("dimensional").toString()), brackets));
        }
        return billings;
    }

    private static long[] longs(Object values) {
        return ((List<?>) values).stream().mapToLong(value -> (Long) value).toArray();
    }

    /** One billed request, packed by the exhaustive profile at 5000 cm/kg. */
    private static Map<String, Object> billed(String objective, String containers, String items) {
        return RequestPacker.pack(JsonReader.parse("""
                {"configuration": {"objective": "%s", "dimensional_weight_divisor": 5000,
                                   "dimensional_weight_length_unit": "cm", "dimensional_weight_weight_unit": "kg",
                                   "solver_profile": "exact_small"},
                 "containers": %s, "items": %s}""".formatted(objective, containers, items)));
    }

    private static String brick(int quantity, int grams) {
        return """
                [{"id": "brick", "quantity": %d, "weight": "%d g",
                  "dimensions": {"length": "100", "width": "100", "height": "100"}}]""".formatted(quantity, grams);
    }

    private static List<?> lowerBound(Map<String, Object> result) {
        return (List<?>) ((Map<?, ?>) result.get("optimality")).get("lower_bound");
    }

    private static String eightCubes(String configuration) {
        return """
                {"configuration": {%s},
                 "items": [{"id": "cube", "quantity": 8, "value": 1,
                            "dimensions": {"length": "50", "width": "50", "height": "50"}}],
                 "containers": [{"id": "box",
                                 "inner_dimensions": {"length": "100", "width": "100", "height": "100"}}]}
                """.formatted(configuration);
    }

    @Test
    void refusesASumPastTheDeclaredCeiling() {
        BoundOverflowException refusal = assertThrows(BoundOverflowException.class, () -> ObjectiveBounds.fromNormalised(
                List.of(instance("2000000000000000000000000000000")), List.of(container("1000", Optional.empty(), 1))));
        assertEquals("instance volume sums past the 1000000000000000000000000000000 ceiling the bound path declares;"
                + " refusing rather than returning a number no engine can agree on", refusal.getMessage());
    }

    @Test
    void refusesAResultPastThePortableCeiling() {
        BoundOverflowException refusal = assertThrows(BoundOverflowException.class, () -> ObjectiveBounds.fromNormalised(
                List.of(instance("1")), List.of(container("1000", Optional.of(2L), Long.MAX_VALUE))));
        assertEquals("opening cost bound is 9223372036854775807, above the 9007199254740991 exact portable result"
                + " ceiling", refusal.getMessage());
    }

    /** PHP exhausts memory here building an unbounded cost list; this engine refuses the count instead. */
    @Test
    void refusesASaturatedContainerCount() {
        List<NormalisedInstance> instances = Collections.nCopies(3, instance("900000000000000000000000000"));
        NormalisedContainer unit = new NormalisedContainer(BigInteger.ONE, BigInteger.ONE, BigInteger.valueOf(100), 10,
                Optional.empty(), Optional.empty(), Optional.empty(), 1);
        BoundOverflowException refusal = assertThrows(BoundOverflowException.class,
                () -> ObjectiveBounds.fromNormalised(instances, List.of(unit)));
        assertEquals("container count bound is 9223372036854775807, above the 9007199254740991 exact portable"
                + " result ceiling", refusal.getMessage());
    }

    /**
     * The shared corpus Python wrote at the tag. Runs when {@code PACKVIUM_TAG_ROOT} names a
     * checkout of the Packvium suite repository at that tag.
     */
    @Test
    void matchesTheSharedCorpus() throws IOException {
        String root = System.getenv("PACKVIUM_TAG_ROOT");
        assumeTrue(root != null, "PACKVIUM_TAG_ROOT not set");
        Path bounds = Path.of(root, "conformance", "scene", "objective-bounds.json");
        assumeTrue(Files.exists(bounds), "no objective-bounds data at the tag");
        Map<?, ?> document = (Map<?, ?>) JsonReader.parse(Files.readString(bounds, StandardCharsets.UTF_8));
        int checked = 0;
        for (Object raw : (List<?>) document.get("cases")) {
            Map<?, ?> scenario = (Map<?, ?>) raw;
            long[] expected = ((List<?>) scenario.get("bounds")).stream().mapToLong(value -> (Long) value).toArray();
            assertArrayEquals(expected, ObjectiveBounds.fromNormalised(instances(scenario), containers(scenario)),
                    String.valueOf(scenario.get("fixture")));
            checked++;
        }
        assertTrue(checked > 0);
    }

    /**
     * The edges the tag writes from its oracle: a fixed placement counts as part of the request,
     * and every edge of the one refusal predicate, where null bounds mean the engine must refuse.
     * Runs when {@code PACKVIUM_TAG_ROOT} names a checkout at v1.8.0 or later.
     */
    @Test
    void matchesTheSharedRefusalEdges() throws IOException {
        String root = System.getenv("PACKVIUM_TAG_ROOT");
        assumeTrue(root != null, "PACKVIUM_TAG_ROOT not set");
        Path bounds = Path.of(root, "conformance", "scene", "objective-bounds.json");
        assumeTrue(Files.exists(bounds), "no objective-bounds data at the tag");
        Map<?, ?> document = (Map<?, ?>) JsonReader.parse(Files.readString(bounds, StandardCharsets.UTF_8));
        assumeTrue(document.get("edges") != null, "no refusal edges before v1.8.0");
        int checked = 0;
        for (Object raw : (List<?>) document.get("edges")) {
            Map<?, ?> edge = (Map<?, ?>) raw;
            String name = String.valueOf(edge.get("name"));
            if (edge.get("bounds") == null) {
                assertThrows(BoundOverflowException.class,
                        () -> ObjectiveBounds.fromNormalised(instances(edge), containers(edge)), name);
            } else {
                long[] expected = ((List<?>) edge.get("bounds")).stream().mapToLong(value -> (Long) value).toArray();
                assertArrayEquals(expected, ObjectiveBounds.fromNormalised(instances(edge), containers(edge)), name);
            }
            checked++;
        }
        assertTrue(checked > 0);
    }

    /**
     * Every covered objective's vector the tag records per case and edge, null where a ceiling
     * withholds it. Runs when {@code PACKVIUM_TAG_ROOT} names a checkout at v1.10.0 or later.
     */
    @Test
    void matchesTheSharedObjectiveVectors() throws IOException {
        String root = System.getenv("PACKVIUM_TAG_ROOT");
        assumeTrue(root != null, "PACKVIUM_TAG_ROOT not set");
        Path bounds = Path.of(root, "conformance", "scene", "objective-bounds.json");
        assumeTrue(Files.exists(bounds), "no objective-bounds data at the tag");
        Map<?, ?> document = (Map<?, ?>) JsonReader.parse(Files.readString(bounds, StandardCharsets.UTF_8));
        List<Object> scenarios = new ArrayList<>((List<?>) document.get("cases"));
        scenarios.addAll((List<?>) document.get("edges"));
        int checked = 0;
        for (Object raw : scenarios) {
            Map<?, ?> scenario = (Map<?, ?>) raw;
            if (!(scenario.get("objectives") instanceof Map<?, ?> objectives)) {
                continue;
            }
            String name = String.valueOf(scenario.containsKey("name") ? scenario.get("name") : scenario.get("fixture"));
            for (Map.Entry<?, ?> entry : objectives.entrySet()) {
                String objective = (String) entry.getKey();
                if (entry.getValue() == null) {
                    assertThrows(BoundOverflowException.class, () -> ObjectiveBounds.objectiveVector(
                            instances(scenario), containers(scenario), objective), name + " " + objective);
                } else {
                    long[] expected = ((List<?>) entry.getValue()).stream().mapToLong(value -> (Long) value).toArray();
                    assertArrayEquals(expected, ObjectiveBounds.objectiveVector(instances(scenario),
                            containers(scenario), objective), name + " " + objective);
                }
                checked++;
            }
        }
        assumeTrue(checked > 0, "no per-objective vectors before v1.10.0");
    }

    /** A scene entry's instances; a fixed one is an instance like any other. */
    private static List<NormalisedInstance> instances(Map<?, ?> scenario) {
        List<NormalisedInstance> instances = new ArrayList<>();
        for (Object entry : (List<?>) scenario.get("instances")) {
            Map<?, ?> instance = (Map<?, ?>) entry;
            instances.add(new NormalisedInstance(new BigInteger((String) instance.get("volume")),
                    (Long) instance.get("weight"), (Boolean) instance.get("shrinks"),
                    instance.get("value") instanceof Long value ? value : 0L));
        }
        return instances;
    }

    private static List<NormalisedContainer> containers(Map<?, ?> scenario) {
        List<NormalisedContainer> containers = new ArrayList<>();
        for (Object entry : (List<?>) scenario.get("containers")) {
            Map<?, ?> container = (Map<?, ?>) entry;
            containers.add(new NormalisedContainer(
                    new BigInteger((String) container.get("usable")),
                    new BigInteger((String) container.get("inner")),
                    new BigInteger(container.get("base_area").toString()),
                    (Long) container.get("height"),
                    optionalLong(container.get("payload")),
                    optionalLong(container.get("max_items")),
                    optionalLong(container.get("quantity")),
                    (Long) container.get("cost_minor")));
        }
        return containers;
    }

    private static long[] bounds(List<Item> items, List<Container> containers) {
        return ObjectiveBounds.compute(new PackingRequest(items, containers).instances(), containers);
    }

    private static NormalisedInstance instance(String volume) {
        return new NormalisedInstance(new BigInteger(volume), 1, false, 0);
    }

    private static NormalisedContainer container(String volume, Optional<Long> quantity, long cost) {
        return new NormalisedContainer(new BigInteger(volume), new BigInteger(volume), BigInteger.valueOf(100), 10,
                Optional.empty(), Optional.empty(), quantity, cost);
    }

    private static Optional<Long> optionalLong(Object value) {
        return Optional.ofNullable((Long) value);
    }
}
