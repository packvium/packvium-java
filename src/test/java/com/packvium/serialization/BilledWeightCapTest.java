package com.packvium.serialization;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.packvium.config.PackingConfig;
import com.packvium.config.SolverProfile;
import com.packvium.domain.Container;
import com.packvium.domain.Dimensions;
import com.packvium.domain.Item;
import com.packvium.support.RequestObjects;
import com.packvium.support.RequestRules;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * {@code max_containers} caps the boxes the billed-weight ceiling charges. Three 1,000 mm
 * boxes bill past 2^63 - 1 weight ticks together (divisor 1, in mm and lb); only as many boxes as
 * the limit can open, so the charge is that many of the dearest boxes. Each case is one request as
 * JSON and as objects, and both paths must agree.
 */
class BilledWeightCapTest {
    private static final String DETAIL =
            "must bill at most 9223372036854775807 weight ticks in all across the containers the items can open";
    /** A box type's side in millimetres and its stock; a null stock is unlimited. */
    private record Box(int side, Long stock) {
    }

    @Test
    void aLimitBelowTheBoxesTheStockCouldOpenIsAdmittedOnBothPaths() {
        for (String objective : List.of("shipping_cost", "lowest_landed_cost")) {
            for (long limit : new long[] {1, 2}) {
                List<Box> boxes = List.of(new Box(1000, 3L));
                assertDoesNotThrow(() -> RequestRules.check(json(boxes, objective, limit)), objective + limit);
                assertDoesNotThrow(() -> check(boxes, objective, limit), objective + limit);
            }
        }
        Object result = RequestPacker.pack(json(List.of(new Box(1000, 3L)), "shipping_cost", 1L));
        assertEquals(1, ((List<?>) ((java.util.Map<?, ?>) result).get("containers")).size());
    }

    @Test
    void aLimitThatLetsThreeBoxesOpenIsStillRefusedOnBothPaths() {
        for (String objective : List.of("shipping_cost", "lowest_landed_cost")) {
            for (Long limit : new Long[] {3L, 5L, null}) {
                assertRefused(List.of(new Box(1000, 3L)), objective, limit);
            }
        }
    }

    @Test
    void unlimitedStockIsChargedOnlyUpToTheLimit() {
        assertDoesNotThrow(() -> check(List.of(new Box(1000, null)), "shipping_cost", 1L));
        assertDoesNotThrow(() -> RequestRules.check(json(List.of(new Box(1000, null)), "shipping_cost", 1L)));
        assertRefused(List.of(new Box(1000, null)), "shipping_cost", 3L);
        assertRefused(List.of(new Box(1000, null)), "shipping_cost", null);
    }

    @Test
    void theDearestTypesAreChargedFirstWhateverTheCatalogueOrder() {
        for (List<Box> order : List.of(List.of(new Box(1300, 1L), new Box(1000, 3L)),
                List.of(new Box(1000, 3L), new Box(1300, 1L)))) {
            assertDoesNotThrow(() -> RequestRules.check(json(order, "shipping_cost", 1L)));
            assertDoesNotThrow(() -> check(order, "shipping_cost", 1L));
            assertRefused(order, "shipping_cost", 2L);
        }
        assertRefused(List.of(new Box(1000, 3L), new Box(2000, 1L)), "shipping_cost", 1L);
        assertRefused(List.of(new Box(2000, 3L)), "shipping_cost", 1L);
    }

    @Test
    void theOuterSizeAndTheItemWeightStillCountUnderALimit() {
        InvalidRequestException json = assertThrows(InvalidRequestException.class,
                () -> RequestRules.check(JsonReader.parse(request(List.of(new Box(1000, 3L)), "shipping_cost", 1L,
                        ", \"outer_dimensions\": {\"length\": \"1400\", \"width\": \"1400\", \"height\": \"1400\"}",
                        "\"1000\""))));
        assertEquals(List.of("above_maximum", "/containers", DETAIL), List.of(json.reason(), json.field(), json.detail()));
        InvalidRequestException heavy = assertThrows(InvalidRequestException.class,
                () -> RequestRules.check(JsonReader.parse(request(List.of(new Box(1300, 1L)), "shipping_cost", 1L, "",
                        "{\"value\": \"500000000000000000\", \"unit\": \"ticks\"}"))));
        assertEquals(List.of("above_maximum", "/containers", DETAIL), List.of(heavy.reason(), heavy.field(), heavy.detail()));
    }

