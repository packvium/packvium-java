package com.packvium.algorithm;

import com.packvium.config.EffortBudget;
import com.packvium.config.PackingConfig;
import com.packvium.config.SolverProfile;
import com.packvium.constraint.PlacementConstraint;
import com.packvium.domain.Container;
import com.packvium.domain.ItemInstance;
import com.packvium.domain.PackedContainer;
import com.packvium.domain.Placement;
import com.packvium.domain.UnpackedItem;
import com.packvium.extension.CandidateScorer;
import com.packvium.extension.ContainerSelector;
import com.packvium.extension.DefaultCandidateScorer;
import com.packvium.extension.DefaultContainerSelector;
import com.packvium.extension.ItemOrderStrategy;
import com.packvium.objective.ObjectiveRegistry;
import com.packvium.objective.SolutionScorer;
import com.packvium.result.StartRecord;
import com.packvium.support.PythonRepr;
import com.packvium.support.SortKey;
import com.packvium.support.StableSorter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * Runs the portfolio: every solver over every distinct item order, each start on its own slice
 * of the deadline (under an effort budget, on all of what is left), sequentially and in a fixed
 * order, so the ranked answer never depends on scheduling.
 */
public final class SolverOrchestrator {
    private static final String NEIGHBORHOOD = "neighborhood:";
    /** Beam width and candidates per item for the beam refinement of a winning late-type order. */
    private static final long LATE_TYPE_REFINEMENT_WIDTH = 4;
    /**
     * The most {@code items x containers} a block start after a complete lattice may scan.
     * Every container a start opens walks the items still left, so the cost grows with items times
     * containers; past this the lattice's own answer stands rather than spending the deadline.
     */
    private static final long BLOCK_START_SCAN_LIMIT = 2_000_000;
    private static final Set<String> SOLVER_NAMES = new LinkedHashSet<>(
            List.of("grid", "extreme_points", "homogeneous_blocks", "layer", "maximal_spaces", "exact_small"));

    private final List<PlacementConstraint> customConstraints;
    private final List<ItemOrderStrategy> customOrders;
    private final List<SingleContainerSolver> customSolvers;
    private final Optional<CandidateScorer> customScorer;
    private final Optional<ContainerSelector> customSelector;
    private final CandidateScorer scorer;
    private final UnpackedReasons reasons;

    public SolverOrchestrator(List<PlacementConstraint> customConstraints, List<ItemOrderStrategy> customOrders,
            List<SingleContainerSolver> customSolvers, Optional<CandidateScorer> candidateScorer,
            Optional<ContainerSelector> containerSelector) {
        this.customConstraints = List.copyOf(customConstraints);
        this.customOrders = List.copyOf(customOrders);
        this.customSolvers = List.copyOf(customSolvers);
        this.customScorer = candidateScorer;
        this.customSelector = containerSelector;
        this.scorer = candidateScorer.orElseGet(DefaultCandidateScorer::new);
        this.reasons = new UnpackedReasons(this.customConstraints, scorer, candidateScorer.isPresent());
    }

    public PortfolioRun solvePortfolio(List<ItemInstance> items, List<Container> containers, PackingConfig config,
            Deadline deadline) {
        return solvePortfolio(items, containers, config, deadline, List.of());
    }

    /**
     * Search for placements of {@code items}.
     *
     * <p>{@code preloaded} are the containers a request's fixed placements name, each holding only
     * its fixed items, in the order they open ({@link FixedLoad}). Every start fills them first and
     * keeps them, whatever else it does.
     */
    public PortfolioRun solvePortfolio(List<ItemInstance> items, List<Container> containers, PackingConfig config,
            Deadline deadline, List<PackedContainer> preloaded) {
        List<Start> starts = starts(items, config, containers);
        Optional<EffortBudget> budget = config.effortBudget();
        Optional<Start> cutBlocks = Optional.empty();
        if (budget.isPresent() && budget.get().maxRestarts().isPresent()) {
            int kept = (int) Math.min(budget.get().maxRestarts().get(), starts.size());
            cutBlocks = starts.subList(kept, starts.size()).stream()
                    .filter(SolverOrchestrator::isAddedBlockStart).findFirst();
            starts = new ArrayList<>(starts.subList(0, kept));
        }
        PortfolioRun run = solveSequential(items, containers, config, deadline, starts, budget, preloaded, cutBlocks);
        return withoutABlockStartThatOnlyTies(run, starts, config);
    }

