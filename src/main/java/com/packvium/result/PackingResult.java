package com.packvium.result;

import com.packvium.domain.PackedContainer;
import com.packvium.domain.UnpackedItem;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** One ranked answer: its containers, what it left behind, and the facts about how it was found. */
public record PackingResult(
        PackingStatus status,
        List<PackedContainer> containers,
        List<UnpackedItem> unpacked,
        AlgorithmReport algorithm,
        List<Long> score,
        List<String> warnings,
        List<PackingResult> alternatives,
        ResultFact feasibility,
        ResultFact termination,
        ResultFact optimality,
        String objective,
        Optional<String> currency) {

    /**
     * {@code currency}: the request's ISO 4217 code, echoed only when the request declares one,
     * by the answer and by every alternative alike; never priced, converted or ranked by.
     */
    public PackingResult {
        containers = List.copyOf(containers);
        unpacked = List.copyOf(unpacked);
        score = List.copyOf(score);
        warnings = List.copyOf(warnings);
        alternatives = List.copyOf(alternatives);
    }

    /** Derives feasibility and optimality from the status, as every Packvium engine does. */
    public static PackingResult of(PackingStatus status, List<PackedContainer> containers, List<UnpackedItem> unpacked,
            AlgorithmReport algorithm, List<Long> score, List<String> warnings, ResultFact termination,
            String objective) {
        return of(status, containers, unpacked, algorithm, score, warnings, termination, objective, Map.of());
    }

    /**
     * As {@link #of(PackingStatus, List, List, AlgorithmReport, List, List, ResultFact, String)},
     * with the fields the optimality fact states against the request's lower bound: none, or
     * {@code lower_bound} and, where the score misses it, {@code gap_key}, {@code absolute_gap} and
     * {@code relative_gap}.
     */
    public static PackingResult of(PackingStatus status, List<PackedContainer> containers, List<UnpackedItem> unpacked,
            AlgorithmReport algorithm, List<Long> score, List<String> warnings, ResultFact termination,
            String objective, Map<String, Object> optimalityFields) {
        boolean complete = unpacked.isEmpty();
        return new PackingResult(status, containers, unpacked, algorithm, score, warnings, List.of(),
                new ResultFact(feasibility(status, complete)), termination,
                new ResultFact(optimality(status, complete), optimalityFields), objective, Optional.empty());
    }

    public PackingResult withAlternatives(List<PackingResult> chosen) {
        return new PackingResult(status, containers, unpacked, algorithm, score, warnings, chosen, feasibility,
                termination, optimality, objective, currency);
    }

    /** This answer and every alternative, echoing {@code code}; empty echoes nothing. O(alternatives). */
    public PackingResult withCurrency(Optional<String> code) {
        List<PackingResult> echoing = alternatives.stream().map(alternative -> alternative.withCurrency(code)).toList();
        return new PackingResult(status, containers, unpacked, algorithm, score, warnings, echoing, feasibility,
                termination, optimality, objective, code);
    }

    public boolean complete() {
        return unpacked.isEmpty();
    }

    public long packedItemCount() {
        return containers.stream().mapToLong(PackedContainer::placementCount).sum();
    }

    private static String feasibility(PackingStatus status, boolean complete) {
        if (status == PackingStatus.INFEASIBLE) {
            return "infeasible";
        }
        return complete && status != PackingStatus.INVALID_RESULT ? "feasible" : "unknown";
    }

    private static String optimality(PackingStatus status, boolean complete) {
        if (status == PackingStatus.OPTIMAL) {
            return "proven_optimal";
        }
        if (status == PackingStatus.INFEASIBLE) {
            return "proven_infeasible";
        }
        return !complete && status != PackingStatus.INVALID_RESULT ? "best_found" : "not_proven";
    }
}
