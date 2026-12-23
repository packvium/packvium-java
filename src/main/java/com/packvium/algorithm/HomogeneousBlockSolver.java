package com.packvium.algorithm;

import com.packvium.config.PackingConfig;
import com.packvium.config.SolverProfile;
import com.packvium.constraint.PlacementConstraint;
import com.packvium.domain.AxisAlignedBox;
import com.packvium.domain.Container;
import com.packvium.domain.Dimensions;
import com.packvium.domain.Item;
import com.packvium.domain.ItemInstance;
import com.packvium.domain.OrientedDimensions;
import com.packvium.domain.Placement;
import com.packvium.domain.Point;
import com.packvium.domain.Rotation;
import com.packvium.domain.ShapeType;
import com.packvium.extension.DefaultCandidateScorer;
import com.packvium.support.ExactInteger;
import com.packvium.support.SortKey;
import com.packvium.unit.Weight;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * Deterministic solid single-type block search for unrestricted carton loading.
 *
 * <p>Candidate enumeration is O(B*S*T*R*X*Y) time and O(S+n) space: B committed blocks, S the
 * capped maximal-space count, T declared item types, R unique rotations, X/Y the block grid
 * extents. Both the deadline and the node limit bound the product explicitly. One
 * (space, type, rotation) group's X*Y nodes are summarised once and memoised by their four
 * integers, so a later round or the second mode that meets the same group costs O(1).
 */
public final class HomogeneousBlockSolver implements SingleContainerSolver {
    /** Both enumerations, the order {@code quality} and {@code balanced} run them in. */
    public static final List<Mode> MODES = List.of(Mode.COUNT, Mode.VOLUME);
    private static final BigInteger PPM = BigInteger.valueOf(1_000_000);
    /** Distinct group shapes one block solve remembers; the memo only saves arithmetic. */
    private static final int LATTICE_MEMO_LIMIT = 4096;
    /** Leading blocks the {@code quality} lookahead completes in each round. */
    public static final int LOOKAHEAD_WIDTH = 4;
    /** The lookahead's lattice-node budget per mode, as a multiple of the node limit. */
    public static final long LOOKAHEAD_NODE_FACTOR = 64;
    /**
     * Lattice nodes one mode may enumerate under every profile but {@code quality} -- the bound
     * {@code quality} gives the same solver through {@code containerPlanNodeLimit}.
     */
    public static final long START_NODE_LIMIT = 100_000;

    private final List<PlacementConstraint> constraints;
    private final List<Mode> modes;
    private final Optional<Long> nodeLimit;

    public HomogeneousBlockSolver(List<PlacementConstraint> constraints) {
        this(constraints, MODES, Optional.empty());
    }

    /**
     * Every profile but {@code quality} leaves {@code containerPlanNodeLimit} at one, which would
     * stop the lattice enumeration before its first block, so under them the solver carries its
     * own bound ({@link #START_NODE_LIMIT}); the added block start passes it as
     * {@code nodeLimit}.
     */
    public HomogeneousBlockSolver(List<PlacementConstraint> constraints, List<Mode> modes, Optional<Long> nodeLimit) {
        this.constraints = List.copyOf(constraints);
        this.modes = List.copyOf(modes);
        this.nodeLimit = nodeLimit;
    }

    /** The bound of the added block start, when this is one. */
    Optional<Long> nodeLimit() {
        return nodeLimit;
    }

    @Override
    public String name() {
        return "homogeneous_blocks";
    }

    @Override
    public boolean orderInsensitive() {
        return true;
    }

