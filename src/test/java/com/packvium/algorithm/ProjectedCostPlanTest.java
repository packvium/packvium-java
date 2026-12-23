package com.packvium.algorithm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.packvium.serialization.JsonReader;
import com.packvium.serialization.RequestPacker;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**: under {@code lowest_cost} the greedy plan keeps the cheaper of two round rules. */
class ProjectedCostPlanTest {
    private static final String EIGHT_CUBES = """
            {"items":[{"id":"cube","quantity":8,"dimensions":{"length":"100","width":"100","height":"100"}}],
             "containers":[{"id":"dear","cost_minor":1000,"inner_dimensions":{"length":"200","width":"200","height":"200"}},
                           {"id":"cheap","cost_minor":100,"inner_dimensions":{"length":"200","width":"200","height":"100"}}],
             "configuration":{"objective":"lowest_cost","solver_profile":"%s","time_limit_ms":60000,
                              "effort_budget":{"max_candidates_evaluated":1000000}}}
            """;

    @SuppressWarnings("unchecked")
    @ParameterizedTest
    @ValueSource(strings = {"fast", "balanced", "quality"})
    void twoCheapBoxesBeatOneDearOne(String profile) {
        Map<String, Object> result = RequestPacker.pack(JsonReader.parse(EIGHT_CUBES.formatted(profile)));

        List<Object> score = (List<Object>) result.get("score");
        assertEquals(List.of(0L, 200L, 2L), score.subList(0, 3).stream().map(v -> ((Number) v).longValue()).toList());
        List<Map<String, Object>> containers = (List<Map<String, Object>>) result.get("containers");
        assertEquals(List.of("cheap", "cheap"),
                containers.stream().map(box -> (String) box.get("container_type")).collect(Collectors.toList()));
    }

    /** Every budget either finds the cheaper plan or says a larger one could change the answer. */
    @SuppressWarnings("unchecked")
    @Test
    void aCheaperPlanABudgetLeavesUnfinishedIsNeverDroppedInSilence() {
        Set<Boolean> seen = new HashSet<>();
        for (int budget = 8; budget < 200; budget++) {
            Map<String, Object> result = RequestPacker.pack(JsonReader.parse(EIGHT_CUBES.formatted("fast")
                    .replace("\"solver_profile\"", "\"solvers\":[\"extreme_points\"],\"solver_profile\"")
                    .replace("1000000}", budget + "}")));
            boolean best = ((List<Map<String, Object>>) result.get("containers")).stream()
                    .map(box -> box.get("container_type")).toList().equals(List.of("cheap", "cheap"));
            Map<String, Object> termination = (Map<String, Object>) result.get("termination");
            assertTrue(best || Boolean.TRUE.equals(termination.get("any_start_truncated")), "budget " + budget);
            seen.add(best);
        }
        assertEquals(Set.of(true, false), seen);
    }
}
