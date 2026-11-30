package com.packvium.algorithm;

import com.packvium.result.SolverMetrics;

/** Per-start mutable work counters; lives only for the duration of one solve. */
public final class SearchStats {
    public long candidatesEvaluated;
    public long placementsAttempted;
    public long candidatePointsConsidered;
    public long collisionChecks;
    public long supportChecks;
    public long spacePartitions;
    public long searchNodesExpanded;

    public SolverMetrics metrics() {
        return new SolverMetrics(candidatePointsConsidered, placementsAttempted, candidatesEvaluated,
                collisionChecks, supportChecks, spacePartitions, searchNodesExpanded);
    }
}