    @Override
    public SingleContainerSolution packOne(Container container, long sequence, List<ItemInstance> items,
            PackingConfig config, SearchStats stats, Deadline deadline) {
        if (!supports(container, items, config)) {
            return new ExtremePointSolver(constraints, new DefaultCandidateScorer())
                    .packOne(container, sequence, items, config, stats, deadline);
        }
        long limit = nodeLimit(config);
        boolean byVolume = config.objective().equals("maximum_volume");
        Map<Group, Lattice> lattices = new HashMap<>();
        SingleContainerSolution best = null;
        for (Mode mode : modes) {
            if (deadline.expired()) {
                break;
            }
            SingleContainerSolution solution = packMode(container, sequence, items, config, stats, deadline, mode,
                    limit, lattices);
            if (config.profile() == SolverProfile.QUALITY && !deadline.expired()) {
                solution = lookahead(container, sequence, items, config, stats, deadline, mode,
                        limit * LOOKAHEAD_NODE_FACTOR, lattices, solution);
            }
            if (best == null || solutionKey(solution, byVolume).compareTo(solutionKey(best, byVolume)) < 0) {
                best = solution;
            }
        }
        // Only the deadline or the effort budget marks the answer as stopped by a limit: the node
        // limit is a search bound, and the answer it leaves is the search's own.
        if (best == null) {
            return new SingleContainerSolution(new ContainerState(container, sequence), items, false,
                    deadline.stopped(), false);
        }
        return new SingleContainerSolution(best.state(), best.unpacked(), false, deadline.stopped(), false);
    }

    /**
     * Lattice nodes one mode may enumerate: the start's own bound, {@code quality}'s
     * {@code containerPlanNodeLimit}, or {@link #START_NODE_LIMIT} under any other profile.
     */
    private long nodeLimit(PackingConfig config) {
        if (nodeLimit.isPresent()) {
            return nodeLimit.get();
        }
        return config.profile() == SolverProfile.QUALITY ? config.containerPlanNodeLimit() : START_NODE_LIMIT;
    }

    boolean supports(Container container, List<ItemInstance> items, PackingConfig config) {
        // A block set on a smaller one overhangs it, so a request that asks for support is left
        // to the per-item search.
        if (config.minimumSupportRatio() > 0) {
            return false;
        }
        if (!constraints.isEmpty() || !container.obstacles().isEmpty() || !container.preloaded().isEmpty()
                || container.axles().isPresent()
                || !container.tagLimits().isEmpty() || container.maxStackDensity().isPresent()
                || container.voidFillReserveRatio() > 0 || container.isFlatBag() || container.deck().isPresent()) {
            return false;
        }
        // A quantity's instances share one immutable Item, so each is asked once.
        Set<Item> distinct = Collections.newSetFromMap(new IdentityHashMap<>());
        items.forEach(instance -> distinct.add(instance.item()));
        return distinct.stream().allMatch(HomogeneousBlockSolver::unrestricted);
    }

    private static boolean unrestricted(Item item) {
        // Block-on-block contacts would need a second implementation of the stacking-group rule;
        // the general solver already walks every edge.
        return item.shapeType() == ShapeType.RIGID_CUBOID && item.group().isEmpty() && item.tags().isEmpty() && item.incompatibleTags().isEmpty()
                && item.eligibleContainerTags().isEmpty() && item.stackable() && !item.mustBeOnFloor()
                && item.maxTopLoad().isEmpty() && item.maxStackedItems().isEmpty() && item.minimumSupportRatio() == 0.0
                && item.groundContactRule().map("free"::equals).orElse(true) && item.nestingHeight().isEmpty()
                && item.stopIndex().isEmpty() && item.acceptsStackingGroups().isEmpty();
    }

    private static SortKey solutionKey(SingleContainerSolution solution, boolean byVolume) {
        ContainerState state = solution.state();
        if (byVolume) {
            return SortKey.of(state.usedVolume.negate(), (long) solution.unpacked().size(), state.maxZ,
                    signature(state));
        }
        return SortKey.of((long) solution.unpacked().size(), state.usedVolume.negate(), state.maxZ,
                signature(state));
    }

    /**
     * Each placement's instance id and envelope origin, in placement order, compared element by
     * element: ids by code point, coordinates by value. Two lookahead completions often tie on
     * every field before it, so it decides between them. O(P).
     */
    private static SortKey signature(ContainerState state) {
        List<Object> placements = new ArrayList<>(state.placements.size());
        for (Placement placement : state.placements) {
            Point origin = placement.envelopeOrigin();
            placements.add(SortKey.of(placement.instance().id(), origin.x(), origin.y(), origin.z()));
        }
        return new SortKey(placements);
    }