    /**
     * Drop the added block start's answer unless it strictly beats the profile's own. The start
     * is there to improve an answer, not to replace an equal one: on a tie the ranking falls to the
     * solver name, which would hand the result to a lattice that knows nothing of the orderings the
     * profile's own starts honour. Its start record stays. O(r) scores over the r finished starts.
     */
    private static PortfolioRun withoutABlockStartThatOnlyTies(PortfolioRun run, List<Start> starts,
            PackingConfig config) {
        Optional<Start> addedStart = starts.stream().filter(SolverOrchestrator::isAddedBlockStart).findFirst();
        if (addedStart.isEmpty()) {
            return run;
        }
        SolutionScorer scorer = ObjectiveRegistry.resolve(config.objective(), config);
        String added = addedStart.get().id();
        SortKey bestOwn = null;
        for (RawSolution solution : run.solutions()) {
            if (solution.solverName().equals(added)) {
                continue;
            }
            SortKey score = new SortKey(List.copyOf(scorer.score(solution).components()));
            if (bestOwn == null || score.compareTo(bestOwn) < 0) {
                bestOwn = score;
            }
        }
        if (bestOwn == null) {
            return run;
        }
        SortKey own = bestOwn;
        List<RawSolution> kept = run.solutions().stream().filter(solution -> !solution.solverName().equals(added)
                || new SortKey(List.copyOf(scorer.score(solution).components())).compareTo(own) < 0).toList();
        return new PortfolioRun(kept, run.starts());
    }

    /**
     * Whether a start is the block start the portfolio adds ({@code blockStart}), which carries its
     * own node bound, rather than one the profile or the caller named. O(1).
     */
    private static boolean isAddedBlockStart(Start start) {
        return start.solver() instanceof HomogeneousBlockSolver blocks && blocks.nodeLimit().isPresent();
    }

    /**
     * Whether the search ends at a complete lattice answer: where its score attains the
     * request's lower bound on every key that decides what is shipped and what it costs. Without a
     * bound nothing is proven. It also ends where the block start would scan past
     * {@link #BLOCK_START_SCAN_LIMIT}, which settles the time and not the question. The answer is
     * complete, so its instances are the request's and the bound is read from them:
     * {@link ObjectiveBounds#forRequest}'s cost, plus O(n + c) to score the answer.
     */
    private static boolean latticeSettles(RawSolution solution, List<Container> containers, PackingConfig config) {
        long placed = solution.containers().stream().mapToLong(PackedContainer::placementCount).sum();
        if (placed * solution.containers().size() > BLOCK_START_SCAN_LIMIT) {
            return true;
        }
        List<ItemInstance> instances = solution.containers().stream()
                .flatMap(container -> container.latticeSummary().isPresent() ? container.latticeItems().stream()
                        : container.placements().stream().map(Placement::instance))
                .toList();
        Optional<long[]> objectiveBound = ObjectiveBounds.forRequest(instances, containers, config.objective(), config);
        return objectiveBound.isPresent() && ObjectiveBounds.attainsDecidingKeys(config.objective(),
                ObjectiveRegistry.resolve(config.objective(), config).score(solution).components(),
                objectiveBound.get());
    }

