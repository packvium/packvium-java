package com.packvium.serialization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.packvium.Packer;
import com.packvium.config.PackingConfig;
import com.packvium.domain.Container;
import com.packvium.domain.Dimensions;
import com.packvium.domain.Item;
import com.packvium.domain.RateTable;
import com.packvium.domain.ShapeType;
import com.packvium.domain.Vertex;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The hull cap and the money ceiling, refused alike whether the request arrives as JSON or as
 * objects.
 */
class AdmissionCeilingsTest {
    private static final long TICKS_PER_MM = 16_000;
    private static final String RATE_DETAIL =
            "must price its top bracket at most 9007199254740991 minor units with the fuel surcharge";

    /** The 33rd vertex repeats one: were the cap not first, the uniqueness rule would answer. */
    @Test
    void aHullOfThirtyTwoVerticesIsAdmittedAndThirtyThreeIsRefusedFirst() {
        List<long[]> prism = sixteenGonPrism();
        assertEquals(32, prism.size());
        assertEquals(List.of(), RequestPacker.pack(JsonReader.parse(hullRequest(prism))).get("unpacked_items"));

        List<long[]> over = new ArrayList<>(prism);
        over.add(prism.get(0));
        InvalidRequestException refused = assertThrows(InvalidRequestException.class,
                () -> RequestPacker.pack(JsonReader.parse(hullRequest(over))));
        assertEquals(List.of("above_maximum", "/items/0/hull_vertices", "must have at most 32 vertices"),
                List.of(refused.reason(), refused.field(), refused.detail()));

        InvalidRequestException object = assertThrows(InvalidRequestException.class, () -> hull(over));
        assertEquals("hull_vertices must have at most 32 vertices", object.detail());
        assertEquals(32, hull(prism).hullVertices().orElseThrow().size());
    }

    @Test
    void theItemsHoldAtMostAMillionUnitsInAllOnBothPaths() {
        String cube = "{\"id\": \"%s\", \"quantity\": %d, "
                + "\"dimensions\": {\"length\": \"50\", \"width\": \"50\", \"height\": \"50\"}}";
        String request = "{\"items\": [" + cube.formatted("cube", 600_000) + ", " + cube.formatted("second", 400_001)
                + "], \"containers\": [{\"id\": \"box\", "
                + "\"inner_dimensions\": {\"length\": \"100\", \"width\": \"100\", \"height\": \"100\"}}]}";
        InvalidRequestException json = assertThrows(InvalidRequestException.class,
                () -> RequestPacker.pack(JsonReader.parse(request)));
        List<String> expected = List.of("above_maximum", "/items", "must hold at most 1000000 units in all");
        assertEquals(expected, List.of(json.reason(), json.field(), json.detail()));
        InvalidRequestException object = assertThrows(InvalidRequestException.class,
                () -> new Packer(PackingConfig.fast(60_000)).pack(
                        List.of(Item.builder("cube", Dimensions.mm(50, 50, 50)).quantity(600_000).build(),
                                Item.builder("second", Dimensions.mm(50, 50, 50)).quantity(400_001).build()),
                        List.of(Container.builder("box", Dimensions.mm(100, 100, 100)).build())));
        assertEquals(expected, List.of(object.reason(), object.field(), object.detail()));
        com.packvium.support.RequestRules.totalItemUnits(List.of(999_999L, 1L));
    }

    @Test
    void aRateTablePricedPastTheMoneyCeilingIsRefusedOnBothPaths() {
        InvalidRequestException json = assertThrows(InvalidRequestException.class,
                () -> RequestPacker.pack(JsonReader.parse(rateRequest(4503599627370496L, 1000))));
        assertEquals(List.of("above_maximum", "/containers/0/rate_table", RATE_DETAIL),
                List.of(json.reason(), json.field(), json.detail()));
        RequestPacker.pack(JsonReader.parse(rateRequest(4503599627370495L, 1000)));

        Container priced = Container.builder("box", Dimensions.mm(100, 100, 100))
                .rateTable(new RateTable(List.of(1000L), List.of(4503599627370496L), 0, 1000)).build();
        Item cube = Item.builder("cube", Dimensions.mm(50, 50, 50)).build();
        InvalidRequestException object = assertThrows(InvalidRequestException.class,
                () -> new Packer(PackingConfig.fast(60_000)).pack(List.of(cube), List.of(priced)));
        assertEquals("above_maximum", object.reason());
    }

