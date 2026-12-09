package com.packvium;

import com.packvium.algorithm.Deadline;
import com.packvium.algorithm.FixedLoad;
import com.packvium.algorithm.FixedPlacementAdmission;
import com.packvium.algorithm.ObjectiveBounds;
import com.packvium.algorithm.PortfolioRun;
import com.packvium.algorithm.RawSolution;
import com.packvium.algorithm.SolverOrchestrator;
import com.packvium.config.PackingConfig;
import com.packvium.domain.Container;
import com.packvium.domain.FixedPlacement;
import com.packvium.domain.Item;
import com.packvium.domain.PackedContainer;
import com.packvium.domain.PackingRequest;
import com.packvium.domain.PalletOverhang;
import com.packvium.domain.Placement;
import com.packvium.domain.UnpackedItem;
import com.packvium.extension.ExtensionRegistry;
import com.packvium.objective.LandedCostSolutionScorer;
import com.packvium.objective.ObjectiveRegistry;
import com.packvium.objective.SolutionScorer;
import com.packvium.result.AlgorithmReport;
import com.packvium.result.PackingResult;
import com.packvium.result.PackingStatus;
import com.packvium.result.ResultFact;
import com.packvium.result.StartRecord;
import com.packvium.result.TerminationSummary;
import com.packvium.support.RequestObjects;
import com.packvium.support.SortKey;
import com.packvium.support.StableSorter;
import com.packvium.validation.IndependentSolutionValidator;
import com.packvium.validation.ValidationIssue;
import com.packvium.validation.ValidationReport;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.LongSupplier;

/** Solves a request: runs the portfolio, validates and scores every answer, returns the best. */
public final class Packer {
    private final PackingConfig config;
    private final ExtensionRegistry extensions;
    private final Optional<SolutionScorer> solutionScorer;
    private final LongSupplier clock;

    /** No caller extensions, as PHP's {@code new Packer($config)} defaults to an empty registry. */
    public Packer(PackingConfig config) {
        this(config, ExtensionRegistry.none());
    }

    public Packer(PackingConfig config, ExtensionRegistry extensions) {
        this(config, extensions, Optional.empty(), System::nanoTime);
    }

    public Packer(PackingConfig config, ExtensionRegistry extensions, Optional<SolutionScorer> solutionScorer,
            LongSupplier clock) {
        this.config = config;
        this.extensions = extensions;
        this.solutionScorer = solutionScorer;
        this.clock = clock;
    }

    public PackingResult pack(List<Item> items, List<Container> containers) {
        return pack(items, containers, List.of());
    }

    /**
     * Pack {@code items} around {@code fixedPlacements}, the items already in a known place: they
     * take the first instances of their type, their containers open first and are kept, and they
     * come back {@code fixed}. A fixed set that cannot hold on its own is refused with
     * {@link com.packvium.validation.FixedPlacementException} before any search.
     *
     * <p>A value the request schema refuses is refused here as it is in a JSON request, with
     * {@link com.packvium.serialization.InvalidRequestException} naming its reason and JSON
     * Pointer, and a model that refuses a value while it is built throws
     * {@link com.packvium.support.ObjectRefusal}, a request error with the reason and no field.
     */
    public PackingResult pack(List<Item> items, List<Container> containers, List<FixedPlacement> fixedPlacements) {
        return pack(items, containers, fixedPlacements, null);
    }

    /**
     * As {@link #pack(List, List, List)}, declaring the request's ISO 4217 {@code currency}, or
     * null for none: the result echoes it, and a rate table that names another is refused.
     */
    public PackingResult pack(List<Item> items, List<Container> containers, List<FixedPlacement> fixedPlacements,
            String currency) {
        // The JSON path's rules, with the JSON path's reason and field: a request built from
        // objects is refused exactly where the same request as JSON would be.
        RequestObjects.check(items, containers, config, fixedPlacements, currency);
        return packChecked(items, containers, fixedPlacements).withCurrency(Optional.ofNullable(currency));
    }