    private PortfolioRun solveSequential(List<ItemInstance> items, List<Container> containers, PackingConfig config,
            Deadline deadline, List<Start> starts, Optional<EffortBudget> effortBudget,
            List<PackedContainer> preloaded, Optional<Start> cutBlocks) {
        List<RawSolution> results = new ArrayList<>();
        Map<String, Start> completed = new HashMap<>();
        List<StartRecord> records = new ArrayList<>();
        starts.forEach(start -> records.add(new StartRecord(start.id(), false, false, false, false, false)));
        long[] weights = sliceWeights(starts);
        long weightLeft = 0;
        for (long weight : weights) {
            weightLeft += weight;
        }
        boolean onlyBlocksLeft = false;
        for (int position = 0; position < starts.size(); position++) {
            if (deadline.expired()) {
                break;
            }
            Start start = starts.get(position);
            long weight = weights[position];
            long shareTotal = weightLeft;
            weightLeft -= weight;
            if (onlyBlocksLeft && !isAddedBlockStart(start)) {
                continue;
            }
            if (isStaged(start)) {
                Optional<Start> staged = staged(start, results, completed, config);
                if (staged.isEmpty()) {
                    continue;
                }
                start = staged.get();
            }
            SearchStats stats = new SearchStats();
            Deadline slice = startBudget(deadline, effortBudget, stats, shareTotal,
                    runsUnsliced(start) ? shareTotal : weight);
            PackingConfig startConfig = startConfig(start, config);
            ContainerPlanner.Outcome outcome = acrossContainers(start.solver(), start.order(), containers, startConfig,
                    stats, slice, preloaded);
            // At most one limit is named, and only for a start that was cut: the effort budget only
            // when a poll found it spent and the search stopped there, not when a finished start
            // used exactly its budget.
            boolean effortReached = outcome.reached() && slice.effortStopped();
            boolean wallReached = outcome.reached() && !effortReached && slice.remainingNs() <= 0;
            List<UnpackedItem> unpacked = effortReached ? relabelEffort(outcome.unpacked()) : outcome.unpacked();
            results.add(new RawSolution(start.id(), outcome.packed(), unpacked, stats, wallReached, effortReached,
                    outcome.proven()));
            completed.put(start.id(), start);
            records.set(position, new StartRecord(start.id(), true, !outcome.reached(), outcome.reached(), false,
                    false));
            // A complete lattice ends the search where it attains the request's bound, and elsewhere
            // leaves the added block start alone to run: it can fill the strip a lattice leaves, and
            // it is bounded. That holds only when the lattice arithmetic really ran
            //, and never for a custom scorer, which asks for a placement behaviour the
            // lattice cannot honour.
            if (outcome.dominantLattice() && unpacked.isEmpty() && customScorer.isEmpty()) {
                if (latticeSettles(results.get(results.size() - 1), containers, config)) {
                    break;
                }
                onlyBlocksLeft = true;
                // A restart budget cut the block start; the starts before it no longer run, so it
                // takes the last slot. A budget of one has no slot left.
                if (cutBlocks.isPresent() && starts.size() > 1) {
                    starts.set(starts.size() - 1, cutBlocks.get());
                    records.set(starts.size() - 1,
                            new StartRecord(cutBlocks.get().id(), false, false, false, false, false));
                }
            }
        }
        return finishPortfolio(items, containers, config, deadline, results, records, preloaded);
    }

    private static boolean isStaged(Start start) {
        return start.orderName().startsWith(NEIGHBORHOOD) || start.orderName().endsWith(":beam");
    }

    /**
     * A staged start resolved against what has already run, as the Python engine
     * resolves it: the best finished extreme-point start by the request's objective (ties by start
     * id), a greedy one for a neighborhood. A neighborhood re-runs that order with one item type
     * moved last ({@code :late_<type>}); the refinement re-runs it with the beam
     * ({@code :beam}). Empty when no start qualifies yet, and the start is then skipped. O(r) scores
     * and an O(r log r) sort over the r results so far, plus O(n) to reorder.
     */
    private static Optional<Start> staged(Start start, List<RawSolution> results, Map<String, Start> completed,
            PackingConfig config) {
        boolean neighborhood = start.orderName().startsWith(NEIGHBORHOOD);
        List<RawSolution> eligible = results.stream()
                .filter(result -> completed.get(result.solverName()).solver() instanceof ExtremePointSolver)
                .filter(result -> !neighborhood || result.solverName().endsWith(":greedy"))
                .toList();
        if (eligible.isEmpty()) {
            return Optional.empty();
        }
        SolutionScorer objective = ObjectiveRegistry.resolve(config.objective(), config);
        RawSolution best = StableSorter.sortBy(eligible,
                result -> SortKey.of(new SortKey(List.copyOf(objective.score(result).components())),
                        result.solverName())).get(0);
        Start base = completed.get(best.solverName());
        if (!neighborhood) {
            return Optional.of(new Start(base.solver(), base.orderName() + ":beam", base.order()));
        }
        String itemType = start.orderName().substring(NEIGHBORHOOD.length());
        List<ItemInstance> order = new ArrayList<>();
        base.order().stream().filter(item -> !item.item().id().equals(itemType)).forEach(order::add);
        base.order().stream().filter(item -> item.item().id().equals(itemType)).forEach(order::add);
        return Optional.of(new Start(base.solver(), base.orderName() + ":late_" + itemType, order));
    }