    /**
     * The containers the items can open are summed dearest first, cost before the landed charge;
     * a type's quantity caps how many of it open. Python's verdict on each request.
     */
    @Test
    void theMoneyTheItemsCanOpenIsSummedAgainstTheCeilingOnBothPaths() {
        long half = 4503599627370496L;
        assertMoneyRefused("must cost", moneyRequest(2, half, null, 0), 2, half, null, 0);
        assertMoneyRefused("must bill", moneyRequest(2, 0, null, half), 2, 0, null, half);
        assertMoneyRefused("must cost", moneyRequest(2, half, null, half), 2, half, null, half);
        // One box may open, so the second item opens nothing: 2^52 in all.
        RequestPacker.pack(JsonReader.parse(moneyRequest(2, half, 1L, half)));
        new Packer(PackingConfig.fast(60_000)).pack(List.of(cubes(2)), List.of(box(half, 1L, half)));
    }

    private static void assertMoneyRefused(String verb, String request, long items, long cost, Long quantity,
            long price) {
        String detail = verb + " at most 9007199254740991 minor units in all across the containers the items can open";
        InvalidRequestException json = assertThrows(InvalidRequestException.class,
                () -> RequestPacker.pack(JsonReader.parse(request)));
        assertEquals(List.of("above_maximum", "/containers", detail), List.of(json.reason(), json.field(), json.detail()));
        InvalidRequestException object = assertThrows(InvalidRequestException.class,
                () -> new Packer(PackingConfig.fast(60_000)).pack(List.of(cubes(items)), List.of(box(cost, quantity, price))));
        assertEquals(List.of("above_maximum", "/containers", detail),
                List.of(object.reason(), object.field(), object.detail()));
    }

    /**
     * What a billing objective could sum, in weight ticks, is held to 2^63 - 1 on both paths: a
     * 2000 mm cube bills about 2.9e19 at a divisor of 1 in millimetres and pounds, and three
     * 1000 mm cubes pass it only together.
     */
    @Test
    void theWeightABillingObjectiveCouldSumIsHeldToTheCeilingOnBothPaths() {
        assertBilledRefused("shipping_cost", 1, 2000, 1);
        assertBilledRefused("shipping_cost", 3, 1000, 3);
        assertBilledAdmitted("shipping_cost", 1, 1000, 1);
        assertBilledAdmitted("default", 1, 2000, 1);
    }

    private static void assertBilledRefused(String objective, long items, int sideMm, long quantity) {
        String detail = "must bill at most 9223372036854775807 weight ticks in all across the containers the items can open";
        InvalidRequestException json = assertThrows(InvalidRequestException.class,
                () -> RequestPacker.pack(JsonReader.parse(billedRequest(objective, items, sideMm, quantity))));
        assertEquals(List.of("above_maximum", "/containers", detail), List.of(json.reason(), json.field(), json.detail()));
        InvalidRequestException object = assertThrows(InvalidRequestException.class,
                () -> billedPacker(objective).pack(List.of(cubes(items)), List.of(billedBox(sideMm, quantity))));
        assertEquals(List.of("above_maximum", "/containers", detail),
                List.of(object.reason(), object.field(), object.detail()));
    }

    private static void assertBilledAdmitted(String objective, long items, int sideMm, long quantity) {
        RequestPacker.pack(JsonReader.parse(billedRequest(objective, items, sideMm, quantity)));
        billedPacker(objective).pack(List.of(cubes(items)), List.of(billedBox(sideMm, quantity)));
    }

    private static Packer billedPacker(String objective) {
        return new Packer(PackingConfig.builder(com.packvium.config.SolverProfile.FAST).timeLimitMs(60_000)
                .objective(objective).dimensionalWeightDivisor(1L).dimensionalWeightLengthUnit("mm")
                .dimensionalWeightWeightUnit("lb").build());
    }

    private static Container billedBox(int sideMm, long quantity) {
        return Container.builder("box", Dimensions.mm(sideMm, sideMm, sideMm)).quantity(quantity).build();
    }

    private static String billedRequest(String objective, long items, int sideMm, long quantity) {
        return """
                {"units": {"length": "mm"},
                 "configuration": {"solver_profile": "fast", "time_limit_ms": 60000, "objective": "%s",
                                   "dimensional_weight_divisor": 1, "dimensional_weight_length_unit": "mm",
                                   "dimensional_weight_weight_unit": "lb",
                                   "effort_budget": {"max_candidates_evaluated": 200000}},
                 "items": [{"id": "cube", "quantity": %d, "dimensions": {"length": "50", "width": "50", "height": "50"}}],
                 "containers": [{"id": "box", "quantity": %d,
                                 "inner_dimensions": {"length": "%d", "width": "%d", "height": "%d"}}]}"""
                .formatted(objective, items, quantity, sideMm, sideMm, sideMm);
    }

