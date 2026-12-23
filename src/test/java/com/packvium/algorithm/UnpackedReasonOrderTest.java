package com.packvium.algorithm;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.packvium.constraint.ConstraintResult;
import com.packvium.constraint.PlacementConstraint;
import com.packvium.extension.ExtensionRegistry;
import com.packvium.serialization.JsonReader;
import com.packvium.serialization.RequestPacker;
import com.packvium.validation.ResultValidator;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Two answers that must not depend on the host or the language: the reason an item is left out,
 * and the order equally ranked containers open in.
 */
class UnpackedReasonOrderTest {
    /**
     * A plank fits only on the fixed post, where its centre of gravity overhangs the support. Every
     * plank shares one verdict; with a caller's own constraint each instance is asked, and the
     * answer is the same.
     */
    @Test
    void everyInstanceOfATypeGetsTheSameSupportVerdict() {
        Object request = JsonReader.parse("""
                {"units": {"length": "mm"},
                 "configuration": {"solver_profile": "balanced", "time_limit_ms": 300000,
                                   "effort_budget": {"max_candidates_evaluated": 1000000}, "minimum_support_ratio": 0.3},
                 "items": [{"id": "post", "quantity": 1, "keep_upright": true,
                            "dimensions": {"length": "30", "width": "10", "height": "10"}},
                           {"id": "plank", "quantity": 3, "keep_upright": true,
                            "dimensions": {"length": "100", "width": "10", "height": "10"}}],
                 "containers": [{"id": "channel", "quantity": 1,
                                 "inner_dimensions": {"length": "100", "width": "10", "height": "20"}}],
                 "fixed_placements": [{"item_type": "post", "container_type": "channel", "container_instance": 1,
                                       "position": {"x": "0", "y": "0", "z": "0"}, "orientation": "LWH"}]}""");
        List<String> expected = List.of("insufficient_support", "insufficient_support", "insufficient_support");
        assertEquals(expected, reasons(RequestPacker.pack(request)));
        PlacementConstraint permissive = context -> ConstraintResult.allow();
        assertEquals(expected,
                reasons(RequestPacker.pack(request, ExtensionRegistry.withConstraints(List.of(permissive)))));
    }

    /** Two identical containers differ only by id; "10" precedes "9" in code-point order. */
    @Test
    void numericLookingContainerIdsTieBreakByCodePoint() {
        for (String profile : List.of("balanced", "quality")) {
            Map<String, Object> result = RequestPacker.pack(JsonReader.parse("""
                    {"configuration": {"solver_profile": "%s", "time_limit_ms": 60000,
                                       "effort_budget": {"max_candidates_evaluated": 200000}},
                     "items": [{"id": "9", "dimensions": {"length": "100", "width": "100", "height": "100"}},
                               {"id": "10", "dimensions": {"length": "100", "width": "100", "height": "100"}}],
                     "containers": [{"id": "9", "quantity": 1,
                                     "inner_dimensions": {"length": "100", "width": "100", "height": "100"}},
                                    {"id": "10", "quantity": 1,
                                     "inner_dimensions": {"length": "100", "width": "100", "height": "100"}}]}"""
                    .formatted(profile)));
            List<String> opened = ((List<?>) result.get("containers")).stream()
                    .map(container -> (String) ((Map<?, ?>) container).get("container_type")).toList();
            assertEquals(List.of("10", "9"), opened, profile);
        }
    }

    /** The item fits bare in a rotation it may not take, and in none once the clearance is around it. */
    @Test
    void anItemTooLargeOnlyWithItsClearanceIsNotBlamedOnItsRotations() {
        Object request = JsonReader.parse("""
                {"units": {"length": "mm"}, "configuration": {"time_limit_ms": 60000, "clearance": "25.4"},
                 "items": [{"id": "i0", "allowed_rotations": ["WHL"],
                            "dimensions": {"length": "330.2", "width": "203.2", "height": "177.8"}}],
                 "containers": [{"id": "box0",
                                 "inner_dimensions": {"length": "228.6", "width": "355.6", "height": "304.8"}}]}""");
        Map<String, Object> result = RequestPacker.pack(request);
        assertEquals(List.of("no_compatible_container_dimensions"), reasons(result));
        assertEquals(List.of(), ResultValidator.validate(request, result));
    }

    private static List<String> reasons(Map<String, Object> result) {
        return ((List<?>) result.get("unpacked_items")).stream()
                .map(entry -> (String) ((Map<?, ?>) entry).get("reason")).toList();
    }
}