    private static SingleContainerSolution packMode(Container container, long sequence, List<ItemInstance> items,
            PackingConfig config, SearchStats stats, Deadline deadline, Mode mode, long limit,
            Map<Group, Lattice> lattices) {
        Map<String, List<ItemInstance>> remaining = byType(items);
        Completion completion = complete(container, new ContainerState(container, sequence),
                List.of(new Space(Point.ORIGIN, container.innerDimensions())), remaining, forms(remaining, config),
                config, stats, deadline, mode, limit, lattices, new long[] {0});
        SingleContainerSolution solution = completion.solution();
        return new SingleContainerSolution(solution.state(), solution.unpacked(), false,
                completion.reached() || deadline.stopped(), false);
    }

    /** The items by type, keyed by item id in byte order, as the reference engine's ksort(SORT_STRING) does. */
    private static Map<String, List<ItemInstance>> byType(List<ItemInstance> items) {
        Map<String, List<ItemInstance>> remaining = new TreeMap<>(SortKey::compareCodePoints);
        for (ItemInstance instance : items) {
            remaining.computeIfAbsent(instance.item().id(), key -> new ArrayList<>()).add(instance);
        }
        return remaining;
    }

    private static Map<String, List<Form>> forms(Map<String, List<ItemInstance>> remaining, PackingConfig config) {
        Map<String, List<Form>> forms = new HashMap<>();
        remaining.forEach((itemId, available) -> forms.put(itemId, forms(available.get(0), config)));
        return forms;
    }

    /**
     * Commit each round's leading block until nothing more fits; mutates {@code state} and
     * {@code remaining}. The solution's limit flag is whether a limit stopped it; a stopped round
     * commits nothing, and a block the effort budget cuts commits only the members it had room for.
     */
    private static Completion complete(Container container, ContainerState state, List<Space> spaces,
            Map<String, List<ItemInstance>> remaining, Map<String, List<Form>> forms, PackingConfig config,
            SearchStats stats, Deadline deadline, Mode mode, long limit, Map<Group, Lattice> lattices, long[] nodes) {
        boolean reached = false;
        List<Space> free = spaces;
        while (!free.isEmpty() && anyRemaining(remaining)) {
            List<Block> leading;
            try {
                leading = leadingBlocks(container, state, free, remaining, forms, stats, deadline, mode, limit,
                        lattices, nodes, 1);
            } catch (SearchCut cut) {
                reached = true;
                break;
            }
            if (leading.isEmpty()) {
                break;
            }
            free = commitBlock(state, free, remaining, leading.get(0), config, stats, deadline);
            if (free == null) {
                reached = true;
                break;
            }
        }
        List<ItemInstance> unpacked = new ArrayList<>();
        remaining.values().forEach(unpacked::addAll);
        return new Completion(new SingleContainerSolution(state, unpacked, false, reached, false), reached);
    }

