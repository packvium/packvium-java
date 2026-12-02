package com.packvium.algorithm;

import com.packvium.support.Arithmetic;
import com.packvium.config.EffortBudget;
import java.util.Optional;
import java.util.function.LongSupplier;

/**
 * Monotonic budget that can hand bounded sub-budgets to individual multi-starts.
 *
 * <p>An attached {@link EffortBudget} is read against a live {@link SearchStats}, so
 * {@link #expired()} trips on whichever bound -- time or counted work -- is hit first. This is
 * the only class that reads a clock.
 *
 * <p>A spent budget answers {@code true} to a poll, and that poll is a search refusing further
 * work: the deadline records it ({@link #effortStopped()}), so the effort flag says the budget
 * stopped the search, not that a counter equals its limit afterwards. A search that used exactly
 * its budget and finished was not stopped. Code asking afterwards whether a search was cut reads
 * {@link #stopped()}, which records nothing.
 */
public final class Deadline {
    /** A multi-start never gets less, or a long start list would hand out slices too small to place one item. */
    public static final long MINIMUM_SLICE_NS = 1_000_000;

    private final long limitNs;
    private final LongSupplier clock;
    private final long started;
    private final EffortBudget effortBudget;
    private final SearchStats stats;
    /** Per-solve state: set once a poll found the effort budget spent and the search stopped there. */
    private boolean effortStopped;

    private Deadline(long limitNs, LongSupplier clock, EffortBudget effortBudget, SearchStats stats) {
        this.limitNs = limitNs;
        this.clock = clock;
        this.effortBudget = effortBudget;
        this.stats = stats;
        this.started = clock.getAsLong();
    }

    public static Deadline ofMilliseconds(long milliseconds) {
        return ofMilliseconds(milliseconds, System::nanoTime);
    }

    public static Deadline ofMilliseconds(long milliseconds, LongSupplier clock) {
        return new Deadline(Math.multiplyExact(milliseconds, 1_000_000L), clock, null, null);
    }

    public long elapsedMs() {
        return (clock.getAsLong() - started) / 1_000_000;
    }

    public long remainingNs() {
        return limitNs - (clock.getAsLong() - started);
    }

    /** Whether the budget is spent; a query that records nothing. */
    public boolean effortExceeded() {
        return effortBudget != null && stats != null && exceeded(effortBudget, stats);
    }

    /**
     * Whether the effort budget stops the search at this poll, recording that it did. Only a
     * caller about to do more work asks: asking is refusing it.
     */
    public boolean effortStops() {
        if (!effortExceeded()) {
            return false;
        }
        effortStopped = true;
        return true;
    }

    /** Whether a poll found the effort budget spent and the search stopped there. */
    public boolean effortStopped() {
        return effortStopped;
    }

    /** Whether the search was cut, by the effort budget at a poll or by the clock; records nothing. */
    public boolean stopped() {
        return effortStopped || remainingNs() <= 0;
    }

    /** A poll before more work: {@link #effortStops()} or the clock. */
    public boolean expired() {
        return effortStops() || remainingNs() <= 0;
    }

    /**
     * The {@code placementsAttempted} and {@code candidatesEvaluated} values of {@code counted} at
     * which the budget stops a search, {@link Long#MAX_VALUE} for a counter no limit reads. A scan
     * compares a counter with its ceiling before each step, so the counter never passes its limit.
     * O(1).
     */
    long[] placementCeilings(SearchStats counted) {
        if (effortBudget == null || stats != counted) {
            return new long[] {Long.MAX_VALUE, Long.MAX_VALUE};
        }
        return new long[] {effortBudget.maxPlacementAttempts().orElse(Long.MAX_VALUE),
            effortBudget.maxCandidatesEvaluated().orElse(Long.MAX_VALUE)};
    }

    /**
     * Whether the budget leaves room for {@code candidates}, {@code placements} and {@code nodes}
     * more counted steps on {@code counted}, so a solver that counts a run of steps at once never
     * passes a limit; a query that records nothing. O(1).
     */
    boolean effortRoom(SearchStats counted, long candidates, long placements, long nodes) {
        if (effortBudget == null || stats != counted) {
            return true;
        }
        return effortBudget.maxCandidatesEvaluated().map(limit -> counted.candidatesEvaluated + candidates <= limit)
                .orElse(true)
                && effortBudget.maxPlacementAttempts().map(limit -> counted.placementsAttempted + placements <= limit)
                        .orElse(true)
                && effortBudget.maxSearchNodes().map(limit -> counted.searchNodesExpanded + nodes <= limit)
                        .orElse(true);
    }

    /**
     * The {@code searchNodesExpanded} of {@code counted} at which the attached budget stops a
     * search counting nodes there; empty when counting there can never trip it -- no budget, no
     * node bound, or a budget that reads another {@code SearchStats}.
     */
    Optional<Long> searchNodeCeiling(SearchStats counted) {
        if (effortBudget == null || stats != counted) {
            return Optional.empty();
        }
        return effortBudget.maxSearchNodes();
    }

    public Deadline slice(long parts) {
        return share(1, parts);
    }

    /**
     * {@code weight / total} of what is left, never below the minimum slice; all of it when this
     * is the last share. O(1).
     */
    public Deadline share(long weight, long total) {
        long remaining = remainingNs();
        if (total <= weight) {
            return new Deadline(remaining, clock, effortBudget, stats);
        }
        long part = remaining <= 0 ? remaining / total : Arithmetic.mulDiv(remaining, weight, total);
        return new Deadline(Math.max(part, Math.min(remaining, MINIMUM_SLICE_NS)), clock, effortBudget, stats);
    }

    /** Bind an effort budget to this start's own stats, keeping the same time bound. */
    public Deadline withEffort(EffortBudget budget, SearchStats startStats) {
        return new Deadline(remainingNs(), clock, budget, startStats);
    }

    public Deadline withoutEffort(SearchStats startStats) {
        return new Deadline(remainingNs(), clock, null, startStats);
    }

    public void check() {
        if (expired()) {
            throw new TimeLimitReached("Packing time limit reached");
        }
    }

    /** The three per-solve counters; {@code maxRestarts} is read by the portfolio loop itself. */
    static boolean exceeded(EffortBudget budget, SearchStats stats) {
        return budget.maxCandidatesEvaluated().map(limit -> stats.candidatesEvaluated >= limit).orElse(false)
                || budget.maxPlacementAttempts().map(limit -> stats.placementsAttempted >= limit).orElse(false)
                || budget.maxSearchNodes().map(limit -> stats.searchNodesExpanded >= limit).orElse(false);
    }
}
