package com.packvium.algorithm;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.packvium.serialization.JsonReader;
import com.packvium.serialization.RequestPacker;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * A complete lattice ends the search only where it attains the request's bound; elsewhere
 * the added block start still runs. Six cartons lie flat in the box as one lattice, and seven with
 * two turned into the strip it leaves. Expected values are Python's for the same requests.
 */
class LatticeExitTest {
    private static Map<?, ?> pack(String profile, int quantity, String containerLimit, boolean coordinates) {
        String request = """
                {"units": {"length": "mm"},
                 "configuration": {"solver_profile": "%s", "time_limit_ms": 60000,
                                   "require_placement_coordinates": %s},
                 "items": [{"id": "carton", "quantity": %d,
                            "dimensions": {"length": "100", "width": "200", "height": "200"}}],
                 "containers": [{"id": "box"%s,
                                 "inner_dimensions": {"length": "500", "width": "300", "height": "200"}}]}
                """.formatted(profile, coordinates, quantity, containerLimit);
        return RequestPacker.pack(JsonReader.parse(request));
    }

    private static List<String> startedSolvers(Map<?, ?> result) {
        List<?> starts = (List<?>) ((Map<?, ?>) result.get("termination")).get("starts");
        return starts.stream().map(start -> (Map<?, ?>) start)
                .filter(start -> Boolean.TRUE.equals(start.get("started")))
                .map(start -> ((String) start.get("id")).split(":")[0]).toList();
    }

    @Test
    void aLatticeAboveTheBoundLeavesOnlyTheBlockStartToRun() {
        for (String profile : List.of("fast", "balanced", "quality")) {
            for (boolean coordinates : List.of(true, false)) {
                Map<?, ?> result = pack(profile, 14, "", coordinates);
                assertEquals(List.of("grid", "homogeneous_blocks"), startedSolvers(result));
                assertEquals(2, ((List<?>) result.get("containers")).size());
            }
        }
    }

    @Test
    void aLatticeThatAttainsTheBoundEndsTheSearch() {
        assertEquals(List.of("grid"), startedSolvers(pack("balanced", 6, "", true)));
    }

    @Test
    void aRestartBudgetOfTwoStillBuysTheBlockStartAfterALattice() {
        for (int restarts : List.of(1, 2, 8)) {
            Map<?, ?> result = RequestPacker.pack(JsonReader.parse("""
                    {"configuration": {"solver_profile": "balanced", "time_limit_ms": 60000,
                                       "effort_budget": {"max_restarts": %d}},
                     "items": [{"id": "carton", "quantity": 14,
                                "dimensions": {"length": "100", "width": "200", "height": "200"}}],
                     "containers": [{"id": "box",
                                     "inner_dimensions": {"length": "500", "width": "300", "height": "200"}}]}
                    """.formatted(restarts)));
            assertEquals(restarts == 1 ? List.of("grid") : List.of("grid", "homogeneous_blocks"),
                    startedSolvers(result));
            assertEquals(restarts == 1 ? 3 : 2, ((List<?>) result.get("containers")).size());
        }
    }

    @Test
    void anIncompleteLatticeIsCompletedByTheBlockStartUnderFast() {
        assertEquals(List.of(), pack("fast", 7, ", \"quantity\": 1", true).get("unpacked_items"));
    }

    @Test
    void aLatticeAnswerStandsWhereABlockStartWouldScanTooMuch() {
        // 3,600 cartons at six a box are above the bound, and 3,600 x 600 containers is past the scan limit.
        for (boolean coordinates : List.of(true, false)) {
            Map<?, ?> result = pack("fast", 3_600, "", coordinates);
            assertEquals(List.of("grid"), startedSolvers(result));
            assertEquals(600, ((List<?>) result.get("containers")).size());
        }
    }
}
