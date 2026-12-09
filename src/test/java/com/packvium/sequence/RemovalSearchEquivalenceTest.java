package com.packvium.sequence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.packvium.domain.AxisAlignedBox;
import com.packvium.domain.Dimensions;
import com.packvium.domain.Point;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * The counted removal search answers exactly what the rescanning search it replaced answered: the
 * same order, or the same error with the same stop and stuck placements. The corpus reaches this
 * path thinly, so generated scenes cover it: piled and blocked boxes on a cell grid, every
 * non-empty direction set, several stops, placements off the route and a stop list shorter than
 * the boxes. A fixed seed per scene keeps the run reproducible.
 */
class RemovalSearchEquivalenceTest {
    private static final long CELL = 10;
    private static final int CELLS = 4;
    private static final Dimensions CONTAINER = Dimensions.ofTicks(CELLS * CELL, CELLS * CELL, CELLS * CELL);

    @Test
    void theSafeRemovalOrderIsTheRescanningSearchs() {
        int compared = 0;
        int stuck = 0;
        for (long seed = 1; seed <= 60; seed++) {
            List<AxisAlignedBox> boxes = scene(new Random(seed));
            for (List<String> directions : directionSets()) {
                String expected = outcome(() -> rescannedRemovalOrder(boxes, directions));
                assertEquals(expected,
                        outcome(() -> UnloadingDependencyGraph.safeRemovalOrder(boxes, CONTAINER, directions)),
                        "seed " + seed + " directions " + directions);
                compared++;
                stuck += expected.startsWith("SequenceError") ? 1 : 0;
            }
        }
        assertTrue(stuck > 0 && stuck < compared, "the scenes must reach both answers: " + stuck + " of " + compared);
    }

    @Test
    void theSafeRouteRemovalOrderIsTheRescanningSearchs() {
        int compared = 0;
        int stuck = 0;
        for (long seed = 1; seed <= 60; seed++) {
            Random random = new Random(seed);
            List<AxisAlignedBox> boxes = scene(random);
            List<Optional<Long>> stops = stops(random, boxes.size());
            for (List<String> directions : directionSets()) {
                String expected = outcome(() -> rescannedRouteRemovalOrder(boxes, stops, directions));
                assertEquals(expected,
                        outcome(() -> UnloadingDependencyGraph.safeRouteRemovalOrder(boxes, stops, CONTAINER,
                                directions)),
                        "seed " + seed + " stops " + stops + " directions " + directions);
                compared++;
                stuck += expected.startsWith("RouteSequenceError") ? 1 : 0;
            }
        }
        assertTrue(stuck > 0 && stuck < compared, "the scenes must reach both answers: " + stuck + " of " + compared);
    }

    /** An order, or the error's kind and payload, as one comparable text. */
    private static String outcome(Supplier<List<Integer>> search) {
        try {
            return "order " + search.get();
        } catch (SequenceError error) {
            return "SequenceError " + error.stuck();
        } catch (RouteSequenceError error) {
            return "RouteSequenceError " + error.stop() + " " + error.stuck();
        }
    }

    /** Up to 14 non-overlapping boxes of one or two cells a side, many resting on or beside others. */
    private static List<AxisAlignedBox> scene(Random random) {
        List<AxisAlignedBox> boxes = new ArrayList<>();
        for (int attempt = 0; attempt < 40 && boxes.size() < 14; attempt++) {
            long[] size = {1 + random.nextInt(2), 1 + random.nextInt(2), 1 + random.nextInt(2)};
            long[] origin = new long[3];
            for (int axis = 0; axis < 3; axis++) {
                origin[axis] = random.nextInt((int) (CELLS - size[axis] + 1));
            }
            AxisAlignedBox box = new AxisAlignedBox(new Point(origin[0] * CELL, origin[1] * CELL, origin[2] * CELL),
                    Dimensions.ofTicks(size[0] * CELL, size[1] * CELL, size[2] * CELL));
            if (boxes.stream().noneMatch(box::intersects)) {
                boxes.add(box);
            }
        }
        return List.copyOf(boxes);
    }

    /** Stops 0 to 2 or none, and sometimes a list shorter than the boxes. */
    private static List<Optional<Long>> stops(Random random, int count) {
        int listed = random.nextInt(4) == 0 ? random.nextInt(count + 1) : count;
        List<Optional<Long>> stops = new ArrayList<>();
        for (int index = 0; index < listed; index++) {
            int stop = random.nextInt(4);
            stops.add(stop == 3 ? Optional.empty() : Optional.of((long) stop));
        }
        return stops;
    }

    /** Every non-empty subset of the six directions, in the canonical order. */
    private static List<List<String>> directionSets() {
        List<List<String>> sets = new ArrayList<>();
        List<String> all = UnloadingDependencyGraph.ALL_DIRECTIONS;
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

    // The rescanning search the counted one replaced, kept verbatim as the oracle.

    private static List<Integer> rescannedRemovalOrder(List<AxisAlignedBox> boxes, List<String> directions) {
        SequenceGeometry.validated(directions);
        Map<Integer, Set<Integer>> dependsOn = UnloadingDependencyGraph.build(boxes).dependsOn();
        Set<Integer> present = DependencyMaps.allIndexes(boxes.size());
        List<Integer> order = new ArrayList<>();
        while (!present.isEmpty()) {
            Optional<Integer> chosen = lowestRemovable(present, present, dependsOn, boxes, directions);
            if (chosen.isEmpty()) {
                throw new SequenceError(new ArrayList<>(present));
            }
            order.add(chosen.get());
            present.remove(chosen.get());
        }
        UnloadingDependencyGraph.replayRemovalOrder(boxes, CONTAINER, order, directions);
        return List.copyOf(order);
    }

    private static List<Integer> rescannedRouteRemovalOrder(List<AxisAlignedBox> boxes, List<Optional<Long>> stops,
            List<String> directions) {
        SequenceGeometry.validated(directions);
        Map<Integer, Set<Integer>> dependsOn = UnloadingDependencyGraph.build(boxes).dependsOn();
        Set<Integer> remaining = DependencyMaps.allIndexes(boxes.size());
        List<Integer> order = new ArrayList<>();
        TreeSet<Long> sortedStops = new TreeSet<>();
        for (Optional<Long> stop : stops) {
            stop.ifPresent(sortedStops::add);
        }
        for (long stop : sortedStops) {
            Set<Integer> due = new LinkedHashSet<>();
            for (int index : remaining) {
                Optional<Long> at = index < stops.size() ? stops.get(index) : Optional.empty();
                if (at.filter(value -> value == stop).isPresent()) {
                    due.add(index);
                }
            }
            while (!due.isEmpty()) {
                Optional<Integer> chosen = lowestRemovable(due, remaining, dependsOn, boxes, directions);
                if (chosen.isEmpty()) {
                    throw new RouteSequenceError(stop, new ArrayList<>(due));
                }
                order.add(chosen.get());
                remaining.remove(chosen.get());
                due.remove(chosen.get());
            }
        }
        return List.copyOf(order);
    }

    private static Optional<Integer> lowestRemovable(Set<Integer> candidates, Set<Integer> remaining,
            Map<Integer, Set<Integer>> dependsOn, List<AxisAlignedBox> boxes, List<String> directions) {
        for (int index : new TreeSet<>(candidates)) {
            if (!Collections.disjoint(dependsOn.getOrDefault(index, Set.of()), remaining)) {
                continue;
            }
            if (SequenceGeometry.clearDirection(index, boxes.get(index), boxes, remaining, CONTAINER, directions)
                    .isPresent()) {
                return Optional.of(index);
            }
        }
        return Optional.empty();
    }
}
