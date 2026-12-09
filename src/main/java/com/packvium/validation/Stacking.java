package com.packvium.validation;

import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * What rests on what, and everything that follows from it: support, top load, stacking limits,
 * load propagation, crush, stack density and route unloading order. Entries are a container's
 * placements by item id, in the reference's dict order; edges refer to them by position.
 */
final class Stacking {
    /** One square metre in length ticks squared. */
    static final BigInteger SQUARE_METRE_TICKS = BigInteger.valueOf(256_000_000_000_000L);
    private static final BigInteger PRESSURE_NUMERATOR = BigInteger.valueOf(980_665).multiply(SQUARE_METRE_TICKS);
    private static final BigInteger PRESSURE_DENOMINATOR = Units.TICKS_PER_KG.multiply(BigInteger.valueOf(100_000_000));
    private static final BigInteger MILLION = BigInteger.valueOf(1_000_000);

    private Stacking() {
    }

    /** One direct support edge: the lower entry's position and the contact area. */
    record Edge(int lower, BigInteger area) {
    }

    /** The supporters of each entry, and the entries directly above each. */
    record Graph(List<List<Edge>> supporters, List<Set<Integer>> directAbove) {
    }

    /**
     * Exact direct-support edges. Ordinary face contacts keep placement order; nested instances of
     * one column are linked only to their adjacent predecessor, which replaces any shadowed face
     * contact from the same column. O(n log n + q + e) for q same-plane candidates and e edges.
     */
    static Graph supportGraph(List<Entry> entries) {
        Map<BigInteger, List<Integer>> byTop = new HashMap<>();
        for (int index = 0; index < entries.size(); index++) {
            byTop.computeIfAbsent(entries.get(index).envelope().z2, key -> new ArrayList<>()).add(index);
        }
        List<List<Edge>> supporters = new ArrayList<>();
        for (int upper = 0; upper < entries.size(); upper++) {
            List<Edge> edges = new ArrayList<>();
            Cuboid envelope = entries.get(upper).envelope();
            for (int lower : byTop.getOrDefault(envelope.z, List.of())) {
                if (lower == upper) {
                    continue;
                }
                BigInteger area = entries.get(lower).envelope().overlapAreaXy(envelope);
                if (area.signum() > 0) {
                    edges.add(new Edge(lower, area));
                }
            }
            supporters.add(edges);
        }
        Map<Integer, List<Object>> groupKeys = new HashMap<>();
        Map<List<Object>, List<Integer>> groups = new LinkedHashMap<>();
        for (int index = 0; index < entries.size(); index++) {
            Entry entry = entries.get(index);
            if (entry.spec() == null || entry.spec().nestingHeight() == null) {
                continue;
            }
            Cuboid envelope = entry.envelope();
            List<Object> key = List.of(Json.hashKey(Json.at(entry.placement(), "item_type")), envelope.x, envelope.y,
                    envelope.x2, envelope.y2, entry.spec().nestingHeight());
            groupKeys.put(index, key);
            groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(index);
        }
        Map<Integer, Integer> predecessors = new LinkedHashMap<>();
        for (List<Integer> group : groups.values()) {
            List<Integer> ordered = new ArrayList<>(group);
            ordered.sort((a, b) -> {
                int order = entries.get(a).envelope().z.compareTo(entries.get(b).envelope().z);
                return order != 0 ? order : Integer.compare(a, b);
            });
            for (int position = 0; position + 1 < ordered.size(); position++) {
                int lower = ordered.get(position);
                int upper = ordered.get(position + 1);
                BigInteger nesting = entries.get(lower).spec().nestingHeight();
                if (entries.get(lower).envelope().z2.subtract(entries.get(upper).envelope().z).equals(nesting)) {
                    predecessors.put(upper, lower);
                }
            }
        }
        for (Map.Entry<Integer, Integer> link : predecessors.entrySet()) {
            int upper = link.getKey();
            int lower = link.getValue();
            List<Object> key = groupKeys.get(upper);
            List<Edge> edges = new ArrayList<>();
            for (Edge edge : supporters.get(upper)) {
                if (!key.equals(groupKeys.get(edge.lower()))) {
                    edges.add(edge);
                }
            }
            int position = edges.size();
            for (int at = 0; at < edges.size(); at++) {
                if (edges.get(at).lower() > lower) {
                    position = at;
                    break;
                }
            }
            edges.add(position, new Edge(lower, entries.get(upper).envelope().baseArea));
            supporters.set(upper, edges);
        }
        List<Set<Integer>> directAbove = new ArrayList<>();
        for (int index = 0; index < entries.size(); index++) {
            directAbove.add(new LinkedHashSet<>());
        }
        for (int upper = 0; upper < supporters.size(); upper++) {
            for (Edge edge : supporters.get(upper)) {
                directAbove.get(edge.lower()).add(upper);
            }
        }
        return new Graph(supporters, directAbove);
    }