    /**
     * {@code greedy}, or a better answer from completing each round's leading blocks.
     *
     * <p>Each round ranks its {@value #LOOKAHEAD_WIDTH} leading blocks, completes each one greedily on
     * a copy, and commits the block whose completion ranks best. The greedy answer is the first
     * completion, so the result is never worse than it. The round's first block is the greedy
     * choice after the block committed last, so its completion is the one already known -- unless
     * the greedy pass was stopped by a limit, when the first round completes it under the
     * lookahead's larger budget. All of it is counted against {@code limit}, its own lattice-node
     * budget; when that runs out the best completion so far stands, and only the deadline or the
     * effort budget marks the answer as stopped. Each round costs at most {@value #LOOKAHEAD_WIDTH}
     * greedy completions, O(W*B) rounds of the greedy enumeration for W leaders and B blocks, all
     * inside the node budget.
     */
    private static SingleContainerSolution lookahead(Container container, long sequence, List<ItemInstance> items,
            PackingConfig config, SearchStats stats, Deadline deadline, Mode mode, long limit,
            Map<Group, Lattice> lattices, SingleContainerSolution greedy) {
        boolean byVolume = config.objective().equals("maximum_volume");
        ContainerState state = new ContainerState(container, sequence);
        List<Space> spaces = List.of(new Space(Point.ORIGIN, container.innerDimensions()));
        Map<String, List<ItemInstance>> remaining = byType(items);
        Map<String, List<Form>> forms = forms(remaining, config);
        SingleContainerSolution best = greedy;
        SortKey bestKey = solutionKey(greedy, byVolume);
        SingleContainerSolution known = greedy.timeLimitReached() ? null : greedy;
        long[] nodes = {0};
        while (!spaces.isEmpty() && anyRemaining(remaining)) {
            List<Block> leading;
            try {
                leading = leadingBlocks(container, state, spaces, remaining, forms, stats, deadline, mode, limit,
                        lattices, nodes, LOOKAHEAD_WIDTH);
            } catch (SearchCut cut) {
                break;
            }
            if (leading.isEmpty()) {
                break;
            }
            Choice chosen = known == null ? null : new Choice(solutionKey(known, byVolume), known, leading.get(0));
            boolean reached = false;
            for (Block block : known == null ? leading : leading.subList(1, leading.size())) {
                ContainerState trialState = state.copy();
                Map<String, List<ItemInstance>> trialRemaining = copyOf(remaining);
                List<Space> trialSpaces = commitBlock(trialState, spaces, trialRemaining, block, config, stats,
                        deadline);
                if (trialSpaces == null) {
                    reached = true;
                    break;
                }
                Completion trial = complete(container, trialState, trialSpaces, trialRemaining, forms, config,
                        stats, deadline, mode, limit, lattices, nodes);
                if (trial.reached()) {
                    reached = true;
                    break;
                }
                SortKey trialKey = solutionKey(trial.solution(), byVolume);
                if (chosen == null || trialKey.compareTo(chosen.key()) < 0) {
                    chosen = new Choice(trialKey, trial.solution(), block);
                }
            }
            if (reached || chosen == null) {
                break;
            }
            known = chosen.solution();
            if (chosen.key().compareTo(bestKey) < 0) {
                best = known;
                bestKey = chosen.key();
            }
            spaces = commitBlock(state, spaces, remaining, chosen.block(), config, stats, deadline);
            if (spaces == null) {
                break;
            }
        }
        return new SingleContainerSolution(best.state(), best.unpacked(), false,
                best.timeLimitReached() || deadline.stopped(), false);
    }

    private static boolean anyRemaining(Map<String, List<ItemInstance>> remaining) {
        return remaining.values().stream().anyMatch(list -> !list.isEmpty());
    }

    private static Map<String, List<ItemInstance>> copyOf(Map<String, List<ItemInstance>> remaining) {
        Map<String, List<ItemInstance>> copy = new TreeMap<>(SortKey::compareCodePoints);
        remaining.forEach((itemId, available) -> copy.put(itemId, new ArrayList<>(available)));
        return copy;
    }

    /**
     * Place the members of {@code block}, bottom layer first, and return the spaces left, or null
     * when the effort budget stopped the block.
     *
     * <p>Each member is one counted candidate and placement. When the budget has room for fewer
     * than the whole block, the members it has room for are placed, the budget records the stop,
     * and the search ends here: a counter never passes its limit. O(members + spaces).
     */
    private static List<Space> commitBlock(ContainerState state, List<Space> spaces,
            Map<String, List<ItemInstance>> remaining, Block block, PackingConfig config, SearchStats stats,
            Deadline deadline) {
        long[] ceilings = deadline.placementCeilings(stats);
        int members = (int) Math.max(0, Math.min(block.count(), Math.min(ceilings[0] - stats.placementsAttempted,
                ceilings[1] - stats.candidatesEvaluated)));
        List<ItemInstance> available = remaining.get(block.itemId());
        List<ItemInstance> chosen = new ArrayList<>(available.subList(0, members));
        remaining.put(block.itemId(), new ArrayList<>(available.subList(members, available.size())));
        commit(state, block, chosen, config, stats);
        if (members < block.count()) {
            deadline.effortStops();
            return null;
        }
        Dimensions blockDimensions = Dimensions.ofTicks(block.nx() * block.envelope().length().ticks(),
                block.ny() * block.envelope().width().ticks(), block.nz() * block.envelope().height().ticks());
        return MaximalSpaceSolver.subtractAll(spaces,
                List.of(new AxisAlignedBox(block.space().origin(), blockDimensions)), Optional.of(stats));
    }