    /**
     * Whether a start runs on all the time left rather than its share of it. The block
     * solver's lattice is cheap in counted work and is often the whole answer, so the starts after
     * it share what it leaves. Under an effort budget every start already gets all that is left. O(1).
     */
    static boolean runsUnsliced(Start start) {
        return start.solver().name().equals("homogeneous_blocks");
    }

    /**
     * The deadline one start runs under.
     *
     * <p>Without an effort budget each start gets an even share of what is left, so a slow start
     * cannot starve the rest. Under one the clock is only the request's fuse: every start gets all
     * that is left, and the clock stops the search only as a whole, so the portfolio-wide deadline
     * and {@code time_limit_reached} say it did. A slice would let a start the clock cut lose
     * quietly, making a budgeted answer depend on the machine's speed.
     */
    private static Deadline startBudget(Deadline deadline, Optional<EffortBudget> effortBudget, SearchStats stats,
            long weightLeft, long weight) {
        return effortBudget.isEmpty() ? deadline.share(weight, weightLeft) : deadline.withEffort(effortBudget.get(), stats);
    }

    /**
     * Each start's weight in the time slicing. The late-type neighbourhoods are greedy re-runs of
     * one order, so together they weigh one start: with T of them, each weighs 1 and every other
     * start T. Without neighbourhoods every start weighs 1, the even share it always had.
     * Otherwise twenty item types would halve every other start's time, the first start's lattice
     * included. O(s).
     */
    static long[] sliceWeights(List<Start> starts) {
        long neighbourhoods = starts.stream().filter(start -> start.orderName().startsWith(NEIGHBORHOOD)).count();
        long[] weights = new long[starts.size()];
        for (int position = 0; position < weights.length; position++) {
            weights[position] = neighbourhoods == 0 || starts.get(position).orderName().startsWith(NEIGHBORHOOD)
                    ? 1 : neighbourhoods;
        }
        return weights;
    }

    private static List<UnpackedItem> relabelEffort(List<UnpackedItem> unpacked) {
        return unpacked.stream().map(item -> item.reason().equals("time_limit")
                ? new UnpackedItem(item.instance(), "effort_limit", item.details())
                : item).toList();
    }

    private PortfolioRun finishPortfolio(List<ItemInstance> items, List<Container> containers, PackingConfig config,
            Deadline deadline, List<RawSolution> results, List<StartRecord> records, List<PackedContainer> preloaded) {
        boolean globalDeadline = deadline.expired();
        List<StartRecord> finished = new ArrayList<>(records.stream()
                .map(record -> record.withGlobalDeadline(globalDeadline)).toList());
        List<RawSolution> solutions = new ArrayList<>(results);
        if (solutions.isEmpty()) {
            String fallbackId = "portfolio:fallback";
            List<UnpackedItem> unpacked = items.stream().map(item -> {
                UnpackedReasons.Reason reason = reasons.reason(item, containers, config, true);
                return new UnpackedItem(item, reason.code(), reason.details());
            }).toList();
            solutions.add(new RawSolution(fallbackId, preloaded, unpacked, new SearchStats(), true, false, false));
            finished.add(new StartRecord(fallbackId, true, true, false, false, globalDeadline));
        }
        return new PortfolioRun(solutions, finished);
    }

