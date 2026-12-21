package com.packvium.algorithm;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/**: the block lattice runs on all the time left; every other start keeps its share. */
class TimeSlicingTest {
    @Test
    void theBlockStartRunsOnAllTheTimeLeft() {
        assertTrue(SolverOrchestrator.runsUnsliced(new Start(new HomogeneousBlockSolver(List.of()), "small_edge", List.of())));
        assertFalse(SolverOrchestrator.runsUnsliced(
                new Start(new ExtremePointSolver(List.of(), null), "small_edge", List.of())));
    }
}