    private static void assertRefused(List<Box> boxes, String objective, Long limit) {
        InvalidRequestException json = assertThrows(InvalidRequestException.class,
                () -> RequestRules.check(json(boxes, objective, limit)), "json " + boxes + objective + limit);
        assertEquals(List.of("above_maximum", "/containers", DETAIL), List.of(json.reason(), json.field(), json.detail()));
        InvalidRequestException object = assertThrows(InvalidRequestException.class,
                () -> check(boxes, objective, limit), "objects " + boxes + objective + limit);
        assertEquals(List.of("above_maximum", "/containers", DETAIL),
                List.of(object.reason(), object.field(), object.detail()));
    }

    @Test
    void aDivisorWithoutAnObjectiveBillsNothingAndIsAnswered() {
        for (String objective : List.of("", "\"objective\": null, ")) {
            String request = """
                    {"configuration": {%s"dimensional_weight_divisor": 5000},
                     "items": [{"id": "cube", "dimensions": {"length": 10, "width": 10, "height": 10}}],
                     "containers": [{"id": "box", "inner_dimensions": {"length": 30, "width": 30, "height": 30}}]}"""
                    .formatted(objective);
            assertDoesNotThrow(() -> RequestRules.check(JsonReader.parse(request)), objective);
        }
    }

    private static void check(List<Box> boxes, String objective, Long limit) {
        List<Container> containers = new ArrayList<>();
        for (int index = 0; index < boxes.size(); index++) {
            Box box = boxes.get(index);
            containers.add(Container.builder("box-" + index, Dimensions.mm(box.side(), box.side(), box.side()))
                    .quantity(box.stock()).build());
        }
        PackingConfig config = PackingConfig.builder(SolverProfile.FAST).objective(objective)
                .dimensionalWeightDivisor(1L).dimensionalWeightLengthUnit("mm").dimensionalWeightWeightUnit("lb")
                .maxContainers(limit).build();
        Item cubes = Item.builder("cube", Dimensions.mm(100, 100, 100)).quantity(3).build();
        RequestObjects.check(List.of(cubes), containers, config, List.of(), null);
        assertEquals(Optional.ofNullable(limit), config.maxContainers());
    }

    private static Object json(List<Box> boxes, String objective, Long limit) {
        return JsonReader.parse(request(boxes, objective, limit, "", "\"1000\""));
    }

    private static String request(List<Box> boxes, String objective, Long limit, String boxExtra, String weight) {
        List<String> containers = new ArrayList<>();
        for (int index = 0; index < boxes.size(); index++) {
            Box box = boxes.get(index);
            String side = "\"" + box.side() + "\"";
            containers.add("{\"id\": \"box-%d\", %s\"inner_dimensions\": {\"length\": %s, \"width\": %s, \"height\": %s}%s%s}"
                    .formatted(index, box.stock() == null ? "" : "\"quantity\": " + box.stock() + ", ", side, side,
                            side, objective.equals("lowest_landed_cost")
                                    ? ", \"rate_table\": {\"weight_brackets_g\": [1000, 500000000000], \"prices_minor\": [500, 900]}"
                                    : "", boxExtra));
        }
        return """
                {"units": {"length": "mm"},
                 "configuration": {"solver_profile": "fast", "objective": "%s", "dimensional_weight_divisor": 1,
                                   "dimensional_weight_length_unit": "mm", "dimensional_weight_weight_unit": "lb"%s},
                 "items": [{"id": "cube", "quantity": 3, "weight": %s,
                            "dimensions": {"length": "100", "width": "100", "height": "100"}}],
                 "containers": [%s]}""".formatted(objective, limit == null ? ", \"max_containers\": null"
                : ", \"max_containers\": " + limit, weight, String.join(", ", containers));
    }
}
