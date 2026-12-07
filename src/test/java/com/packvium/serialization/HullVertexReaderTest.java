package com.packvium.serialization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** A malformed hull vertex is refused with the words the Python engine's reader uses. */
class HullVertexReaderTest {
    private static final String TETRAHEDRON = """
            [{"x": "0", "y": "0", "z": "0"}, {"x": "100", "y": "0", "z": "0"},
             {"x": "0", "y": "100", "z": "0"}, {"x": "0", "y": "0", "z": "100"}]""";

    @Test
    void eachMalformedVertexGetsThePythonEnginesText() {
        Map<String, String> refusals = Map.ofEntries(
                Map.entry("[1, {}, {}, {}]", "'int' object is not subscriptable"),
                Map.entry("[null, {}, {}, {}]", "'NoneType' object is not subscriptable"),
                Map.entry("[1.5, {}, {}, {}]", "'float' object is not subscriptable"),
                Map.entry("[\"\", {}, {}, {}]", "string indices must be integers, not 'str'"),
                Map.entry("[[], {}, {}, {}]", "list indices must be integers or slices, not str"),
                Map.entry("[{\"x\": \"0\", \"z\": \"0\"}, {}, {}, {}]", "'y'"),
                Map.entry("[{\"x\": null}, {}, {}, {}]", "invalid decimal or fraction: None"),
                Map.entry("[{\"x\": [{\"a\": \"1\"}]}, {}, {}, {}]", "invalid decimal or fraction: [{'a': '1'}]"),
                Map.entry("[{\"x\": {\"unit\": \"mm\"}}, {}, {}, {}]", "'value'"),
                Map.entry("[{\"x\": {\"value\": \"1\", \"unit\": null}}, {}, {}, {}]", "unsupported length unit: None"),
                Map.entry("[{\"x\": \"-100/0 mm\"}, {}, {}, {}]", "Fraction(-100, 0)"),
                Map.entry("[{\"x\": \"1 2/00\"}, {}, {}, {}]", "Fraction(2, 0)"));
        refusals.forEach((vertices, message) -> assertEquals(message, refusal(vertices), vertices));
    }

    /** Two equal coordinates past a long are one vertex twice, which the uniqueness rule names first. */
    @Test
    void coordinatesPastALongAreJudgedByTheHullRules() {
        String huge = "\"184467440737095516160000\"";
        assertEquals("convex hull coordinates must stay within 100000000 ticks", refusal(
                TETRAHEDRON.replaceFirst("\"100\"", huge)));
        assertEquals("convex hull vertices must be unique", refusal(
                "[{\"x\": %s, \"y\": \"0\", \"z\": \"0\"}, {\"x\": %s, \"y\": \"0\", \"z\": \"0\"}, ".formatted(huge, huge)
                        + "{\"x\": \"0\", \"y\": \"100\", \"z\": \"0\"}, {\"x\": \"0\", \"y\": \"0\", \"z\": \"100\"}]"));
    }

    @Test
    void aHullPastItsDimensionsNamesBothExtents() {
        assertEquals("hull_vertices span (16000000, 1600000, 1600000) does not fit inside dimensions "
                + "(1600000, 1600000, 1600000)", refusal(TETRAHEDRON.replaceFirst("\"100\"", "\"1000\"")));
    }

    private static String refusal(String vertices) {
        Object request = JsonReader.parse("""
                {"configuration": {"time_limit_ms": 60000},
                 "items": [{"id": "wedge", "shape_type": "convex_hull", "hull_vertices": %s,
                            "dimensions": {"length": "100", "width": "100", "height": "100"}}],
                 "containers": [{"id": "crate",
                                 "inner_dimensions": {"length": "200", "width": "200", "height": "200"}}]}"""
                .formatted(vertices));
        InvalidRequestException refused = assertThrows(InvalidRequestException.class,
                () -> RequestPacker.pack(request));
        assertEquals(List.of("invalid_value", ""), List.of(refused.reason(), refused.field()), vertices);
        return refused.detail();
    }
}
