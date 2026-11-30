package com.packvium.algorithm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.packvium.serialization.JsonReader;
import com.packvium.serialization.RequestPacker;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.Test;

/**
 * An effort budget names a stop, and a node limit is a search bound, held on the shared regression
 * fixtures the corpus pins, so they run without a tagged checkout.
 */
class EffortBoundaryTest {
    @Test
    void aStartThatFinishesOnExactlyItsBudgetIsComplete() throws IOException {
        Map<?, ?> result = pack("effort-exact-boundary");
        assertEquals(false, algorithm(result).get("effort_limit_reached"));
        assertEquals("complete", termination(result).get("code"));
        assertEquals(false, termination(result).get("winning_start_truncated"));
        assertEquals(73061L, algorithm(result).get("placements_attempted"));
    }

    @Test
    void oneStepShortOfThatBudgetIsAnEffortStop() throws IOException {
        Map<?, ?> result = pack("effort-exact-boundary-one-short");
        assertEquals(true, algorithm(result).get("effort_limit_reached"));
        assertEquals("effort_limit", termination(result).get("code"));
        assertEquals(73060L, algorithm(result).get("placements_attempted"));
    }

    @Test
    void aBudgetThatCutsALosingStartSaysTheAnswerDependsOnIt() throws IOException {
        assertEquals(true, termination(pack("effort-budget-truncated-loser")).get("any_start_truncated"));
    }

    /** No counter of a budgeted start ends above its limit; the binding one ends on it. */
    @Test
    void noCounterEndsAboveItsLimit() throws IOException {
        Map<?, ?> algorithm = algorithm(pack("effort-exact-boundary-one-short"));
        Map<?, ?> metrics = (Map<?, ?>) algorithm.get("metrics");
        long[] counters = {(Long) algorithm.get("candidates_evaluated"), (Long) algorithm.get("placements_attempted"),
            (Long) metrics.get("search_nodes_expanded")};
        for (long counter : counters) {
            assertTrue(counter <= 73060L, "a counter ends at " + counter);
        }
        assertEquals(73060L, counters[1]);
    }

    /** {@code solvers: ["homogeneous_blocks"]} under {@code fast} and {@code balanced} admits its first node. */
    @Test
    void theBlockSolverCarriesItsOwnNodeBoundOutsideQuality() throws IOException {
        for (String fixture : new String[] {"homogeneous-blocks-fast-admits-first-node",
            "homogeneous-blocks-balanced-admits-first-node"}) {
            Map<?, ?> result = pack(fixture);
            assertEquals(true, result.get("complete"), fixture);
            assertEquals(false, algorithm(result).get("time_limit_reached"), fixture);
        }
    }

    @Test
    void aNodeLimitStopIsNotATimeLimit() throws IOException {
        Map<?, ?> result = pack("homogeneous-blocks-node-limit-is-not-a-time-limit");
        assertEquals("best_found", result.get("status"));
        assertEquals(false, algorithm(result).get("time_limit_reached"));
        assertEquals(false, algorithm(result).get("effort_limit_reached"));
    }

    private static Map<?, ?> pack(String fixture) throws IOException {
        try (InputStream stream = Objects.requireNonNull(
                EffortBoundaryTest.class.getResourceAsStream("/regression/" + fixture + ".json"))) {
            return RequestPacker.pack(JsonReader.parse(new String(stream.readAllBytes(), StandardCharsets.UTF_8)));
        }
    }

    private static Map<?, ?> algorithm(Map<?, ?> result) {
        return (Map<?, ?>) result.get("algorithm");
    }

    private static Map<?, ?> termination(Map<?, ?> result) {
        return (Map<?, ?>) result.get("termination");
    }
}