    private PackingResult packChecked(List<Item> items, List<Container> containers,
            List<FixedPlacement> fixedPlacements) {
        // A pallet with an overhang limit is packed as its widened frame from here on, so no
        // solver, bound or validator needs to know the limit exists.
        PackingRequest request = new PackingRequest(items,
                containers.stream().map(PalletOverhang::solvingFrame).toList(), fixedPlacements);
        LandedCostSolutionScorer.requirePriceableObjective(config, request.containers());
        FixedLoad fixed = FixedPlacementAdmission.admit(request, config.minimumSupportRatio(), config.clearance(),
                config.maxContainers());
        // Once per pack, from the request alone and before the first solver runs, so that the
        // bound never depends on which solver won, how many starts ran or how much of the
        // deadline was left.
        Optional<long[]> objectiveBound = objectiveBound(request);
        Deadline deadline = Deadline.ofMilliseconds(config.timeLimitMs(), clock);
        SolverOrchestrator orchestrator = new SolverOrchestrator(extensions.placementConstraints(),
                extensions.itemOrderStrategies(), extensions.solvers(), extensions.candidateScorer(),
                extensions.containerSelector());
        PortfolioRun portfolio = orchestrator.solvePortfolio(fixed.free(), request.containers(), config, deadline,
                fixed.containers());
        SolutionScorer scorer = solutionScorer.orElseGet(() -> ObjectiveRegistry.resolve(config.objective(), config));
        Map<String, Long> requestOrder = new HashMap<>();
        for (int index = 0; index < request.items().size(); index++) {
            requestOrder.put(request.items().get(index).id(), (long) index);
        }
        List<PackingResult> ranked = new ArrayList<>();
        for (RawSolution raw : portfolio.solutions()) {
            ranked.add(rank(raw, request, portfolio.starts(), scorer, deadline, objectiveBound, requestOrder));
        }
        ranked = StableSorter.sortBy(ranked, result -> SortKey.of(
                result.status() == PackingStatus.INVALID_RESULT ? 1L : 0L,
                new SortKey(List.copyOf(result.score())), result.algorithm().solver()));
        List<PackingResult> valid = ranked.stream().filter(result -> result.status() != PackingStatus.INVALID_RESULT)
                .toList();
        List<PackingResult> selected = valid.isEmpty() ? ranked : valid;
        PackingResult best = selected.get(0);
        LandedCostSolutionScorer.requirePriceable(best.containers(), config);
        // The unpriceable sentinel is a search device, never an answer, for runner-ups too: filter
        // before slicing to top-k.
        List<PackingResult> alternatives = selected.subList(1, selected.size()).stream()
                .filter(result -> LandedCostSolutionScorer.unpriceableContainer(result.containers(), config).isEmpty())
                .limit(Math.max(0, config.topK() - 1)).toList();
        return best.withAlternatives(alternatives);
    }

    /**
     * The request's lower bound in the objective's score order, or empty. Over every instance,
     * fixed placements included. A custom solution scorer ranks by positions the bound knows
     * nothing about, so it gets none.
     */
    private Optional<long[]> objectiveBound(PackingRequest request) {
        if (solutionScorer.isPresent()) {
            return Optional.empty();
        }
        return ObjectiveBounds.forRequest(request.instances(), request.containers(), config.objective(), config);
    }

    private PackingResult rank(RawSolution raw, PackingRequest request, List<StartRecord> records,
            SolutionScorer scorer, Deadline deadline, Optional<long[]> objectiveBound, Map<String, Long> requestOrder) {
        List<Long> score = scorer.score(raw).components();
        PackingStatus status = status(raw);
        List<String> warnings = new ArrayList<>();
        if (config.validateResult()) {
            ValidationReport report = validate(raw, request);
            if (!report.valid()) {
                status = PackingStatus.INVALID_RESULT;
                for (ValidationIssue issue : report.issues()) {
                    warnings.add(issue.code() + ": " + issue.detail());
                }
            }
        }
        unsupportedPlacements(raw.containers(), config.minimumSupportRatio()).ifPresent(warnings::add);
        ResultFact termination = TerminationSummary.aggregate(markWinner(records, raw.solverName()),
                status == PackingStatus.INVALID_RESULT);
        if (raw.effortLimitReached() && !raw.timeLimitReached()) {
            termination = termination.withCode("effort_limit");
        }
        boolean aggregateTimedOut = Boolean.TRUE.equals(termination.attributes().get("global_deadline_reached"))
                || raw.timeLimitReached();
        AlgorithmReport report = new AlgorithmReport(config.profile().wireName(), raw.solverName(),
                deadline.elapsedMs(), config.seed(), aggregateTimedOut, raw.effortLimitReached(),
                raw.stats().candidatesEvaluated, raw.stats().placementsAttempted, raw.stats().metrics());
        Map<String, Object> optimality = statedOptimality(status, score, objectiveBound);
        // Attainment is the only route to optimal: a complete result whose score meets the bound on
        // every position is proven, and nothing else is -- an exhausted candidate set covers only
        // the points it generated.
        if (raw.unpacked().isEmpty() && optimality.containsKey("lower_bound") && !optimality.containsKey("gap_key")) {
            status = PackingStatus.OPTIMAL;
        }
        return PackingResult.of(status, raw.containers(), inRequestOrder(raw.unpacked(), requestOrder), report, score,
                warnings, termination, config.objective(), optimality);
    }