    static void checkSupportAndLoad(List<Entry> entries, Graph graph, Ratio globalSupport, List<ResultIssue> issues) {
        for (int index = 0; index < entries.size(); index++) {
            Entry entry = entries.get(index);
            ItemSpec spec = entry.spec();
            if (spec == null || entry.envelope().z.signum() == 0) {
                continue;
            }
            String itemId = PyFormat.str(entry.id());
            List<Edge> supporting = graph.supporters().get(index);
            Ratio required = globalSupport.compareTo(spec.minimumSupportRatio()) < 0 ? spec.minimumSupportRatio()
                    : globalSupport;
            checkGroundContact(itemId, entry.envelope(), supporting, entries, spec.groundContactRule(), issues);
            if (required.compareTo(BigInteger.ZERO) > 0) {
                BigInteger area = Exact.sum(supporting.stream().map(Edge::area).toList());
                if (area.compareTo(requiredSupportArea(entry.envelope().baseArea, ContainerCheck.ratioPpm(required))) < 0) {
                    Ratio ratio = Ratio.of(area, entry.envelope().baseArea);
                    issues.add(new ResultIssue("insufficient_support", itemId + ": " + PyFormat.fixed6(ratio.toDouble())
                            + " < " + PyFormat.fixed6(required.toDouble())));
                } else if (area.shiftLeft(1).compareTo(entry.envelope().baseArea) <= 0
                        && !centroidSupported(entry.envelope(), surfaces(entries, supporting))) {
                    issues.add(new ResultIssue("centre_of_gravity_unsupported", itemId + ": centroid outside its support hull"));
                }
            }
            for (Edge edge : supporting) {
                ItemSpec lowerSpec = entries.get(edge.lower()).spec();
                if (lowerSpec == null) {
                    continue;
                }
                String lowerId = PyFormat.str(entries.get(edge.lower()).id());
                if (!lowerSpec.stackable()) {
                    issues.add(new ResultIssue("non_stackable", itemId + " rests on " + lowerId));
                } else if (!lowerSpec.acceptsStackingGroups().isEmpty()
                        && !Accounting.holds(lowerSpec.acceptsStackingGroups(), spec.stackingGroup())) {
                    issues.add(new ResultIssue("stacking_group_incompatible", itemId + " rests on " + lowerId));
                }
            }
        }
        for (int index = 0; index < entries.size(); index++) {
            ItemSpec spec = entries.get(index).spec();
            if (spec == null || spec.maxStackedItems() == null) {
                continue;
            }
            Set<Integer> descendants = new java.util.HashSet<>();
            Deque<Integer> pending = new ArrayDeque<>(graph.directAbove().get(index));
            while (!pending.isEmpty()) {
                int above = pending.pop();
                if (descendants.add(above)) {
                    pending.addAll(graph.directAbove().get(above));
                }
            }
            if (BigInteger.valueOf(descendants.size()).compareTo(spec.maxStackedItems()) > 0) {
                issues.add(new ResultIssue("max_stacked_items_exceeded", PyFormat.str(entries.get(index).id()) + ": "
                        + descendants.size() + " above > limit " + spec.maxStackedItems()));
            }
        }
    }

