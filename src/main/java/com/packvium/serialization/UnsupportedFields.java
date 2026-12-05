package com.packvium.serialization;

import com.packvium.support.JsonValue;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Public request fields this engine does not implement yet, by the scope they appear in.
 *
 * <p>The decoder reads the keys it knows and ignores the rest, so without this guard an
 * unimplemented field would produce an answer computed as though the caller had never sent
 * it. Every name here leaves the list in the change that implements it.
 */
public record UnsupportedFields(
        List<String> request,
        List<String> configuration,
        List<String> item,
        List<String> container,
        List<String> shapeTypes) {

    /** What this engine still refuses: every public field is implemented. */
    public static final UnsupportedFields CURRENT = new UnsupportedFields(
            List.of(), List.of(), List.of(), List.of(), List.of());

    public UnsupportedFields {
        request = List.copyOf(request);
        configuration = List.copyOf(configuration);
        item = List.copyOf(item);
        container = List.copyOf(container);
        shapeTypes = List.copyOf(shapeTypes);
    }

    /** Refuses the request naming every unimplemented field once, in sorted order. O(fields x entries). */
    public void reject(Map<?, ?> request) {
        TreeSet<String> found = new TreeSet<>();
        for (String key : this.request) {
            if (request.containsKey(key)) {
                found.add(key);
            }
        }
        if (request.get("configuration") instanceof Map<?, ?> config) {
            configuration.stream().filter(config::containsKey).forEach(key -> found.add("configuration." + key));
        }
        collect(request.get("items"), "item", item, found);
        collect(request.get("containers"), "container", container, found);
        collectShapeTypes(request.get("items"), found);
        found.addAll(madeToMeasureCombinations(request));
        found.addAll(palletOverhangCombinations(request));
        if (found.isEmpty()) {
            return;
        }
        throw new UnsupportedFeatureException("unsupported_feature: the Java engine does not yet implement "
                + String.join(", ", found) + "; the request was rejected instead of silently ignoring public fields");
    }

    /**
     * The made-to-measure combinations still refused: each reads a container dimension or position
     * the fabricated box does not keep. A void-fill reserve is no longer one of them: the box is
     * cut larger instead. Checked on the raw request, before any request error.
     * O(containers + fixed placements).
     */
    static Set<String> madeToMeasureCombinations(Map<?, ?> request) {
        Set<String> found = new TreeSet<>();
        Set<Object> measured = new HashSet<>();
        if (request.get("containers") instanceof List<?> containers) {
            for (Object entry : containers) {
                if (!(entry instanceof Map<?, ?> container) || container.get("made_to_measure") == null) {
                    continue;
                }
                if (container.get("id") instanceof String id) {
                    measured.add(id);
                }
                if (container.get("axles") != null) {
                    found.add("container.made_to_measure+axles");
                }
                if (container.get("obstacles") instanceof List<?> obstacles && !obstacles.isEmpty()) {
                    found.add("container.made_to_measure+obstacles");
                }
            }
        }
        if (!measured.isEmpty() && request.get("fixed_placements") instanceof List<?> fixed) {
            for (Object entry : fixed) {
                if (entry instanceof Map<?, ?> placement && placement.get("container_type") instanceof String type
                        && measured.contains(type)) {
                    found.add("fixed_placements+container.made_to_measure");
                    break;
                }
            }
        }
        return found;
    }

    /**
     * The combinations a pallet with an overhang limit refuses. Obstacles and axles are positioned
     * in the declared frame the widened frame moves; doors and route corridors would need a wall
     * the overhang crosses; a reserve is a share of a volume the limit leaves undefined; a
     * made-to-measure box has no deck. A flat bag is refused beside it as a request error
     * instead, with every other wall-anchored field. O(items + containers).
     */
    static Set<String> palletOverhangCombinations(Map<?, ?> request) {
        Set<String> found = new TreeSet<>();
        boolean pallets = false;
        if (request.get("containers") instanceof List<?> containers) {
            for (Object entry : containers) {
                if (!(entry instanceof Map<?, ?> container) || container.get("pallet_overhang_limit") == null) {
                    continue;
                }
                pallets = true;
                Object reserve = container.get("void_fill_reserve_ratio");
                Map<String, Boolean> present = new LinkedHashMap<>();
                present.put("access_directions",
                        container.get("access_directions") instanceof List<?> doors && !doors.isEmpty());
                present.put("axles", container.get("axles") != null);
                present.put("made_to_measure", container.get("made_to_measure") != null);
                present.put("obstacles", container.get("obstacles") instanceof List<?> obstacles && !obstacles.isEmpty());
                present.put("void_fill_reserve_ratio",
                        JsonValue.isNumber(reserve) && ((Number) reserve).doubleValue() > 0);
                present.forEach((name, set) -> {
                    if (set) {
                        found.add("container.pallet_overhang_limit+" + name);
                    }
                });
            }
        }
        if (pallets && request.get("items") instanceof List<?> items && items.stream()
                .anyMatch(item -> item instanceof Map<?, ?> object && object.get("stop_index") != null)) {
            found.add("container.pallet_overhang_limit+item.stop_index");
        }
        return found;
    }

    private static void collect(Object entries, String scope, List<String> keys, TreeSet<String> found) {
        if (!(entries instanceof List<?> list)) {
            return;
        }
        for (Object entry : list) {
            if (entry instanceof Map<?, ?> object) {
                keys.stream().filter(object::containsKey).forEach(key -> found.add(scope + "." + key));
            }
        }
    }

    private void collectShapeTypes(Object entries, TreeSet<String> found) {
        if (!(entries instanceof List<?> list)) {
            return;
        }
        for (Object entry : list) {
            if (entry instanceof Map<?, ?> object && object.get("shape_type") instanceof String shape
                    && shapeTypes.contains(shape)) {
                found.add("item.shape_type=" + shape);
            }
        }
    }
}
