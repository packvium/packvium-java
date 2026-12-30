package com.packvium.algorithm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.packvium.serialization.JsonReader;
import com.packvium.serialization.JsonWriter;
import com.packvium.serialization.RequestPacker;
import com.packvium.validation.ResultValidator;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * An order the effort budget cut while choosing among boxes is finished. The finishing
 * step gets the budget once more, never touches an answer that is whole, and never lifts a
 * reported counter past its limit.
 */
@SuppressWarnings("unchecked")
class FinishedOrderTest {
    private static final long BUDGET = 200;
    private static final String ITEMS = """
            {"id":"book","quantity":3,"dimensions":{"length":"180","width":"130","height":"40"}},
            {"id":"mug","quantity":3,"dimensions":{"length":"110","width":"100","height":"90"}},
            {"id":"lamp","quantity":2,"dimensions":{"length":"190","width":"110","height":"100"}}""";

    /** Forty box types, {@code stock} of each. */
    private static String manyBoxes(int stock) {
        List<String> boxes = new ArrayList<>();
        for (int index = 0; index < 40; index++) {
            boxes.add("""
                    {"id":"box-%02d","quantity":%d,"inner_dimensions":{"length":"%d","width":"%d","height":"%d"}}"""
                    .formatted(index, stock, 200 + 6 * index, 160 + 4 * index, 120 + 3 * index));
        }
        return String.join(",", boxes);
    }

    private static String request(String profile, long budget, String configuration, String items, String containers) {
        return """
                {"units":{"length":"mm"},
                 "configuration":{"solver_profile":"%s","time_limit_ms":60000,
                                  "effort_budget":{"max_search_nodes":%d}%s},
                 "items":[%s],
                 "containers":[%s]}""".formatted(profile, budget, configuration, items, containers);
    }

    private static String request(String profile) {
        return request(profile, BUDGET, "", ITEMS, manyBoxes(4));
    }

    private static Map<String, Object> pack(String request) {
        return RequestPacker.pack(JsonReader.parse(request));
    }

    private static List<Map<String, Object>> list(Map<String, Object> result, String key) {
        return (List<Map<String, Object>>) result.get(key);
    }

    private static int placed(Map<String, Object> result) {
        return list(result, "containers").stream().mapToInt(box -> ((List<?>) box.get("placements")).size()).sum();
    }

    @ParameterizedTest
    @ValueSource(strings = {"fast", "balanced", "quality"})
    void aBudgetSpentChoosingABoxLeavesNoUnitBehind(String profile) {
        String request = request(profile);
        Map<String, Object> result = pack(request);

        assertEquals(List.of(), result.get("unpacked_items"));
        assertEquals(8, placed(result));
        assertEquals(List.of(), ResultValidator.validate(request, JsonWriter.write(result)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"fast", "quality"})
    void theAnswerStillSaysTheBudgetStoppedItAndNoCounterPassesItsLimit(String profile) {
        Map<String, Object> algorithm = (Map<String, Object>) pack(request(profile)).get("algorithm");
        Map<String, Object> metrics = (Map<String, Object>) algorithm.get("metrics");

        assertEquals(true, algorithm.get("effort_limit_reached"));
        assertTrue(((Number) metrics.get("search_nodes_expanded")).longValue() <= BUDGET);
    }

    @Test
    void twoRunsFinishTheOrderTheSameWay() {
        assertEquals(pack(request("quality")).get("containers"), pack(request("quality")).get("containers"));
    }

    @Test
    void aBoxCountLimitStopsTheFinishingStep() {
        Map<String, Object> result = pack(request("fast", BUDGET, ",\"max_containers\":1", ITEMS, manyBoxes(4)));

        assertEquals(1, list(result, "containers").size());
        assertEquals(List.of("effort_limit"),
                list(result, "unpacked_items").stream().map(unit -> unit.get("reason")).distinct().toList());
    }

    @Test
    void noBoxIsOpenedPastItsStock() {
        Map<String, Object> result = pack(request("fast", BUDGET, "", ITEMS, manyBoxes(1)));
        List<Object> opened = list(result, "containers").stream().map(box -> box.get("container_type")).toList();

        assertEquals(List.of(), result.get("unpacked_items"));
        assertEquals(opened.size(), new HashSet<>(opened).size());
    }

    @Test
    void aBudgetThatStopsMidBoxDoesNotOpenASecondOne() {
        Map<String, Object> result = pack(request("fast", 5, "", ITEMS,
                "{\"id\":\"crate\",\"inner_dimensions\":{\"length\":\"900\",\"width\":\"900\",\"height\":\"900\"}}"));

        // The crate still has room. The step refills it first, and its own five nodes end there.
        assertEquals(1, list(result, "containers").size());
        assertFalse(list(result, "unpacked_items").isEmpty());
    }

    @Test
    void anItemThatFitsNoBoxStaysExplainedAndTheRestShip() {
        String mast = ",{\"id\":\"mast\",\"quantity\":1,"
                + "\"dimensions\":{\"length\":\"5000\",\"width\":\"10\",\"height\":\"10\"}}";
        Map<String, Object> result = pack(request("fast", BUDGET, "", ITEMS + mast, manyBoxes(4)));

        assertEquals(List.of(List.of("mast#1", "no_compatible_container_dimensions")),
                list(result, "unpacked_items").stream()
                        .map(unit -> List.of(unit.get("item_id"), unit.get("reason"))).toList());
    }
}