    /**
     * A floor placement on a pallet rests on its overlap with the deck alone, judged by the ratio
     * and centre-of-gravity rule a supporting item would be. O(p).
     */
    static void checkDeckSupport(List<Entry> entries, ContainerSpec.Deck deck, Ratio globalSupport,
            List<ResultIssue> issues) {
        Cuboid surface = new Cuboid(deck.x(), deck.y(), BigInteger.ONE.negate(), deck.length(), deck.width(),
                BigInteger.ONE);
        for (Entry entry : entries) {
            ItemSpec spec = entry.spec();
            Cuboid envelope = entry.envelope();
            if (spec == null || envelope.z.signum() != 0) {
                continue;
            }
            Ratio required = globalSupport.compareTo(spec.minimumSupportRatio()) < 0 ? spec.minimumSupportRatio()
                    : globalSupport;
            if (required.compareTo(BigInteger.ZERO) <= 0) {
                continue;
            }
            BigInteger dx = envelope.x2.min(deck.x2()).subtract(envelope.x.max(deck.x()));
            BigInteger dy = envelope.y2.min(deck.y2()).subtract(envelope.y.max(deck.y()));
            BigInteger area = dx.signum() > 0 && dy.signum() > 0 ? dx.multiply(dy) : BigInteger.ZERO;
            String itemId = PyFormat.str(entry.id());
            if (area.compareTo(requiredSupportArea(envelope.baseArea, ContainerCheck.ratioPpm(required))) < 0) {
                issues.add(new ResultIssue("insufficient_support", itemId + ": "
                        + PyFormat.fixed6(Ratio.of(area, envelope.baseArea).toDouble()) + " < "
                        + PyFormat.fixed6(required.toDouble()) + " on the deck"));
            } else if (area.shiftLeft(1).compareTo(envelope.baseArea) <= 0
                    && !centroidSupported(envelope, List.of(surface))) {
                issues.add(new ResultIssue("centre_of_gravity_unsupported", itemId + ": centroid outside the deck"));
            }
        }
    }

    private static List<Cuboid> surfaces(List<Entry> entries, List<Edge> supporting) {
        List<Cuboid> surfaces = new ArrayList<>(supporting.size());
        for (Edge edge : supporting) {
            surfaces.add(entries.get(edge.lower()).envelope());
        }
        return surfaces;
    }

    /** A point of the doubled plane, ordered by x and then y. */
    private record Point(BigInteger x, BigInteger y) implements Comparable<Point> {
        @Override
        public int compareTo(Point other) {
            int byX = x.compareTo(other.x);
            return byX != 0 ? byX : y.compareTo(other.y);
        }
    }

    /**
     * Whether the base centroid lies in the convex hull of the contact areas: the rule the searches
     * apply once a support ratio is enforced, reached only at or below half the base, where it can
     * refuse. Coordinates are doubled so the centroid is an integer for odd extents; the corners come
     * four to a positive-area overlap, so the hull is empty or has at least three vertices. A
     * monotone chain over the sorted corners: O(s log s) time and O(s) space for s supporters.
     */
    static boolean centroidSupported(Cuboid envelope, List<Cuboid> surfaces) {
        TreeSet<Point> corners = new TreeSet<>();
        for (Cuboid surface : surfaces) {
            for (BigInteger x : List.of(envelope.x.max(surface.x), envelope.x2.min(surface.x2))) {
                for (BigInteger y : List.of(envelope.y.max(surface.y), envelope.y2.min(surface.y2))) {
                    corners.add(new Point(x.shiftLeft(1), y.shiftLeft(1)));
                }
            }
        }
        if (corners.isEmpty()) {
            return false;
        }
        List<Point> points = new ArrayList<>(corners);
        List<Point> lower = chain(points);
        List<Point> descending = new ArrayList<>(corners.descendingSet());
        List<Point> upper = chain(descending);
        List<Point> hull = new ArrayList<>(lower.subList(0, lower.size() - 1));
        hull.addAll(upper.subList(0, upper.size() - 1));
        if (hull.isEmpty()) {
            return false;
        }
        Point centroid = new Point(envelope.x.add(envelope.x2), envelope.y.add(envelope.y2));
        for (int index = 0; index < hull.size(); index++) {
            if (cross(hull.get(index), hull.get((index + 1) % hull.size()), centroid).signum() < 0) {
                return false;
            }
        }
        return true;
    }

    /** One half of the hull: every point that keeps the chain turning left. */
    private static List<Point> chain(List<Point> points) {
        List<Point> chain = new ArrayList<>();
        for (Point point : points) {
            while (chain.size() >= 2
                    && cross(chain.get(chain.size() - 2), chain.get(chain.size() - 1), point).signum() <= 0) {
                chain.remove(chain.size() - 1);
            }
            chain.add(point);
        }
        return chain;
    }

