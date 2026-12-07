package com.packvium.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.packvium.serialization.InvalidRequestException;
import com.packvium.serialization.JsonReader;
import com.packvium.serialization.RequestPacker;
import com.packvium.unit.Length;
import com.packvium.validation.FixedPlacementException;
import com.packvium.validation.ResultIssue;
import com.packvium.validation.ResultValidator;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

/**
 * Bottom gussets, lying flat or standing, admitted by the two loops of film. The loops are checked
 * against the rule's own algebra, and the packs against what the reference engines answer.
 */
class BottomGussetTest {
    private static final String ROD = """
            "id": "rod", "allowed_rotations": ["LWH"],
            "dimensions": {"length": "300", "width": "100", "height": "20"}""";
    private static final String BOTTLE = """
            "id": "bottle", "allowed_rotations": ["LWH"],
            "dimensions": {"length": "50", "width": "50", "height": "150"}""";
    private static final String STANDING = """
            {"kind": "gusseted_bag", "bottom_gusset_depth": "60", "orientation": "standing"}""";

    @Test
    void theLoopsAreTheRuleOfEitherFrame() {
        // A fixed linear walk, not a random one: determinism is the suite's own rule too.
        for (int seed = 0; seed < 60; seed++) {
            long length = 2 + (seed * 7L) % 39;
            long width = 2 + (seed * 11L) % 39;
            long side = (seed * 5L) % (width + 1);
            long bottom = 1 + (seed * 13L) % (2 * length);
            boolean standing = seed % 2 == 1;
            Girth girth = FlatBag.girthFor(length, width, side, bottom, standing);
            for (int step = 0; step < 80; step++) {
                long a = (seed + step * 3L) % 41;
                long b = (seed * 2L + step * 5L) % 41;
                long c = (seed * 3L + step * 7L) % 41;
                boolean expected = standing
                        ? a + b <= width + side && 2 * (b + c) <= 2 * length + bottom
                        : 2 * (a + c) <= 2 * length + bottom && b + c <= width + side;
                assertEquals(expected, girth.admits(new Sides(a, b, c)), "seed " + seed + ", step " + step);
            }
        }
    }

    /**
     * A 300 mm rod 20 mm thick fills the flat length, so a + c = 320 is past 300 lying flat; a 40 mm
     * bottom gusset makes the loop 2L + K = 640 = 2(a + c), and equality fits.
     */
    @Test
    void aBottomGussetAdmitsARodTheFlatLengthRefuses() {
        assertEquals("no_compatible_container_dimensions",
                firstUnpackedReason(pack(request("{\"kind\": \"gusseted_bag\", \"side_gusset_depth\": \"10\"}", ROD, 1))));
        assertEquals(List.of(),
                pack(request("{\"kind\": \"gusseted_bag\", \"bottom_gusset_depth\": \"40\"}", ROD, 1))
                        .get("unpacked_items"));
        long justShort = ticks(40) - 1;
        assertEquals("no_compatible_container_dimensions", firstUnpackedReason(pack(request(
                "{\"kind\": \"gusseted_bag\", \"bottom_gusset_depth\": {\"value\": \"" + justShort
                        + "\", \"unit\": \"ticks\"}}", ROD, 1))));
    }

    /**
     * Standing, the 300 x 150 x 100 pouch is a 150 x 100 x 300 frame. Two bottles stand side by side
     * (a + b = 150 = W + G); a third beside them breaks the loop round the section, and one on top
     * breaks the loop down the bag, 2(b + c) = 700 against 660.
     */
    @Test
    void aStandingPouchPacksInItsTurnedFrameAndTheValidatorAgrees() {
        Object standing = request(STANDING, BOTTLE, 3);
        Map<String, Object> result = pack(standing);
        Map<?, ?> packed = (Map<?, ?>) ((List<?>) result.get("containers")).get(0);
        assertEquals(2, ((List<?>) packed.get("placements")).size());
        assertEquals(1, ((List<?>) result.get("unpacked_items")).size());
        assertEquals(List.of("50", "100", "150"), values(packed.get("achieved_dimensions")));
        assertEquals(List.of("300", "150", "100"), values(packed.get("inner_dimensions")));
        assertEquals(List.of(), ResultValidator.validate(standing, result));
    }

    /** The same two bottles against a pouch 1 mm narrower: a + b = 150 against W = 149. */
    @Test
    void theValidatorRefusesAStandingPackagePastItsLoop() {
        Map<String, Object> result = pack(request(STANDING, BOTTLE, 2));
        Object narrower = request(STANDING, BOTTLE, 2, "149", "");
        List<ResultIssue> girth = ResultValidator.validate(narrower, result).stream()
                .filter(issue -> issue.code().equals("bag_girth_exceeded")).toList();
        assertEquals(List.of(new ResultIssue("bag_girth_exceeded", "pouch#1: b + c = 4000000, a + b = 2400000, "
                + "standing, length 4800000, width 2384000, bottom gusset 960000")), girth);
    }

    @Test
    void aStandingFixedSetPastItsLoopCannotHold() {
        String fixed = """
                , "fixed_placements": [
                  {"item_type": "bottle", "container_type": "pouch", "orientation": "LWH",
                   "position": {"x": "0", "y": "0", "z": "0"}},
                  {"item_type": "bottle", "container_type": "pouch", "orientation": "LWH",
                   "position": {"x": "0", "y": "50", "z": "0"}}]""";
        FixedPlacementException refused = assertThrows(FixedPlacementException.class,
                () -> pack(request(STANDING, BOTTLE, 2, "149", fixed)));
        assertEquals("invalid_fixed_placement: bag_girth_exceeded: pouch#1", refused.getMessage());
    }