    private List<Start> starts(List<ItemInstance> items, PackingConfig config, List<Container> containers) {
        List<ItemOrders.Named> orders = ItemOrders.orders(items, config, customOrders);
        List<Start> starts = new ArrayList<>();
        for (SingleContainerSolver solver : solvers(items, config)) {
            // A lattice ignores item order, so repeating it per ordering only burns budget.
            List<ItemOrders.Named> chosen = solver.orderInsensitive() ? orders.subList(0, Math.min(1, orders.size()))
                    : orders;
            chosen.forEach(order -> starts.add(new Start(solver, order.name(), order.order())));
        }
        // Last, so a restart budget drops it first and the profile's own starts keep theirs.
        Optional<Start> added = orders.isEmpty() ? Optional.empty()
                : blockStart(items, config, containers)
                        .map(blocks -> new Start(blocks, orders.get(0).name(), orders.get(0).order()));
        if (config.containerPlanBeamWidth() <= 1 || config.profile() != SolverProfile.QUALITY) {
            added.ifPresent(starts::add);
            return starts;
        }
        // Python's staging: every start greedy first, then per item type one
        // neighborhood of the best greedy order with that type last, then one beam refinement of
        // the best order. The two staged kinds name their base only once it has run.
        List<Start> staged = new ArrayList<>();
        for (Start start : starts) {
            staged.add(start.solver().name().equals("homogeneous_blocks")
                    ? start
                    : new Start(start.solver(), start.orderName() + ":greedy", start.order()));
        }
        Optional<Start> extreme = starts.stream().filter(start -> start.solver().name().equals("extreme_points"))
                .findFirst();
        if (extreme.isEmpty()) {
            added.ifPresent(staged::add);
            return staged;
        }
        TreeSet<String> itemTypes = new TreeSet<>(SortKey::compareCodePoints);
        items.forEach(item -> itemTypes.add(item.item().id()));
        for (String itemType : itemTypes) {
            staged.add(new Start(extreme.get().solver(), NEIGHBORHOOD + itemType, extreme.get().order()));
        }
        staged.add(new Start(extreme.get().solver(), "best:beam", extreme.get().order()));
        added.ifPresent(staged::add);
        return staged;
    }

    /**
     * The block start the portfolio adds to the profile's own. Single-type
     * blocks fill a carton load in milliseconds where a per-item search spends its whole budget, so
     * the low-latency profiles run them as one more start and let the score decide -- only where
     * the lattice can express the whole request, since a start that fell back to the per-item
     * solver would repeat one already in the portfolio. Every profile adds it to a request
     * {@link GridSolver} takes: one lattice per container is not always the densest packing of a
     * type that is not a cube, and the strip it leaves can hold turned copies. O(n + c).
     */
    private Optional<HomogeneousBlockSolver> blockStart(List<ItemInstance> items, PackingConfig config,
            List<Container> containers) {
        if (!config.solvers().isEmpty() || !customSolvers.isEmpty() || !customConstraints.isEmpty()) {
            return Optional.empty();
        }
        boolean fungible = new GridSolver().supports(items);
        boolean fast = config.profile() == SolverProfile.FAST;
        if (!fast && config.profile() != SolverProfile.BALANCED && !fungible) {
            return Optional.empty();
        }
        // A lattice takes whichever type fills best; it cannot honour a caller's say over which item
        // goes first, so it stays out when the items do not all lead alike.
        if (items.stream().map(item -> ItemOrdering.lead(item, config)).distinct().count() > 1) {
            return Optional.empty();
        }
        // fast is latency-bound, and where every item is the same box the most pieces are also the
        // most volume: one enumeration, the one the objective ranks by.
        List<HomogeneousBlockSolver.Mode> modes = !fast && !fungible ? HomogeneousBlockSolver.MODES
                : List.of(config.objective().equals("maximum_volume") ? HomogeneousBlockSolver.Mode.VOLUME
                        : HomogeneousBlockSolver.Mode.COUNT);
        HomogeneousBlockSolver solver = new HomogeneousBlockSolver(List.of(), modes,
                Optional.of(HomogeneousBlockSolver.START_NODE_LIMIT));
        if (containers.isEmpty() || !containers.stream().allMatch(container -> solver.supports(container, items,
                config))) {
            return Optional.empty();
        }
        return Optional.of(solver);
    }

    /**
     * The configuration one start searches with. Greedy orderings and their late-type
     * neighbourhoods keep one candidate per item; a beam refinement of a winning neighbourhood
     * still carries {@code :late_} in its name, yet it is the one start meant to search wide, at
     * {@link #LATE_TYPE_REFINEMENT_WIDTH}.
     */
    private static PackingConfig startConfig(Start start, PackingConfig config) {
        String orderName = start.orderName();
        if (config.profile() == SolverProfile.QUALITY && isAddedBlockStart(start)) {
            // One plan, as balanced runs it by default: this start is there to be cheap.
            return config.withSearchBounds(config.maxCandidatesPerItem(), 1, 1);
        }
        boolean beam = orderName.endsWith(":beam");
        if (!beam && (orderName.endsWith(":greedy") || orderName.contains(":late_"))) {
            return config.withSearchBounds(1, 1, 1);
        }
        if (beam && orderName.contains(":late_")) {
            return config.withSearchBounds(Math.min(config.maxCandidatesPerItem(), LATE_TYPE_REFINEMENT_WIDTH),
                    Math.min(config.containerPlanBeamWidth(), LATE_TYPE_REFINEMENT_WIDTH),
                    config.containerPlanNodeLimit());
        }
        return config;
    }