    private static BigInteger cross(Point origin, Point a, Point b) {
        return a.x.subtract(origin.x).multiply(b.y.subtract(origin.y))
                .subtract(a.y.subtract(origin.y).multiply(b.x.subtract(origin.x)));
    }

    /** Exact {@code floor(baseArea * ppm / 10^6)}, the least supported area the ratio allows. */
    private static BigInteger requiredSupportArea(BigInteger baseArea, BigInteger ppm) {
        return Exact.floorDiv(baseArea.multiply(ppm), MILLION);
    }

    private static void checkGroundContact(String itemId, Cuboid envelope, List<Edge> supporting, List<Entry> entries,
            Object rule, List<ResultIssue> issues) {
        if (rule == null || Json.isText(rule, "free")) {
            return;
        }
        if (Json.isText(rule, "covered")) {
            BigInteger[][] corners = {{envelope.x, envelope.y}, {envelope.x2, envelope.y}, {envelope.x, envelope.y2},
                {envelope.x2, envelope.y2}};
            for (BigInteger[] corner : corners) {
                boolean covered = false;
                for (Edge edge : supporting) {
                    Cuboid surface = entries.get(edge.lower()).envelope();
                    if (surface.x.compareTo(corner[0]) <= 0 && corner[0].compareTo(surface.x2) <= 0
                            && surface.y.compareTo(corner[1]) <= 0 && corner[1].compareTo(surface.y2) <= 0) {
                        covered = true;
                        break;
                    }
                }
                if (!covered) {
                    issues.add(new ResultIssue("ground_contact_violation", itemId + ": covered requires all four base corners"));
                    return;
                }
            }
        } else if (Json.isText(rule, "single") && supporting.size() != 1) {
            issues.add(new ResultIssue("ground_contact_violation", itemId + ": single has " + supporting.size() + " supporters"));
        } else if (Json.isText(rule, "multiple") && supporting.size() < 2) {
            issues.add(new ResultIssue("ground_contact_violation", itemId + ": multiple has " + supporting.size() + " supporters"));
        }
    }

    /**
     * Cumulative weight each item bears from everything resting on it, split across supporters by
     * contact area and conserved exactly (the remainder goes to the last supporter), top-down.
     */
    static List<BigInteger> propagateLoad(List<Entry> entries, Graph graph) {
        List<Integer> order = new ArrayList<>();
        for (int index = 0; index < entries.size(); index++) {
            order.add(index);
        }
        order.sort((a, b) -> {
            Cuboid left = entries.get(a).envelope();
            Cuboid right = entries.get(b).envelope();
            int byTop = right.z2.compareTo(left.z2);
            if (byTop != 0) {
                return byTop;
            }
            int byBottom = right.z.compareTo(left.z);
            return byBottom != 0 ? byBottom : Json.compare(entries.get(a).id(), entries.get(b).id());
        });
        List<BigInteger> loads = new ArrayList<>();
        entries.forEach(entry -> loads.add(BigInteger.ZERO));
        for (int upper : order) {
            ItemSpec spec = entries.get(upper).spec();
            if (spec == null) {
                continue;
            }
            List<Edge> supports = graph.supporters().get(upper);
            BigInteger totalArea = Exact.sum(supports.stream().map(Edge::area).toList());
            if (totalArea.signum() == 0) {
                continue;
            }
            BigInteger downward = spec.weight().add(loads.get(upper));
            BigInteger assigned = BigInteger.ZERO;
            for (int position = 0; position < supports.size(); position++) {
                Edge edge = supports.get(position);
                BigInteger share = position == supports.size() - 1 ? downward.subtract(assigned)
                        : Exact.floorDiv(downward.multiply(edge.area()), totalArea);
                assigned = assigned.add(share);
                loads.set(edge.lower(), loads.get(edge.lower()).add(share));
            }
        }
        return loads;
    }

    /**
     * {@code max_top_load} against the whole stack an item bears, the only top-load rule: an item
     * resting on several bearers shares its weight among them by contact area. O(n) over the loads
     * {@link #propagateLoad} built.
     */
    static void checkStackTopLoad(List<Entry> entries, List<BigInteger> loads, List<ResultIssue> issues) {
        for (int index = 0; index < entries.size(); index++) {
            ItemSpec spec = entries.get(index).spec();
            if (spec == null || spec.maxTopLoad() == null || loads.get(index).compareTo(spec.maxTopLoad()) <= 0) {
                continue;
            }
            issues.add(new ResultIssue("top_load_exceeded", PyFormat.str(entries.get(index).id()) + " bears "
                    + loads.get(index) + " ticks (limit " + spec.maxTopLoad() + ")"));
        }
    }