    /** Each unique rotation of a type with its envelope and physical volume. */
    private static List<Form> forms(ItemInstance prototype, PackingConfig config) {
        List<Form> forms = new ArrayList<>();
        for (OrientedDimensions oriented : prototype.dimensions().uniqueRotations(prototype.item().allowedRotations())) {
            Dimensions physical = oriented.dimensions();
            Dimensions envelope = config.clearance().ticks() != 0 ? physical.expand(config.clearance()) : physical;
            forms.add(new Form(oriented.rotation(), physical, envelope, physical.volume()));
        }
        return forms;
    }

    /** How many of a type one block may still take: stock, item limit and payload. */
    private static long capacity(Container container, ContainerState state, List<ItemInstance> available) {
        long capacity = available.size();
        if (container.maxItems().isPresent()) {
            capacity = Math.min(capacity, container.maxItems().get() - state.placementCount());
        }
        long weight = available.get(0).weight().ticks();
        if (container.maxPayload().isPresent() && weight > 0) {
            capacity = Math.min(capacity, (container.maxPayload().get().ticks() - state.payloadTicks) / weight);
        }
        return capacity;
    }

    /**
     * One round's {@code leaders} leading blocks, best first. A group's nodes are counted at once,
     * and the stop the per-node loop made is reproduced: its first node polls the deadline, and a
     * counted limit falling inside the group is charged exactly the nodes that loop expanded before
     * stopping. A stop discards the round ({@link SearchCut}). Keeping the leaders sorted costs
     * O(W) per kept block for W leaders.
     */
    private static List<Block> leadingBlocks(Container container, ContainerState state, List<Space> spaces,
            Map<String, List<ItemInstance>> remaining, Map<String, List<Form>> forms, SearchStats stats,
            Deadline deadline, Mode mode, long limit, Map<Group, Lattice> lattices, long[] nodes, int leaders) {
        Optional<Long> ceiling = deadline.searchNodeCeiling(stats);
        // Capacity reads only the committed state, so it is fixed for the whole round.
        List<Map.Entry<String, Long>> types = new ArrayList<>();
        for (Map.Entry<String, List<ItemInstance>> entry : remaining.entrySet()) {
            if (entry.getValue().isEmpty()) {
                continue;
            }
            long capacity = capacity(container, state, entry.getValue());
            if (capacity > 0) {
                types.add(Map.entry(entry.getKey(), capacity));
            }
        }
        List<Block> leading = new ArrayList<>(leaders + 1);
        for (Space space : spaces) {
            Dimensions room = space.dimensions();
            for (Map.Entry<String, Long> type : types) {
                long capacity = type.getValue();
                for (Form form : forms.get(type.getKey())) {
                    long columns = Math.min(room.length().ticks() / form.envelope().length().ticks(), capacity);
                    long rows = room.width().ticks() / form.envelope().width().ticks();
                    if (columns == 0 || rows == 0) {
                        continue;
                    }
                    if (nodes[0] >= limit || deadline.expired()) {
                        throw new SearchCut();
                    }
                    Group group = new Group(columns, rows, room.height().ticks() / form.envelope().height().ticks(),
                            capacity);
                    Lattice lattice = lattices.get(group);
                    if (lattice == null) {
                        lattice = Lattice.of(group);
                        if (lattices.size() < LATTICE_MEMO_LIMIT) {
                            lattices.put(group, lattice);
                        }
                    }
                    long budget = limit - nodes[0];
                    if (ceiling.isPresent()) {
                        budget = Math.min(budget, ceiling.get() - stats.searchNodesExpanded);
                    }
                    if (lattice.nodes() > budget) {
                        stats.searchNodesExpanded += budget;
                        nodes[0] += budget;
                        deadline.effortStops();
                        throw new SearchCut();
                    }
                    nodes[0] += lattice.nodes();
                    stats.searchNodesExpanded += lattice.nodes();
                    if (lattice.count() == 0) {
                        continue;
                    }
                    BigInteger lead = mode == Mode.COUNT ? BigInteger.valueOf(-lattice.count())
                            : BigInteger.valueOf(lattice.count()).multiply(form.volume()).negate();
                    // The key's first field is -count or -used volume; a group that loses on it to
                    // the last kept block loses on the key, so its key is never built.
                    boolean full = leading.size() == leaders;
                    if (full && lead.compareTo(leading.get(leaders - 1).lead()) > 0) {
                        continue;
                    }
                    Block block = block(mode, space, type.getKey(), form, lattice);
                    if (full && block.score().compareTo(leading.get(leaders - 1).score()) >= 0) {
                        continue;
                    }
                    insertRanked(leading, block, leaders);
                }
            }
        }
        return leading;
    }

