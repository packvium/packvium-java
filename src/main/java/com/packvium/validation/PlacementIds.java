package com.packvium.validation;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Every reported placement carries its {@code placement_id}: the canonical JSON text of
 * {@code [container id, x, y, z, item type, orientation]} with the position in ticks. Written here
 * rather than taken from the engine, so the validator shares no code with it.
 */
final class PlacementIds {
    private PlacementIds() {
    }

    /**
     * Each placement's id against the one its fields spell, and no two alike. Read from the result
     * as reported: a lattice summary has no placement objects, so it has no ids to check.
     * O(placements).
     */
    static void check(Object result, List<ResultIssue> issues) {
        Set<String> seen = new HashSet<>();
        for (Object container : Json.items(Json.at(result, "containers"), "result.containers")) {
            Object containerId = Json.get(container, "id", "");
            for (Object placement : Json.items(Json.at(container, "placements"), "placements")) {
                String expected = expected(containerId, placement);
                Object reported = Json.get(placement, "placement_id");
                String where = PyFormat.str(Json.at(placement, "item_id")) + " in " + PyFormat.str(containerId);
                if (!(reported instanceof String id)) {
                    issues.add(new ResultIssue("placement_id_mismatch", where + ": no placement_id, expected " + expected));
                    continue;
                }
                if (!id.equals(expected)) {
                    issues.add(new ResultIssue("placement_id_mismatch", where + ": reported " + id + ", expected " + expected));
                }
                if (!seen.add(id)) {
                    issues.add(new ResultIssue("duplicate_placement_id", id));
                }
            }
        }
    }

    private static String expected(Object containerId, Object placement) {
        Object position = Json.at(placement, "position");
        StringBuilder out = new StringBuilder("[");
        out.append(quoted(PyFormat.str(containerId)));
        for (String axis : List.of("x", "y", "z")) {
            out.append(',').append(PyFormat.str(Json.at(Json.at(position, axis), "ticks")));
        }
        out.append(',').append(quoted(PyFormat.str(Json.at(placement, "item_type"))));
        out.append(',').append(quoted(PyFormat.str(Json.at(placement, "orientation"))));
        return out.append(']').toString();
    }

    /**
     * A string as a placement id spells it: RFC 8785's escapes, and a lone UTF-16 surrogate as its
     * lowercase escape, as ECMAScript's {@code JSON.stringify} writes it.
     */
    private static String quoted(String text) {
        StringBuilder out = new StringBuilder("\"");
        text.codePoints().forEach(code -> {
            switch (code) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\t' -> out.append("\\t");
                case '\n' -> out.append("\\n");
                case '\f' -> out.append("\\f");
                case '\r' -> out.append("\\r");
                default -> {
                    if (code < 0x20 || (code >= 0xD800 && code <= 0xDFFF)) {
                        out.append(String.format("\\u%04x", code));
                    } else {
                        out.appendCodePoint(code);
                    }
                }
            }
        });
        return out.append('"').toString();
    }
}