    /** The placed item's own sides, without the clearance its envelope adds. */
    static BigInteger[] physicalSides(Object placement) {
        Object dimensions = Json.at(placement, "dimensions");
        BigInteger[] sides = new BigInteger[3];
        List<String> names = List.of("length", "width", "height");
        for (int axis = 0; axis < 3; axis++) {
            sides[axis] = Json.integer(Json.at(Json.at(dimensions, names.get(axis)), "ticks"), "a placement dimension");
        }
        return sides;
    }

    /**
     * The pressure a footprint carries, in kPa, exactly:
     * {@code load * g * (ticks per metre)^2 / (ticks per kg * g denominator * Pa per kPa * area)}.
     */
    private static Ratio pressure(BigInteger load, BigInteger baseArea) {
        return Ratio.of(load.multiply(PRESSURE_NUMERATOR), PRESSURE_DENOMINATOR.multiply(baseArea));
    }

    /** No compressible item may carry more pressure than it declared. */
    static void checkCrush(Label packedId, List<Entry> entries, List<BigInteger> loads, List<ResultIssue> issues) {
        for (int index = 0; index < entries.size(); index++) {
            Entry entry = entries.get(index);
            BigInteger limit = entry.spec() == null ? null : entry.spec().maxCompressionPressureKpa();
            if (limit == null) {
                continue;
            }
            // The load presses on the item itself, not on the clearance around it.
            BigInteger[] sides = physicalSides(entry.placement());
            Ratio pressure = pressure(loads.get(index), sides[0].multiply(sides[1]));
            if (pressure.compareTo(limit) > 0) {
                issues.add(new ResultIssue("crush_violation", PyFormat.str(entry.id()) + " in " + packedId + ": "
                        + PyFormat.fixed6(pressure.toDouble()) + " kPa exceeds " + limit + " kPa"));
            }
        }
    }

    /**
     * Occupied height under load on {@code footprint} square ticks, rounded up, never below one
     * tick; a crushed item keeps its height.
     */
    static BigInteger compressedHeight(BigInteger height, BigInteger footprint, ItemSpec spec, BigInteger load) {
        BigInteger limit = spec.maxCompressionPressureKpa();
        if (spec.compressionRatioPpm() == null) {
            // The reference asserts the pair: a pressure limit without a ratio is not a request it reads.
            throw MalformedResult.shape(spec.id() + ": max_compression_pressure_kpa without compression_ratio");
        }
        Ratio pressure = pressure(load, footprint);
        if (pressure.compareTo(limit) > 0 || limit.signum() == 0) {
            return height;
        }
        BigInteger divisor = limit.multiply(MILLION).multiply(pressure.denominator());
        BigInteger retained = divisor.subtract(spec.compressionRatioPpm().multiply(pressure.numerator()));
        return BigInteger.ONE.max(Exact.ceilDiv(height.multiply(retained), divisor));
    }

    /** Weight per square metre of an item's own base, at every level of the stack. */
    static void checkStackDensity(Label packedId, List<Entry> entries, List<BigInteger> loads, BigInteger maxDensity,
            List<ResultIssue> issues) {
        for (int index = 0; index < entries.size(); index++) {
            Entry entry = entries.get(index);
            if (entry.spec() == null) {
                continue;
            }
            BigInteger total = entry.spec().weight().add(loads.get(index));
            if (total.multiply(SQUARE_METRE_TICKS).compareTo(maxDensity.multiply(entry.envelope().baseArea)) > 0) {
                issues.add(new ResultIssue("stack_density_exceeded", PyFormat.str(entry.id()) + " in " + packedId + ": "
                        + total + " ticks over " + entry.envelope().baseArea + " ticks^2 exceeds " + maxDensity
                        + " ticks/m^2"));
            }
        }
    }