    /** Inserts {@code block} by its key, after any equal key, and keeps the first {@code leaders}. */
    private static void insertRanked(List<Block> leading, Block block, int leaders) {
        int position = leading.size();
        while (position > 0 && block.score().compareTo(leading.get(position - 1).score()) < 0) {
            position--;
        }
        leading.add(position, block);
        if (leading.size() > leaders) {
            leading.remove(leaders);
        }
    }

    /** A group's winning block with the key the mode ranks it by, smaller first. */
    private static Block block(Mode mode, Space space, String itemId, Form form, Lattice lattice) {
        long count = lattice.count();
        BigInteger usedVolume = BigInteger.valueOf(count).multiply(form.volume());
        long spaceFill = usedVolume.multiply(PPM).divide(space.dimensions().volume()).longValueExact();
        List<Object> key = new ArrayList<>();
        if (mode == Mode.COUNT) {
            key.addAll(List.of(BigInteger.valueOf(-count), -spaceFill, usedVolume.negate()));
        } else {
            key.addAll(List.of(usedVolume.negate(), -spaceFill, -count));
        }
        key.addAll(List.of(space.origin().z(), space.origin().y(), space.origin().x(), itemId,
                form.rotation().code(), lattice.nx(), lattice.ny(), lattice.nz()));
        return new Block(space, itemId, form.rotation(), form.physical(), form.envelope(), lattice.nx(), lattice.ny(),
                lattice.nz(), count, (BigInteger) key.get(0), new SortKey(key));
    }

    /**
     * The block's first {@code chosen.size()} members, x fastest, then y, then z: a layer is filled
     * before the one above it, so a member above the bottom layer rests on the member beneath it.
     * The boxes whose top is the block's base plane and that reach under its footprint are found
     * once, in O(P), so each bottom-layer member sums its support over those S boxes alone:
     * O(P + members x S), where asking the whole scene per member was O(members x P).
     */
    private static void commit(ContainerState state, Block block, List<ItemInstance> chosen, PackingConfig config,
            SearchStats stats) {
        long clearance = config.clearance().ticks();
        Point origin = block.space().origin();
        Dimensions envelope = block.envelope();
        long dx = envelope.length().ticks();
        long dy = envelope.width().ticks();
        long dz = envelope.height().ticks();
        List<AxisAlignedBox> supporters = origin.z() > 0 && !chosen.isEmpty()
                ? baseSupporters(state, new AxisAlignedBox(origin,
                        Dimensions.ofTicks(block.nx() * dx, block.ny() * dy, dz)))
                : List.of();
        long perLayer = block.nx() * block.ny();
        for (int index = 0; index < chosen.size(); index++) {
            long x = index % block.nx();
            long y = index / block.nx() % block.ny();
            long z = index / perLayer;
            Point point = new Point(origin.x() + x * dx, origin.y() + y * dy, origin.z() + z * dz);
            Point position = new Point(point.x() + clearance, point.y() + clearance, point.z() + clearance);
            ItemInstance member = chosen.get(index);
            // Above its bottom layer a member rests on an identical footprint; the bottom layer
            // rests on whatever is there.
            double support = z == 0 && origin.z() > 0
                    ? memberSupport(supporters, new AxisAlignedBox(point, envelope))
                    : 1.0;
            state.addDirect(new Placement(member, position, block.rotation(), block.physical(),
                    point, envelope, support, Weight.ZERO));
            stats.candidatesEvaluated++;
            stats.placementsAttempted++;
        }
    }

