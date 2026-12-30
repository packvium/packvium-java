package com.packvium.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.packvium.serialization.JsonReader;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The execution-plan adapter, holding the properties PHP's ExecutionPlanTest holds.
 *
 * <p>The cross-language equality itself is checked by the shared execution-plan conformance run,
 * not here: a committed expected string would only prove that Java still agrees with a string.
 * The alternatives rules run on a constructed result because the shared expected results store
 * the canonical projection, which drops the field.
 */
class PlanTest {
    private static final String MISSING = "placement is missing a field the reference is built from: ";

    private static Map<String, Object> scalar(long ticks) {
        // Both spellings, as a real result carries them: `value` is a rendering and `ticks` is
        // the number. Supplying only one could not catch a reference built on the wrong one.
        return Map.of("ticks", ticks, "value", Long.toString(ticks / 16000), "unit", "mm");
    }

    private static Map<String, Object> placement(String itemType, long x, long y, long z) {
        Map<String, Object> placement = new LinkedHashMap<>();
        placement.put("item_id", itemType + "#" + x + y + z);
        placement.put("item_type", itemType);
        placement.put("orientation", "LWH");
        placement.put("position", Map.of("x", scalar(x), "y", scalar(y), "z", scalar(z)));
        placement.put("dimensions", Map.of("length", scalar(1600000), "width", scalar(1600000),
                "height", scalar(1600000)));
        placement.put("top_load", 0L);
        return placement;
    }