    /**
     * {@code unpacked} in the order the request listed the items, each item's instances by number.
     * Every engine reports this order, whichever search left the items out and in whichever order
     * it gave up on them; which instances are left out is the search's own. O(u log u) for u
     * unpacked instances.
     */
    private static List<UnpackedItem> inRequestOrder(List<UnpackedItem> unpacked, Map<String, Long> requestOrder) {
        return StableSorter.sortBy(unpacked, entry -> SortKey.of(requestOrder.get(entry.instance().item().id()),
                entry.instance().sequence()));
    }

    /**
     * The fields one ranked result's optimality fact states against the request's bound; none for
     * an invalid result or wherever the bound does not speak for the result.
     */
    private static Map<String, Object> statedOptimality(PackingStatus status, List<Long> score,
            Optional<long[]> objectiveBound) {
        if (objectiveBound.isEmpty() || status == PackingStatus.INVALID_RESULT) {
            return Map.of();
        }
        return ObjectiveBounds.statement(score, objectiveBound.get()).orElse(Map.of());
    }

    /**
     * The warning: the default minimum_support_ratio of 0 is kept so that no packing answer
     * changes, and a caller who never set it is told instead. The count reads the support ratio
     * every placement already reports, O(placements) with no geometry: an item on an obstacle
     * counts, a fixed placement supports like any other, and a lattice summary is always floor-up.
     */
    static Optional<String> unsupportedPlacements(List<PackedContainer> containers, double minimumSupportRatio) {
        if (minimumSupportRatio != 0) {
            return Optional.empty();
        }
        long count = 0;
        for (PackedContainer container : containers) {
            for (Placement placement : container.placements()) {
                if (placement.supportRatio() == 0 && placement.position().z() > 0) {
                    count++;
                }
            }
        }
        if (count == 0) {
            return Optional.empty();
        }
        return Optional.of("unsupported_placements: " + count + " placement(s) rest on nothing above the container "
                + "floor; set configuration.minimum_support_ratio above 0 to require support");
    }

    private static PackingStatus status(RawSolution raw) {
        if (!raw.unpacked().isEmpty()) {
            return raw.timeLimitReached() ? PackingStatus.TIME_LIMIT : PackingStatus.BEST_FOUND;
        }
        return PackingStatus.FEASIBLE;
    }

    /**
     * Validation re-derives every guarantee from per-item placements, so a compact lattice
     * container is expanded just for the check; the returned result stays compact.
     */
    private ValidationReport validate(RawSolution raw, PackingRequest request) {
        List<PackedContainer> expanded = raw.containers().stream()
                .map(container -> container.latticeSummary().isPresent()
                        ? new PackedContainer(container.container(), container.sequence(),
                                container.expandPlacements(), Optional.empty(), List.of())
                        : container)
                .toList();
        return new IndependentSolutionValidator().validate(request, expanded, config.minimumSupportRatio(),
                config.clearance(), raw.unpacked());
    }

    /** The first start record carrying the winner's id is the selected one. */
    private static List<StartRecord> markWinner(List<StartRecord> records, String solverName) {
        List<StartRecord> marked = new ArrayList<>(records.size());
        boolean winnerMarked = false;
        for (StartRecord record : records) {
            boolean selected = !winnerMarked && record.id().equals(solverName);
            winnerMarked = winnerMarked || selected;
            marked.add(record.withSelected(selected));
        }
        return marked;
    }
}
