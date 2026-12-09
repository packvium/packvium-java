package com.packvium.sequence;

import com.packvium.domain.AxisAlignedBox;
import com.packvium.domain.Dimensions;
import com.packvium.domain.SweptRegion;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The lowest-index-first removal search behind both safe removal orders.
 *
 * <p>It answers exactly what a rescan from the lowest index after every removal would. A box the
 * early-exit scan finds blocked is only marked; blocked a second time it gets per-direction blocker
 * counts that each removal lowers, so it is never tested against the whole scene again. A box found
 * removable is removed at once, so no state records it. A scene whose first box is usually
 * removable never pays for counts at all.
 *
 * <p>Worst case O(n^2 * d) time for n boxes and d directions: each box is scanned once with early
 * exit, counted once in O(n * d), then costs O(d) per removal -- where rescanning cost
 * O(n^3 * d). O(n * d) space for the counts and their sweeps. Mutable, for one search only.
 */
final class RemovalSearch {
    private final List<AxisAlignedBox> boxes;
    private final Dimensions container;
    private final List<String> directions;
    private final Set<Integer> present;
    /** Present boxes still resting on each box. */
    private final int[] restingOnTop;
    /** The boxes each box rests on, which lose a rider when it leaves. */
    private final List<List<Integer>> supporters;
    /** Whether the early-exit scan has tested a box once. */
    private final boolean[] tested;
    /** Each counted box's sweep per direction, and the present boxes standing in it; null until counted. */
    private final long[][][] sweeps;
    private final int[][] blockers;

    RemovalSearch(List<AxisAlignedBox> boxes, Dimensions container, List<String> directions) {
        this.boxes = boxes;
        this.container = container;
        this.directions = directions;
        this.present = DependencyMaps.allIndexes(boxes.size());
        this.restingOnTop = new int[boxes.size()];
        this.supporters = new ArrayList<>(boxes.size());
        for (int index = 0; index < boxes.size(); index++) {
            supporters.add(new ArrayList<>());
        }
        for (Map.Entry<Integer, Set<Integer>> entry : UnloadingDependencyGraph.build(boxes).dependsOn().entrySet()) {
            restingOnTop[entry.getKey()] = entry.getValue().size();
            for (int rider : entry.getValue()) {
                supporters.get(rider).add(entry.getKey());
            }
        }
        this.tested = new boolean[boxes.size()];
        this.sweeps = new long[boxes.size()][][];
        this.blockers = new int[boxes.size()][];
    }

    /** The boxes not removed yet, in index order. */
    Set<Integer> present() {
        return present;
    }

    /** The first of {@code candidates}, in their order, that is present and removable now. */
    Optional<Integer> nextRemovable(Iterable<Integer> candidates) {
        for (int index : candidates) {
            if (present.contains(index) && removable(index)) {
                return Optional.of(index);
            }
        }
        return Optional.empty();
    }

    /** {@code removed} leaves: every counted sweep it stood in is one blocker lighter. O(n * d). */
    void remove(int removed) {
        present.remove(removed);
        AxisAlignedBox box = boxes.get(removed);
        for (int index = 0; index < boxes.size(); index++) {
            if (blockers[index] == null) {
                continue;
            }
            for (int direction = 0; direction < directions.size(); direction++) {
                if (SweptRegion.intersects(sweeps[index][direction], box)) {
                    blockers[index][direction]--;
                }
            }
        }
        for (int lower : supporters.get(removed)) {
            restingOnTop[lower]--;
        }
        supporters.get(removed).clear();
    }

    private boolean removable(int index) {
        if (restingOnTop[index] != 0) {
            return false;
        }
        if (!tested[index]) {
            tested[index] = true;
            return SequenceGeometry.clearDirection(index, boxes.get(index), boxes, present, container, directions)
                    .isPresent();
        }
        if (blockers[index] == null) {
            count(index);
        }
        for (int count : blockers[index]) {
            if (count == 0) {
                return true;
            }
        }
        return false;
    }

    private void count(int index) {
        AxisAlignedBox box = boxes.get(index);
        sweeps[index] = new long[directions.size()][];
        blockers[index] = new int[directions.size()];
        for (int direction = 0; direction < directions.size(); direction++) {
            long[] sweep = SequenceGeometry.sweptVolume(box, container, directions.get(direction));
            sweeps[index][direction] = sweep;
            for (int other : present) {
                if (other != index && SweptRegion.intersects(sweep, boxes.get(other))) {
                    blockers[index][direction]++;
                }
            }
        }
    }
}