    /** The placed envelopes whose top is {@code footprint}'s base plane and that reach under it. O(P). */
    private static List<AxisAlignedBox> baseSupporters(ContainerState state, AxisAlignedBox footprint) {
        List<AxisAlignedBox> supporters = new ArrayList<>();
        for (Placement existing : state.placements) {
            AxisAlignedBox other = existing.envelopeBox();
            if (other.z2() == footprint.origin().z() && other.overlapsXY(footprint)) {
                supporters.add(other);
            }
        }
        return supporters;
    }

    /** The share of a bottom-layer member's base resting on {@code supporters}, exactly rounded. O(S). */
    private static double memberSupport(List<AxisAlignedBox> supporters, AxisAlignedBox member) {
        long narrow = 0;
        BigInteger wide = null;
        for (AxisAlignedBox other : supporters) {
            if (!other.overlapsXY(member)) {
                continue;
            }
            BigInteger large = other.wideOverlapAreaXY(member);
            long area = large == null ? other.overlapAreaXY(member) : 0;
            if (wide == null && large == null && narrow <= Long.MAX_VALUE - area) {
                narrow += area;
            } else {
                wide = (wide == null ? BigInteger.valueOf(narrow) : wide).add(large != null ? large : BigInteger.valueOf(area));
            }
        }
        Dimensions base = member.dimensions();
        if (wide == null && base.baseAreaFitsLong()) {
            return ExactInteger.quotient(narrow, base.baseAreaTicks());
        }
        return ExactInteger.quotient(wide == null ? BigInteger.valueOf(narrow) : wide, base.baseArea());
    }

    /** Which lead a round ranks blocks by: the most pieces, or the most volume. */
    public enum Mode {
        COUNT,
        VOLUME
    }

    private record Form(Rotation rotation, Dimensions physical, Dimensions envelope, BigInteger volume) {
    }

    /** A group's shape: block columns (capacity folded in), rows, layers and capacity. */
    private record Group(long columns, long rows, long layers, long capacity) {
    }

    /**
     * One group's (nx, ny) enumeration, summarised: how many nodes it has (counted whether or not
     * nz is positive) and its first largest count in (nx, ny) order. Within a group every key field
     * but the lead is equal, and the lead improves strictly with the count, so this is the only
     * node that can win. O(columns * rows) time, O(1) space.
     */
    private record Lattice(long nodes, long count, long nx, long ny, long nz) {
        static Lattice of(Group group) {
            long nodes = 0;
            long count = 0;
            long bestNx = 0;
            long bestNy = 0;
            long bestNz = 0;
            for (long nx = 1; nx <= group.columns(); nx++) {
                long maximumNy = Math.min(group.rows(), group.capacity() / nx);
                nodes += maximumNy;
                for (long ny = 1; ny <= maximumNy; ny++) {
                    long nz = Math.min(group.layers(), group.capacity() / (nx * ny));
                    if (nz > 0 && nx * ny * nz > count) {
                        count = nx * ny * nz;
                        bestNx = nx;
                        bestNy = ny;
                        bestNz = nz;
                    }
                }
            }
            return new Lattice(nodes, count, bestNx, bestNy, bestNz);
        }
    }

    private record Block(Space space, String itemId, Rotation rotation, Dimensions physical, Dimensions envelope,
            long nx, long ny, long nz, long count, BigInteger lead, SortKey score) {
    }

    /** A greedy completion and whether a limit stopped it. */
    private record Completion(SingleContainerSolution solution, boolean reached) {
    }

    /** The block a lookahead round commits, with the completion that ranked it. */
    private record Choice(SortKey key, SingleContainerSolution solution, Block block) {
    }

    /** The node limit or the deadline cut the enumeration; the incumbent of this round is dropped. */
    private static final class SearchCut extends RuntimeException {
        private static final long serialVersionUID = 1L;

        SearchCut() {
            super(null, null, false, false);
        }
    }
}