    private static Item cubes(long quantity) {
        return Item.builder("cube", Dimensions.mm(50, 50, 50)).quantity(quantity).build();
    }

    private static Container box(long cost, Long quantity, long price) {
        return Container.builder("box", Dimensions.mm(100, 100, 100)).costMinor(cost).quantity(quantity)
                .rateTable(new RateTable(List.of(1000L), List.of(price), 0, 0)).build();
    }

    /** {@code items} cubes and one box type priced {@code cost}, with one bracket at {@code price}. */
    private static String moneyRequest(long items, long cost, Long quantity, long price) {
        return """
                {"configuration": {"time_limit_ms": 60000, "effort_budget": {"max_candidates_evaluated": 200000}},
                 "items": [{"id": "cube", "quantity": %d, "dimensions": {"length": "50", "width": "50", "height": "50"}}],
                 "containers": [{"id": "box", "cost_minor": %d,%s
                                 "inner_dimensions": {"length": "100", "width": "100", "height": "100"},
                                 "rate_table": {"weight_brackets_g": [1000], "prices_minor": [%d]}}]}"""
                .formatted(items, cost, quantity == null ? "" : " \"quantity\": " + quantity + ",", price);
    }

    private static Item hull(List<long[]> points) {
        List<Vertex> vertices = points.stream()
                .map(point -> new Vertex(point[0] * TICKS_PER_MM, point[1] * TICKS_PER_MM, point[2] * TICKS_PER_MM))
                .toList();
        return Item.builder("big", Dimensions.mm(100, 100, 100)).shapeType(ShapeType.CONVEX_HULL)
                .hullVertices(vertices).build();
    }

    /** Sixteen convex-position points at two heights, in millimetres; 32 vertices in all. */
    private static List<long[]> sixteenGonPrism() {
        // Every primitive edge vector with its opposite, in angle order, closes into a convex polygon.
        long[][] edges = {{1, 0}, {2, 1}, {1, 1}, {1, 2}, {0, 1}, {-1, 2}, {-1, 1}, {-2, 1},
            {-1, 0}, {-2, -1}, {-1, -1}, {-1, -2}, {0, -1}, {1, -2}, {1, -1}, {2, -1}};
        List<long[]> prism = new ArrayList<>();
        for (long z : new long[] {0, 10}) {
            long x = 0;
            long y = 0;
            for (long[] edge : edges) {
                prism.add(new long[] {x + 5, y + 5, z});
                x += edge[0];
                y += edge[1];
            }
        }
        return prism;
    }

    private static String hullRequest(List<long[]> points) {
        List<String> vertices = points.stream()
                .map(point -> "{\"x\": \"%d\", \"y\": \"%d\", \"z\": \"%d\"}".formatted(point[0], point[1], point[2]))
                .toList();
        // Counted work decides the answer; the long time limit is only a fuse, since building a
        // 32-vertex shape is the slowest admitted case.
        return """
                {"units": {"length": "mm"},
                 "configuration": {"solver_profile": "balanced", "max_containers": 1, "time_limit_ms": 60000,
                                   "effort_budget": {"max_candidates_evaluated": 200000}},
                 "items": [{"id": "big", "shape_type": "convex_hull", "hull_vertices": [%s],
                            "dimensions": {"length": "100", "width": "100", "height": "100"}}],
                 "containers": [{"id": "crate",
                                 "inner_dimensions": {"length": "100", "width": "100", "height": "100"}}]}"""
                .formatted(String.join(", ", vertices));
    }

    /** A one-bracket table whose price, surcharged by {@code permille}, is the top amount. */
    private static String rateRequest(long price, long permille) {
        return """
                {"configuration": {"time_limit_ms": 60000, "effort_budget": {"max_candidates_evaluated": 200000}},
                 "items": [{"id": "cube", "dimensions": {"length": "50", "width": "50", "height": "50"}}],
                 "containers": [{"id": "box", "inner_dimensions": {"length": "100", "width": "100", "height": "100"},
                                 "rate_table": {"weight_brackets_g": [1000], "prices_minor": [%d],
                                                "fuel_surcharge_permille": %d}}]}"""
                .formatted(price, permille);
    }
}