    private List<SingleContainerSolver> solvers(List<ItemInstance> items, PackingConfig config) {
        List<SingleContainerSolver> base = config.solvers().isEmpty() ? defaultSolvers(items, config)
                : namedSolvers(config.solvers());
        List<SingleContainerSolver> all = new ArrayList<>(customSolvers);
        all.addAll(base);
        return all;
    }

    private List<SingleContainerSolver> namedSolvers(List<String> names) {
        List<String> unknown = names.stream().filter(name -> !SOLVER_NAMES.contains(name)).toList();
        if (!unknown.isEmpty()) {
            // Python's text, the one every engine prints: both lists as its repr, the known names sorted.
            List<String> known = new ArrayList<>(SOLVER_NAMES);
            known.sort(SortKey::compareCodePoints);
            throw new UnknownSolverException("unknown solver name(s) " + PythonRepr.strings(unknown)
                    + "; expected one of " + PythonRepr.strings(known));
        }
        return names.stream().map(this::solver).toList();
    }

    private SingleContainerSolver solver(String name) {
        return switch (name) {
            case "grid" -> new GridSolver();
            case "extreme_points" -> new ExtremePointSolver(customConstraints, scorer);
            case "homogeneous_blocks" -> new HomogeneousBlockSolver(customConstraints);
            case "layer" -> new LayerSolver(customConstraints, scorer);
            case "maximal_spaces" -> new MaximalSpaceSolver(customConstraints, scorer);
            case "exact_small" -> new ExactSmallSolver(customConstraints, scorer);
            default -> throw new UnknownSolverException("unknown solver name(s) " + name);
        };
    }

    private List<SingleContainerSolver> defaultSolvers(List<ItemInstance> items, PackingConfig config) {
        GridSolver grid = new GridSolver();
        if (grid.supports(items) && customConstraints.isEmpty()) {
            return config.profile() == SolverProfile.FAST ? List.of(grid)
                    : List.of(grid, new ExtremePointSolver(List.of(), scorer));
        }
        if (config.profile() == SolverProfile.FAST) {
            return List.of(new LayerSolver(customConstraints, scorer));
        }
        if (config.profile() == SolverProfile.EXACT_SMALL && items.size() <= config.exactItemLimit()) {
            return List.of(new ExactSmallSolver(customConstraints, scorer),
                    new ExtremePointSolver(customConstraints, scorer));
        }
        if (config.profile() == SolverProfile.QUALITY) {
            List<SingleContainerSolver> quality = new ArrayList<>();
            if (items.size() <= config.exactItemLimit()) {
                quality.add(new ExactSmallSolver(customConstraints, scorer));
            }
            quality.addAll(List.of(new HomogeneousBlockSolver(customConstraints),
                    new ExtremePointSolver(customConstraints, scorer), new MaximalSpaceSolver(customConstraints, scorer),
                    new LayerSolver(customConstraints, scorer)));
            return quality;
        }
        return List.of(new ExtremePointSolver(customConstraints, scorer), new LayerSolver(customConstraints, scorer));
    }

    private ContainerPlanner.Outcome acrossContainers(SingleContainerSolver solver, List<ItemInstance> items,
            List<Container> containers, PackingConfig config, SearchStats stats, Deadline deadline,
            List<PackedContainer> preloaded) {
        boolean beam = config.containerPlanBeamWidth() > 1
                && customSelector.map(selector -> selector instanceof DefaultContainerSelector).orElse(true);
        ContainerPlanner planner = new ContainerPlanner(customSelector.orElseGet(DefaultContainerSelector::new),
                reasons);
        ContainerPlanner.Opened opened = ContainerPlanner.openPreloaded(solver, preloaded, items, containers, config,
                stats, deadline);
        return beam
                ? planner.plans(solver, items, containers, config, stats, deadline, opened)
                : planner.greedy(solver, items, containers, config, stats, deadline, opened);
    }
}