    /**
     * Items due at an earlier stop must all be removable -- unblocked from above and slidable out a
     * door, all six walls when the container names none -- before the route moves on.
     */
    static void checkRouteRemovalOrder(Label packedId, List<Entry> entries, Graph graph, List<BigInteger> container,
            List<String> doors, List<ResultIssue> issues) {
        Map<Integer, BigInteger> stops = new LinkedHashMap<>();
        for (int index = 0; index < entries.size(); index++) {
            ItemSpec spec = entries.get(index).spec();
            if (spec != null && spec.stopIndex() != null) {
                stops.put(index, spec.stopIndex());
            }
        }
        if (stops.isEmpty()) {
            return;
        }
        List<String> directions = doors.isEmpty() ? EXITS : doors;
        Set<Integer> present = new LinkedHashSet<>();
        for (int index = 0; index < entries.size(); index++) {
            present.add(index);
        }
        for (BigInteger stop : new TreeSet<>(stops.values())) {
            Set<Integer> due = new LinkedHashSet<>();
            stops.forEach((index, value) -> {
                if (value.equals(stop) && present.contains(index)) {
                    due.add(index);
                }
            });
            ExitBlockers exits = new ExitBlockers(due, entries, present, container, directions);
            while (!due.isEmpty()) {
                Integer chosen = null;
                for (int item : due) {
                    if (graph.directAbove().get(item).stream().anyMatch(present::contains)) {
                        continue;
                    }
                    if (exits.hasClearExit(item)
                            && (chosen == null || Json.compare(entries.get(item).id(), entries.get(chosen).id()) < 0)) {
                        chosen = item;
                    }
                }
                if (chosen == null) {
                    List<Object> names = new ArrayList<>();
                    due.forEach(index -> names.add(entries.get(index).id()));
                    List<String> listed = Json.sorted(names).stream().map(PyFormat::repr).toList();
                    issues.add(new ResultIssue("unloading_order_violation", packedId + ": stop " + stop
                            + " cannot fully unload " + PyFormat.listOf(listed) + " before the route moves on"));
                    return;
                }
                present.remove(chosen);
                due.remove(chosen);
                exits.remove(entries.get(chosen).envelope(), due);
            }
        }
    }

    private static final List<String> EXITS = Spec.EXIT_DIRECTIONS;

    /**
     * How many present items stand in each exit of every item due at the current stop. Taking an
     * item out lowers the counts it was part of instead of re-testing every due item against every
     * present one; an exit that is clear stays clear, so each verdict is the one a fresh sweep of
     * every present item would give. O(|due| * n * d) once per stop, then O(|due| * d) per removal:
     * O(n^2 * d) over a route for n items and d exits, where re-testing cost O(n^3 * d).
     */
    private static final class ExitBlockers {
        private final Map<Integer, List<Cuboid>> regions = new HashMap<>();
        private final Map<Integer, int[]> blockers = new HashMap<>();

        ExitBlockers(Set<Integer> due, List<Entry> entries, Set<Integer> present, List<BigInteger> container,
                List<String> directions) {
            for (int item : due) {
                Cuboid envelope = entries.get(item).envelope();
                List<Cuboid> itemRegions = new ArrayList<>(directions.size());
                int[] counts = new int[directions.size()];
                for (int direction = 0; direction < directions.size(); direction++) {
                    Cuboid region = sweptRegion(envelope, container, directions.get(direction));
                    itemRegions.add(region);
                    for (int other : present) {
                        if (other != item && region.intersects(entries.get(other).envelope())) {
                            counts[direction]++;
                        }
                    }
                }
                regions.put(item, itemRegions);
                blockers.put(item, counts);
            }
        }

        boolean hasClearExit(int item) {
            for (int count : blockers.get(item)) {
                if (count == 0) {
                    return true;
                }
            }
            return false;
        }

        /** {@code removed} left the container: every exit of {@code due} it stood in is one blocker lighter. */
        void remove(Cuboid removed, Set<Integer> due) {
            for (int item : due) {
                List<Cuboid> itemRegions = regions.get(item);
                int[] counts = blockers.get(item);
                for (int direction = 0; direction < counts.length; direction++) {
                    if (itemRegions.get(direction).intersects(removed)) {
                        counts[direction]--;
                    }
                }
            }
        }
    }