    private static Map<String, Object> result(Map<String, Object> overrides) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "feasible");
        result.put("objective", "default");
        result.put("score", List.of(0L, 1L, 0L, 0L, 1000000L));
        result.put("feasibility", Map.of("code", "feasible"));
        result.put("optimality", Map.of("code", "not_proven"));
        result.put("containers", List.of(Map.of("id", "box#1", "container_type", "box",
                "volume_utilization", "0.500000",
                "placements", List.of(placement("cube", 0, 0, 0), placement("cube", 1600000, 0, 0)))));
        result.put("unpacked_items", List.of());
        result.put("alternatives", List.of());
        result.putAll(overrides);
        return result;
    }

    private static Map<String, Object> result() {
        return result(Map.of());
    }

    private static Map<String, Object> withAlternative(List<Long> score) {
        return result(Map.of("alternatives", List.of(Map.of("status", "feasible", "score", score))));
    }

    @SuppressWarnings("unchecked")
    private static <T> T at(Object tree, Object... path) {
        Object node = tree;
        for (Object step : path) {
            node = step instanceof Integer index ? ((List<?>) node).get(index) : ((Map<?, ?>) node).get(step);
        }
        return (T) node;
    }

    @Test
    void withoutAnInjectedOrderThePlanSaysSo() {
        Map<String, Object> container = at(Plan.build(Map.of(), result()), "containers", 0);
        assertEquals("unavailable", container.get("order"));
        // Every placement is still listed, so nothing is hidden -- but no step numbers, because
        // array position is an artifact of candidate iteration.
        List<Map<String, Object>> steps = at(container, "steps");
        assertEquals(2, steps.size());
        steps.forEach(step -> assertFalse(step.containsKey("sequence")));
    }

    @Test
    void anInjectedOrderIsUsedVerbatim() {
        Map<String, Object> container = at(Plan.build(Map.of(), result(), Map.of(0, List.of(1, 0))), "containers", 0);
        assertEquals("loading", container.get("order"));
        assertEquals(1L, (Long) at(container, "steps", 0, "sequence"));
        assertEquals(2L, (Long) at(container, "steps", 1, "sequence"));
        // Step 1 is the placement the caller put first, not the one the result listed first.
        assertEquals(1600000L, (Long) at(container, "steps", 0, "placement", "position_ticks", "x"));
    }

    @Test
    void anOrderThatIsNotAPermutationIsRefused() {
        ExecutionPlanException error = assertThrows(ExecutionPlanException.class,
                () -> Plan.build(Map.of(), result(), Map.of(0, List.of(0, 0))));
        assertTrue(error.getMessage().contains("permutation"));
    }

    @Test
    void thePlacementReferenceDoesNotUseItemId() {
        // `item_id` exists and the shared canonical projection drops it as an instance count;
        // referencing it would make a plan two correct engines disagree about.
        Map<String, Object> reference = Plan.placementReference(0, placement("cube", 0, 0, 0));
        assertEquals(List.of("container_index", "item_type", "orientation", "position_ticks"),
                new ArrayList<>(reference.keySet()));
    }

    @Test
    void thePlacementReferenceReadsTicksAndNotTheRenderedValue() {
        Map<String, Object> placement = placement("cube", 12345, 0, 0);
        placement.put("position", Map.of("x", Map.of("ticks", 12345L, "value", "wrong"), "y", scalar(0),
                "z", scalar(0)));
        assertEquals(12345L, (Long) at(Plan.placementReference(0, placement), "position_ticks", "x"));
    }

    @Test
    void aPlacementItCannotReferenceIsRefused() {
        Map<String, Object> placement = placement("cube", 0, 0, 0);
        placement.remove("orientation");
        ExecutionPlanException error = assertThrows(ExecutionPlanException.class,
                () -> Plan.placementReference(0, placement));
        assertEquals(MISSING + "'orientation'", error.getMessage());
    }

    /**
     * A missing or non-object field is named by its path inside the placement, in the
     * reference's order of checks; a present null {@code item_type} is carried, as it is there.
     */
    @Test
    void aMissingOrNonObjectFieldIsNamedByItsPath() {
        Map<String, Map<String, Object>> refused = new LinkedHashMap<>();
        refused.put("'position'", withPosition(null));
        refused.put("'position.y'", withPosition(axes(scalar(0), "not an object", scalar(0))));
        refused.put("'position.x'", withPosition(axes(null, scalar(0), scalar(0))));
        Map<String, Object> noZ = new LinkedHashMap<>(axes(scalar(0), scalar(0), scalar(0)));
        noZ.remove("z");
        refused.put("'position.z'", withPosition(noZ));
        refused.put("'position.x.ticks'", withPosition(axes(Map.of("value", "0"), scalar(0), scalar(0))));
        refused.forEach((path, placement) -> {
            ExecutionPlanException error = assertThrows(ExecutionPlanException.class,
                    () -> Plan.placementReference(0, placement));
            assertEquals(MISSING + path, error.getMessage());
        });
        // `position` is checked before `item_type`, so a placement missing both names it.
        Map<String, Object> noPositionNoType = placement("cube", 0, 0, 0);
        noPositionNoType.remove("position");
        noPositionNoType.remove("item_type");
        assertEquals(MISSING + "'position'", assertThrows(ExecutionPlanException.class,
                () -> Plan.placementReference(0, noPositionNoType)).getMessage());
        ExecutionPlanException notAnObject = assertThrows(ExecutionPlanException.class, () -> Plan.build(Map.of(),
                result(Map.of("containers", List.of(Map.of("container_type", "box", "placements", List.of(5L)))))));
        assertEquals(MISSING + "'placement'", notAnObject.getMessage());
        Map<String, Object> nullType = placement("cube", 0, 0, 0);
        nullType.put("item_type", null);
        assertNull(Plan.placementReference(0, nullType).get("item_type"));
    }

    private static Map<String, Object> axes(Object x, Object y, Object z) {
        Map<String, Object> axes = new LinkedHashMap<>();
        axes.put("x", x);
        axes.put("y", y);
        axes.put("z", z);
        return axes;
    }

    private static Map<String, Object> withPosition(Object position) {
        Map<String, Object> placement = placement("cube", 0, 0, 0);
        placement.put("position", position);
        return placement;
    }

    @Test
    void theLossIsTheFirstDifferingIndexAndNeverABlend() {
        Map<String, Object> facts = at(Plan.build(Map.of(), withAlternative(List.of(0L, 2L, 0L, 0L, 900000L))),
                "alternatives", 0, "facts");
        assertEquals(Map.of("index", 1L, "winner", 1L, "alternative", 2L, "difference", 1L),
                facts.get("first_difference"));
        assertFalse(facts.containsKey("total"));
        assertFalse(facts.containsKey("weighted"));
    }

    @Test
    void theSentenceNamesAnAxisAndClaimsNoCause() {
        Map<String, Object> presentation = at(Plan.build(Map.of(),
                withAlternative(List.of(0L, 2L, 0L, 0L, 900000L))), "alternatives", 0, "presentation");
        String summary = (String) presentation.get("summary");
        assertTrue(summary.contains("axis 1"));
        assertEquals(List.of("score", "alternatives[].score"), presentation.get("cites"));
        for (String causal : List.of("because", "due to", "caused")) {
            assertFalse(summary.toLowerCase(java.util.Locale.ROOT).contains(causal));
        }
    }

    @Test
    void anIdenticalScoreIsReportedAsUndetermined() {
        Map<String, Object> alternative = at(Plan.build(Map.of(),
                withAlternative(List.of(0L, 1L, 0L, 0L, 1000000L))), "alternatives", 0);
        assertNull(at(alternative, "facts", "first_difference"));
        assertTrue(((String) at(alternative, "presentation", "summary")).contains("does not record why"));
    }

    @Test
    void scoreVectorsOfDifferentLengthAreRefused() {
        Map<String, Object> result = result(Map.of("alternatives", List.of(Map.of("score", List.of(0L, 1L)))));
        ExecutionPlanException error = assertThrows(ExecutionPlanException.class,
                () -> Plan.build(Map.of(), result));
        assertTrue(error.getMessage().contains("different length"));
    }

    private static Map<String, Object> withTicks(Object ticks) {
        Map<String, Object> x = new LinkedHashMap<>();
        x.put("ticks", ticks);
        Map<String, Object> placement = placement("cube", 0, 0, 0);
        placement.put("position", Map.of("x", x, "y", scalar(0), "z", scalar(0)));
        return placement;
    }

    /** A tick is an exact integer or refused; nothing truncates or parses it. Messages are Python's. */
    @Test
    void aTickThatIsNotAnExactIntegerIsRefused() {
        // A LinkedHashMap, because a JSON null is one of the keys.
        Map<Object, String> refused = new LinkedHashMap<>();
        refused.put(new BigDecimal("12.7"), "'12.7'");
        refused.put(new BigDecimal("9007199254740992.0"), "'9007199254740992.0'");
        refused.put("12.5", "'12.5'");
        refused.put(true, "'True'");
        refused.put(null, "'None'");
        refused.forEach((ticks, spelled) -> {
            Map<String, Object> placement = withTicks(ticks);
            ExecutionPlanException error = assertThrows(ExecutionPlanException.class,
                    () -> Plan.placementReference(0, placement));
            assertEquals("position.x.ticks must be an exact integer, got " + spelled, error.getMessage());
            assertThrows(ExecutionPlanException.class, () -> Plan.build(Map.of(), result(Map.of("containers",
                    List.of(Map.of("container_type", "box", "placements", List.of(placement)))))));
        });
    }

    /** A whole number written as a fraction is that integer. */
    @Test
    void aWholeFractionIsThatInteger() {
        assertEquals((Object) 12L, at(Plan.placementReference(0, withTicks(new BigDecimal("12.0"))), "position_ticks", "x"));
    }

    /** A tick that is absent, not null, is a missing field. */
    @Test
    void anAbsentTickIsAMissingField() {
        Map<String, Object> placement = placement("cube", 0, 0, 0);
        placement.put("position", Map.of("x", Map.of("value", "0"), "y", scalar(0), "z", scalar(0)));
        ExecutionPlanException error = assertThrows(ExecutionPlanException.class,
                () -> Plan.placementReference(0, placement));
        assertEquals(MISSING + "'position.x.ticks'", error.getMessage());
    }

    /**
     * A score that is not a list is refused, the winner's and each alternative's -- an empty
     * value too, where the other lists read it as empty -- and an absent or null one is empty.
     */
    @Test
    void aScoreThatIsNotAListIsRefused() {
        for (Object score : List.of("12", 5L, Map.of("a", 1L), 0L, "", false, Map.of())) {
            ExecutionPlanException winner = assertThrows(ExecutionPlanException.class,
                    () -> Plan.build(Map.of(), result(Map.of("score", score, "containers", List.of()))));
            assertEquals("score must be a list of exact integers", winner.getMessage());
            ExecutionPlanException other = assertThrows(ExecutionPlanException.class, () -> Plan.build(Map.of(),
                    result(Map.of("alternatives", List.of(Map.of("status", "feasible", "score", score))))));
            assertEquals("score must be a list of exact integers", other.getMessage());
        }
        Map<String, Object> absent = result();
        absent.put("score", null);
        assertEquals(List.of(), at(Plan.build(Map.of(), absent), "facts", "score"));
    }

    /** A score entry is an exact integer or refused, the winner's and each alternative's; Python's messages. */
    @Test
    void aScoreEntryThatIsNotAnExactIntegerIsRefused() {
        Map<Object, String> refused = new LinkedHashMap<>();
        refused.put(new BigDecimal("12.7"), "'12.7'");
        refused.put("12.5", "'12.5'");
        refused.put(true, "'True'");
        refused.put(null, "'None'");
        refused.forEach((entry, spelled) -> {
            List<Object> score = new ArrayList<>(List.of(0L));
            score.add(entry);
            ExecutionPlanException winner = assertThrows(ExecutionPlanException.class,
                    () -> Plan.build(Map.of(), result(Map.of("score", score))));
            assertEquals("score must be an exact integer, got " + spelled, winner.getMessage());
            Map<String, Object> alternative = new LinkedHashMap<>();
            alternative.put("status", "feasible");
            alternative.put("score", score);
            ExecutionPlanException other = assertThrows(ExecutionPlanException.class,
                    () -> Plan.build(Map.of(), result(Map.of("alternatives", List.of(alternative)))));
            assertEquals("score must be an exact integer, got " + spelled, other.getMessage());
        });
    }

    /** An integer past 64 bits is still an exact integer: carried, never wrapped. */
    @Test
    void aWideIntegerScoreIsCarriedExactly() {
        BigInteger wide = BigInteger.ONE.shiftLeft(70);
        Map<String, Object> facts = at(Plan.build(Map.of(), result(Map.of("score", List.of(wide, 1L)))), "facts");
        assertEquals(List.of(wide, 1L), facts.get("score"));
    }

    @Test
    void anEmptyValueWhereAListBelongsHasNoEntries() {
        // The reference's `list(value or ())`: {}, "", 0 and false describe nothing, as null does.
        for (Object empty : List.of(Map.of(), "", 0L, false, new BigDecimal("0.0"))) {
            Map<String, Object> plan = Plan.build(Map.of(), result(Map.of("alternatives", empty, "unpacked_items", empty)));
            assertEquals(List.of(), plan.get("alternatives"));
            assertEquals(List.of(), plan.get("unplaced"));
        }
        ExecutionPlanException error = assertThrows(ExecutionPlanException.class,
                () -> Plan.build(Map.of(), result(Map.of("alternatives", Map.of("a", 1L)))));
        assertTrue(error.getMessage().contains("must be a list"));
    }

    @Test
    void aResultWithNoAlternativesIsWellFormed() {
        Map<String, Object> plan = Plan.build(Map.of(), result());
        assertEquals(List.of(), plan.get("alternatives"));
        assertEquals(Plan.FORMAT, plan.get("format"));
    }

    @Test
    void anUnpackedItemKeepsItsProofLevelUnsoftened() {
        Map<String, Object> entry = at(Plan.build(Map.of(), result(Map.of("unpacked_items", List.of(Map.of(
                "item_id", "ladder#1", "item_type", "ladder", "reason", "no_container_fits",
                "details", List.of("longest dimension exceeds every container"),
                "proof", Map.of("level", "observed", "observations", List.of(Map.of("code", "too_long")))))))),
                "unplaced", 0);
        assertEquals("observed", at(entry, "facts", "proof_level"));
        // The level appears in the sentence too: a reader must not be told "cannot fit" when
        // the engine only observed that it did not.
        assertTrue(((String) at(entry, "presentation", "summary")).contains("observed"));
        assertEquals(List.of("unpacked_items[].reason", "unpacked_items[].proof.level"),
                at(entry, "presentation", "cites"));
    }

    @Test
    void everyPresentationBlockCitesAtLeastOneField() {
        Map<String, Object> plan = Plan.build(Map.of(), result(Map.of(
                "alternatives", List.of(Map.of("status", "feasible", "score", List.of(0L, 2L, 0L, 0L, 900000L))),
                "unpacked_items", List.of(Map.of("item_id", "x#1", "item_type", "x", "reason", "no_container_fits",
                        "details", List.of(), "proof", Map.of("level", "proven"))))));
        List<Object> blocks = new ArrayList<>(at(plan, "alternatives"));
        blocks.addAll(at(plan, "unplaced"));
        assertEquals(2, blocks.size());
        blocks.forEach(block -> assertFalse(((List<?>) at(block, "presentation", "cites")).isEmpty()));
    }

    @Test
    void theSameInputsProduceTheSameBytes() {
        String first = Plan.canonicalJson(Plan.build(Map.of(), result()));
        assertEquals(first, Plan.canonicalJson(Plan.build(Map.of(), result())));
        // Sorted keys and no incidental whitespace, so Python can be diffed against this.
        assertTrue(first.startsWith("{\"alternatives\":"));
        assertFalse(first.contains(", "));
    }

    @Test
    void canonicalJsonSortsMapsButNeverReordersASequence() {
        // Steps are ordered on purpose; sorting them would be a different plan.
        String json = Plan.canonicalJson(Plan.build(Map.of(), result(), Map.of(0, List.of(1, 0))));
        Object roundTrip = JsonReader.parse(json);
        assertEquals(1L, (Long) at(roundTrip, "containers", 0, "steps", 0, "sequence"));
        assertEquals(1600000L, (Long) at(roundTrip, "containers", 0, "steps", 0, "placement", "position_ticks", "x"));
    }

    @Test
    void canonicalJsonIsRfc8785() {
        // Expected string from canonical_plan_json at v1.3.0, which is RFC 8785 since then:
        // non-ASCII raw, \b and \f short, other controls as lower-case escapes, an empty
        // object as {}, a "0"-keyed object still an object, and numbers as ECMAScript writes
        // them -- 100.0 is 100, where 1.2's json.dumps spelling wrote 100.0.
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("\u00e9", "\u00fc \u007f\b\f\u0001\"\\/");
        value.put("b", Map.of());
        value.put("a", Map.of("0", 1L));
        value.put("\ud83d\ude00", List.of(new BigDecimal("0.5"), new BigDecimal("1e15"), new BigDecimal("0.00001"),
                new BigDecimal("1E2"), new BigDecimal("123.456"), new BigDecimal("1e-7")));
        assertEquals("{\"a\":{\"0\":1},\"b\":{},\"\u00e9\":\"\u00fc \u007f\\b\\f\\u0001\\\"\\\\/\","
                + "\"\ud83d\ude00\":[0.5,1000000000000000,0.00001,100,123.456,1e-7]}", Plan.canonicalJson(value));
    }

    @Test
    void aResultWithoutAStatusIsNotAValidatedResult() {
        ExecutionPlanException error = assertThrows(ExecutionPlanException.class,
                () -> Plan.build(Map.of(), Map.of("containers", List.of())));
        assertTrue(error.getMessage().contains("validated result"));
    }

    @Test
    void theAdapterReferencesNoSolverNoValidatorAndNoClock() throws IOException {
        // The dependency direction the execution-plan contract fixes, as the cheapest test of it. The
        // compiled classes are read too, so a fully qualified use cannot slip past an import grep.
        List<String> forbidden = List.of("com.packvium.algorithm", "com.packvium.validation",
                "com.packvium.Packer", "com.packvium.serialization.RequestPacker", "java.time",
                "currentTimeMillis", "nanoTime", "java.util.Random");
        for (Path file : files(Path.of("src/main/java/com/packvium/execution"), ".java")) {
            String source = Files.readString(file, StandardCharsets.UTF_8);
            forbidden.forEach(name -> assertFalse(source.contains(name), file + " references " + name));
        }
        List<Path> classes = files(Path.of("target/classes/com/packvium/execution"), ".class");
        assertFalse(classes.isEmpty(), "no compiled execution classes found");
        for (Path file : classes) {
            String bytecode = new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1);
            forbidden.forEach(name -> assertFalse(bytecode.contains(name.replace('.', '/')),
                    file + " references " + name));
        }
    }

    private static List<Path> files(Path directory, String suffix) throws IOException {
        try (Stream<Path> listing = Files.list(directory)) {
            return listing.filter(file -> file.toString().endsWith(suffix)).sorted().toList();
        }
    }
}
