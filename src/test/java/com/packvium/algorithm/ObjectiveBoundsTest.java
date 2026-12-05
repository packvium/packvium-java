package com.packvium.algorithm;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.packvium.algorithm.ObjectiveBounds.NormalisedContainer;
import com.packvium.algorithm.ObjectiveBounds.NormalisedInstance;
import com.packvium.domain.Container;
import com.packvium.domain.Dimensions;
import com.packvium.domain.Item;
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

    @Test
    void anObjectiveTheBoundDoesNotCoverIsAnsweredWithoutOne() {
        Map<String, Object> result = RequestPacker.pack(JsonReader.parse(
                eightCubes("\"objective\": \"shipping_cost\", \"dimensional_weight_divisor\": 5000")));
        assertEquals("feasible", result.get("status"));
        assertEquals(Map.of("code", "not_proven"), result.get("optimality"));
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