    private static Cuboid sweptRegion(Cuboid envelope, List<BigInteger> container, String direction) {
        BigInteger x1 = envelope.x;
        BigInteger y1 = envelope.y;
        BigInteger z1 = envelope.z;
        BigInteger x2 = envelope.x2;
        BigInteger y2 = envelope.y2;
        BigInteger z2 = envelope.z2;
        switch (direction) {
            case "+x" -> {
                x1 = envelope.x2;
                x2 = container.get(0);
            }
            case "-x" -> {
                x1 = BigInteger.ZERO;
                x2 = envelope.x;
            }
            case "+y" -> {
                y1 = envelope.y2;
                y2 = container.get(1);
            }
            case "-y" -> {
                y1 = BigInteger.ZERO;
                y2 = envelope.y;
            }
            case "+z" -> {
                z1 = envelope.z2;
                z2 = container.get(2);
            }
            default -> {
                z1 = BigInteger.ZERO;
                z2 = envelope.z;
            }
        }
        return new Cuboid(x1, y1, z1, x2.subtract(x1), y2.subtract(y1), z2.subtract(z1));
    }

    /** Whether two stacked instances form a valid nested column. */
    static boolean validNesting(Entry left, Entry right) {
        if (left.spec() == null || right.spec() == null || left.spec().nestingHeight() == null) {
            return false;
        }
        BigInteger nesting = left.spec().nestingHeight();
        if (!left.spec().id().equals(right.spec().id())
                || !Json.equals(Json.at(left.placement(), "item_type"), Json.at(right.placement(), "item_type"))
                || right.spec().nestingHeight() == null || !right.spec().nestingHeight().equals(nesting)) {
            return false;
        }
        Cuboid a = left.envelope();
        Cuboid b = right.envelope();
        if (!a.x.equals(b.x) || !a.y.equals(b.y) || !a.x2.equals(b.x2) || !a.y2.equals(b.y2)) {
            return false;
        }
        Cuboid lower = a.z.compareTo(b.z) <= 0 ? a : b;
        Cuboid upper = lower == a ? b : a;
        return !lower.z.equals(upper.z) && lower.z2.subtract(upper.z).equals(nesting);
    }

    /** Space a placement actually takes: its compressed box, its hull, or its box. */
    static BigInteger occupiedVolume(Cuboid envelope, Object placement, ItemSpec spec, BigInteger load) {
        if (spec != null && spec.maxCompressionPressureKpa() != null) {
            // The load presses on the item itself, not on the clearance around it.
            BigInteger[] sides = physicalSides(placement);
            BigInteger footprint = sides[0].multiply(sides[1]);
            return footprint.multiply(compressedHeight(sides[2], footprint, spec, load));
        }
        if (spec != null && spec.isConvexHull() && spec.hullVertices() != null) {
            // A proper rotation keeps the volume, so the authored vertices answer for every orientation.
            return Geometry.hullVolume(spec.hullVertices());
        }
        List<Vertex> solid = placedHull(envelope, placement, spec);
        if (solid.equals(envelope.vertices())) {
            Object dimensions = Json.at(placement, "dimensions");
            BigInteger volume = BigInteger.ONE;
            for (String side : List.of("length", "width", "height")) {
                volume = volume.multiply(Json.integer(Json.at(Json.at(dimensions, side), "ticks"), "a placement dimension"));
            }
            return volume;
        }
        return Geometry.hullVolume(solid);
    }

    /**
     * The solid a placement occupies, as vertices in container coordinates: the exact hull when the
     * request allows it and the reported box matches, otherwise the envelope's corners.
     */
    static List<Vertex> placedHull(Cuboid envelope, Object placement, ItemSpec spec) {
        if (spec == null || spec.hullVertices() == null || !spec.isConvexHull() || spec.stopIndex() != null
                || !Geometry.isRotation(Json.at(placement, "orientation"))) {
            return envelope.vertices();
        }
        // isRotation admitted it, and only a string names a rotation.
        String code = (String) Json.at(placement, "orientation");
        int[] axes = Geometry.axes(code);
        List<BigInteger> dimensions = spec.dimensions();
        if (!envelope.length.equals(dimensions.get(axes[0])) || !envelope.width.equals(dimensions.get(axes[1]))
                || !envelope.height.equals(dimensions.get(axes[2]))) {
            return envelope.vertices();
        }
        Vertex origin = new Vertex(envelope.x, envelope.y, envelope.z);
        List<Vertex> placed = new ArrayList<>();
        for (Vertex vertex : Geometry.rotateHull(spec.hullVertices(), code)) {
            placed.add(origin.plus(vertex));
        }
        return placed;
    }
}
