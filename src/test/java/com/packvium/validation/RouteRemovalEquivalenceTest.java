package com.packvium.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * The validator's counted exit check gives exactly the verdicts the re-testing check it replaced
 * gave: the same issue, or none, on generated scenes of piled and blocked items over several
 * stops, items off the route, ids whose order differs from placement order, and every door set
 * (none named meaning all six walls). A fixed seed per scene keeps the run reproducible.
 */
class RouteRemovalEquivalenceTest {
    private static final long CELL = 10;
    private static final int CELLS = 4;
    private static final List<BigInteger> CONTAINER = List.of(BigInteger.valueOf(CELLS * CELL),
            BigInteger.valueOf(CELLS * CELL), BigInteger.valueOf(CELLS * CELL));

    @Test
    void theCountedExitCheckJudgesAsTheRetestingOneDid() {
        int compared = 0;
        int violations = 0;
        for (long seed = 1; seed <= 60; seed++) {
            Random random = new Random(seed);
            List<Entry> entries = scene(random);
            Stacking.Graph graph = Stacking.supportGraph(entries);
            for (List<String> doors : doorSets()) {
                List<ResultIssue> expected = new ArrayList<>();
                retestedRouteRemovalOrder("c1", entries, graph, doors, expected);
                List<ResultIssue> actual = new ArrayList<>();
                Stacking.checkRouteRemovalOrder(new Label(Map.of("id", "c1")), entries, graph, CONTAINER, doors, actual);
                assertEquals(expected, actual, "seed " + seed + " doors " + doors);
                compared++;
                violations += expected.isEmpty() ? 0 : 1;
            }
        }
        assertTrue(violations > 0 && violations < compared,
                "the scenes must reach both verdicts: " + violations + " of " + compared);
    }

    /** Up to 14 non-overlapping items a cell or two a side, each at stop 0 to 2 or on no route. */
    private static List<Entry> scene(Random random) {
        List<Entry> entries = new ArrayList<>();
        for (int attempt = 0; attempt < 40 && entries.size() < 14; attempt++) {
            long[] size = {1 + random.nextInt(2), 1 + random.nextInt(2), 1 + random.nextInt(2)};
            BigInteger[] origin = new BigInteger[3];
            for (int axis = 0; axis < 3; axis++) {
                origin[axis] = BigInteger.valueOf(random.nextInt((int) (CELLS - size[axis] + 1)) * CELL);
            }
            Cuboid envelope = new Cuboid(origin[0], origin[1], origin[2], BigInteger.valueOf(size[0] * CELL),
                    BigInteger.valueOf(size[1] * CELL), BigInteger.valueOf(size[2] * CELL));
            if (entries.stream().anyMatch(entry -> entry.envelope().intersects(envelope))) {
                continue;
            }
            String id = "item-" + (char) ('a' + random.nextInt(26)) + entries.size();
            int stop = random.nextInt(4);
            ItemSpec spec = new ItemSpec(id, List.of(envelope.length, envelope.width, envelope.height),
                    BigInteger.ZERO, 1L, List.of(), true, false, null, null, Set.of(), Set.of(), null, null, null,
                    Set.of(), stop == 3 ? null : BigInteger.valueOf(stop), null, null, null, null, null, null,
                    Set.of());
            entries.add(new Entry(id, envelope, Map.of("item_type", id), spec));
        }
        return List.copyOf(entries);
    }

    /** No door named, then every non-empty subset of the six walls. */
    private static List<List<String>> doorSets() {
        List<List<String>> sets = new ArrayList<>();
        sets.add(List.of());
        List<String> all = Spec.EXIT_DIRECTIONS;
        for (int mask = 1; mask < 1 << all.size(); mask++) {
            List<String> set = new ArrayList<>();
            for (int bit = 0; bit < all.size(); bit++) {
                if ((mask & 1 << bit) != 0) {
                    set.add(all.get(bit));
                }
            }
            sets.add(List.copyOf(set));
        }
        return sets;
    }

    // The re-testing check the counted one replaced, kept verbatim as the oracle.

    private static void retestedRouteRemovalOrder(String packedId, List<Entry> entries, Stacking.Graph graph,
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
        List<String> directions = doors.isEmpty() ? Spec.EXIT_DIRECTIONS : doors;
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
            while (!due.isEmpty()) {
                Integer chosen = null;
                for (int item : due) {
                    if (graph.directAbove().get(item).stream().anyMatch(present::contains)) {
                        continue;
                    }
                    if (hasClearExit(item, entries, present, directions)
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
            }
        }
    }

    private static boolean hasClearExit(int item, List<Entry> entries, Set<Integer> present, List<String> directions) {
        for (String direction : directions) {
            Cuboid region = sweptRegion(entries.get(item).envelope(), direction);
            boolean blocked = false;
            for (int other : present) {
                if (other != item && region.intersects(entries.get(other).envelope())) {
                    blocked = true;
                    break;
                }
            }
            if (!blocked) {
                return true;
            }
        }
        return false;
    }

    private static Cuboid sweptRegion(Cuboid envelope, String direction) {
        BigInteger x1 = envelope.x;
        BigInteger y1 = envelope.y;
        BigInteger z1 = envelope.z;
        BigInteger x2 = envelope.x2;
        BigInteger y2 = envelope.y2;
        BigInteger z2 = envelope.z2;
        switch (direction) {
            case "+x" -> {
                x1 = envelope.x2;
                x2 = CONTAINER.get(0);
            }
            case "-x" -> {
                x1 = BigInteger.ZERO;
                x2 = envelope.x;
            }
            case "+y" -> {
                y1 = envelope.y2;
                y2 = CONTAINER.get(1);
            }
            case "-y" -> {
                y1 = BigInteger.ZERO;
                y2 = envelope.y;
            }
            case "+z" -> {
                z1 = envelope.z2;
                z2 = CONTAINER.get(2);
            }
            default -> {
                z1 = BigInteger.ZERO;
                z2 = envelope.z;
            }
        }
        return new Cuboid(x1, y1, z1, x2.subtract(x1), y2.subtract(y1), z2.subtract(z1));
    }
}