    @Test
    void theStandingFrameTurnsOnceAndDeclaresTheBagAsGiven() {
        Dimensions declared = Dimensions.mm(300, 150, 100);
        Container bag = Container.builder("pouch", declared).deformableBoundary("gusseted_bag")
                .bottomGussetDepth(Length.mm(60)).bagOrientation("standing").build();
        Container frame = PalletOverhang.solvingFrame(bag);
        assertEquals(Dimensions.mm(150, 100, 300), frame.innerDimensions());
        assertEquals(declared, frame.declaredInner());
        assertSame(frame, PalletOverhang.solvingFrame(frame));
        assertEquals(FlatBag.girthFor(ticks(300), ticks(150), 0, ticks(60), true), frame.girth().orElseThrow());
        assertEquals(new Girth(0, 2, 2 * ticks(300) + ticks(60), 1, 2, ticks(150)), bag.girth().orElseThrow());
    }

    @Test
    void theObjectApiRefusesWhatTheJsonPathRefuses() {
        List<Map.Entry<UnaryOperator<Container.Builder>, List<String>>> cases = List.of(
                Map.entry(builder -> builder,
                        List.of("missing_field", "a gusseted_bag requires side_gusset_depth")),
                Map.entry(builder -> builder.bottomGussetDepth(new Length(ticks(600) + 1)),
                        List.of("invalid_value", "bottom_gusset_depth exceeds twice inner_dimensions length")),
                Map.entry(builder -> builder.bottomGussetDepth(new Length(0)),
                        List.of("invalid_value", "bottom_gusset_depth must be positive")),
                Map.entry(builder -> builder.sideGussetDepth(Length.mm(10)).bagOrientation("standing"),
                        List.of("missing_field", "bottom_gusset_depth is required when orientation is standing")),
                Map.entry(builder -> builder.bottomGussetDepth(Length.mm(10)).bagOrientation("upright"),
                        List.of("not_allowed", "orientation must be one of ['flat', 'standing']")));
        for (Map.Entry<UnaryOperator<Container.Builder>, List<String>> entry : cases) {
            InvalidRequestException refused = assertThrows(InvalidRequestException.class, () -> entry.getKey()
                    .apply(Container.builder("pouch", Dimensions.mm(300, 150, 100)).deformableBoundary("gusseted_bag"))
                    .build());
            assertEquals(entry.getValue(), List.of(refused.reason(), refused.detail()));
        }
    }

    @Test
    void aRigidBoxOrFlatBagRefusesTheGussetedFields() {
        List<UnaryOperator<Container.Builder>> fields = List.of(builder -> builder.bottomGussetDepth(Length.mm(10)),
                builder -> builder.bagOrientation("standing"));
        for (UnaryOperator<Container.Builder> field : fields) {
            assertEquals("not_allowed", assertThrows(InvalidRequestException.class,
                    () -> field.apply(Container.builder("box", Dimensions.mm(300, 150, 100))).build()).reason());
            assertEquals("not_allowed", assertThrows(InvalidRequestException.class,
                    () -> field.apply(Container.builder("box", Dimensions.mm(300, 150, 100))
                            .deformableBoundary("flat_bag")).build()).reason());
        }
    }

    @Test
    void theJsonPathRefusesAStandingBagWithoutABottomGusset() {
        InvalidRequestException refused = assertThrows(InvalidRequestException.class, () -> pack(request(
                "{\"kind\": \"gusseted_bag\", \"side_gusset_depth\": \"10\", \"orientation\": \"standing\"}", BOTTLE, 1)));
        assertEquals(List.of("missing_field", "/containers/0/deformable_boundary/bottom_gusset_depth"),
                List.of(refused.reason(), refused.field()));
    }

    private static long ticks(long millimetres) {
        return Length.mm(millimetres).ticks();
    }

    private static Map<String, Object> pack(Object request) {
        return RequestPacker.pack(request);
    }

    private static String firstUnpackedReason(Map<String, Object> result) {
        return (String) ((Map<?, ?>) ((List<?>) result.get("unpacked_items")).get(0)).get("reason");
    }

    private static List<String> values(Object dimensions) {
        Map<?, ?> sides = (Map<?, ?>) dimensions;
        return List.of("length", "width", "height").stream()
                .map(side -> (String) ((Map<?, ?>) sides.get(side)).get("value")).toList();
    }

    private static Object request(String boundary, String item, int quantity) {
        return request(boundary, item, quantity, "150", "");
    }

    private static Object request(String boundary, String item, int quantity, String width, String tail) {
        return JsonReader.parse("""
                {"items": [{"quantity": %d, "weight": "300 g", %s}],
                 "containers": [{"id": "pouch", "quantity": 1, "deformable_boundary": %s,
                                 "inner_dimensions": {"length": "300", "width": "%s", "height": "100"}}],
                 "configuration": {"solver_profile": "fast", "time_limit_ms": 60000,
                                   "effort_budget": {"max_search_nodes": 100000}}%s}"""
                .formatted(quantity, item, boundary, width, tail));
    }
}
