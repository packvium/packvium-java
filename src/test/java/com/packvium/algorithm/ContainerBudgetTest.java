package com.packvium.algorithm;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.packvium.config.PackingConfig;
import com.packvium.config.SolverProfile;
import com.packvium.domain.Container;
import com.packvium.domain.Dimensions;
import com.packvium.domain.ItemInstance;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**: the container budget summed over every type's quantity never wraps. */
class ContainerBudgetTest {
    private static final long CEILING = (1L << 53) - 1;

    private static List<Container> typesAtTheCeiling(int count) {
        List<Container> containers = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            containers.add(Container.builder("box-" + index, Dimensions.mm(10, 10, 10)).quantity(CEILING).build());
        }
        return containers;
    }

    private static long budget(List<Container> containers) {
        List<ItemInstance> noItems = List.of();
        return ContainerPlanner.maximumContainers(containers, noItems,
                PackingConfig.builder(SolverProfile.FAST).build());
    }

    @Test
    void aSumBelowTheEdgeIsExact() {
        assertEquals(1024 * CEILING, budget(typesAtTheCeiling(1024)));
    }

    @Test
    void aSumPastTheEdgeSaturates() {
        // 1,025 * (2^53 - 1) is past 2^63 - 1; unchecked, it wrapped to a negative budget.
        assertEquals(Long.MAX_VALUE, budget(typesAtTheCeiling(1025)));
    }

    @Test
    void theAdditionHoldsAtTheEdge() {
        assertEquals(Long.MAX_VALUE, ContainerPlanner.saturatingAdd(Long.MAX_VALUE - 1, 1));
        assertEquals(Long.MAX_VALUE, ContainerPlanner.saturatingAdd(Long.MAX_VALUE - 1, 2));
        assertEquals(Long.MAX_VALUE, ContainerPlanner.saturatingAdd(Long.MAX_VALUE, Long.MAX_VALUE));
        assertEquals(Long.MAX_VALUE - 1, ContainerPlanner.saturatingAdd(Long.MAX_VALUE - 2, 1));
    }
}
