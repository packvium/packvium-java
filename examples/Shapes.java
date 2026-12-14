import com.packvium.domain.Rotation;
import com.packvium.serialization.RequestPacker;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Shapes: when an item is not its box.
 *
 * <p>Run it:
 *
 * <pre>
 *     java -cp target/packvium-1.13.0.jar examples/Shapes.java
 * </pre>
 *
 * <p>Every other example treats an item as the box it declares. That is the default and it is
 * right for almost everything, because a carton <em>is</em> a cuboid. Two kinds of goods are
 * not: a moulded or tapered part that leaves a usable void beside it, and a soft one that gives
 * way under whatever is stacked on it.
 *
 * <p>{@code shape_type} narrows the box in one direction each -- {@code convex_hull} in space,
 * {@code compressible} in height under load -- and neither is ever inferred. An engine that
 * quietly packed a hull as its bounding box would return a plan that validates and does not
 * physically fit, so the value must be asked for.
 *
 * <p>The last two sections are containers rather than items: a bag whose sides fold out
 * ({@code gusseted_bag}) holds a thicker load than a flat one of the same width, and a pouch with
 * a bottom gusset can stand up on it.
 *
 * <p>All of it is written here through {@code RequestPacker.pack}, the request contract every
 * Packvium engine shares, so the same document runs unchanged against every Packvium engine.
 */
public final class Shapes {
    // ------------------------------------------------------------------ convex_hull
    //
    // Two triangular prisms, each cut from the same 100 mm cube along the diagonal. Their
    // bounding boxes are identical and fill the crate on their own, so as cuboids the second one
    // has nowhere to go. As hulls they are complementary halves and share the crate exactly --
    // the collision test is an exact integer separating-axis test on the vertices, not a box
    // overlap.
    //
    // The hull is given in the item's own coordinates, in the request's length unit, and must
    // fit inside the declared dimensions. It is not a replacement for them: the box still bounds
    // the item, the hull only says how much of that box is solid.

    private static final List<Map<String, String>> LOWER_WEDGE = List.of(
            vertex("0", "0", "0"), vertex("100", "0", "0"),
            vertex("0", "100", "0"), vertex("0", "0", "100"),
            vertex("100", "0", "100"), vertex("0", "100", "100"));
    private static final List<Map<String, String>> UPPER_WEDGE = List.of(
            vertex("100", "100", "0"), vertex("100", "0", "0"),
            vertex("0", "100", "0"), vertex("100", "100", "100"),
            vertex("100", "0", "100"), vertex("0", "100", "100"));

    private static final Map<String, String> CUBE = Map.of("length", "100", "width", "100", "height", "100");

    public static void main(String[] arguments) {
        System.out.print("convex_hull -- two complementary wedges cut from one cube\n");
        summarise("as cuboids", request(
                List.of(wedge("wedge-lower"), wedge("wedge-upper")),
                crate("100", "100", "100")));
        summarise("as hulls", request(
                List.of(wedge("wedge-lower", LOWER_WEDGE), wedge("wedge-upper", UPPER_WEDGE)),
                crate("100", "100", "100")));

        // One crate instead of two, for the same goods and the same crate. Nothing about the
        // request changed except the claim that the items are wedges rather than blocks.

        // The crate is 100x100x200 and the two items are 100 mm cubes, so rigidly they fill it
        // exactly and nothing is unused. Under 101 kg the cushion gives up part of its quarter,
        // the pair still ships as one stack, and the volume it stopped occupying shows up as
        // unused. One more kilogram crosses 100 kPa over the cushion's 0.01 m^2 face: the stack
        // is refused, the brick opens a second crate, and half of each crate is empty.
        System.out.print("\ncompressible -- a cushion that yields to the load above it\n");
        load("brick 101 kg", 101);
        load("brick 102 kg", 102);

        // Both shapes are refused rather than approximated wherever an engine cannot honour them
        // exactly -- a hull on a route, a hull under a configured clearance, a compressible item
        // with `nesting_height`. A wrong answer that validates is worse than a refusal that does
        // not, which is the whole reason these are opt-in.

        System.out.print("\nconvex_hull -- two copies of one wedge\n");
        summarise("six rotations", twoCopies(List.of()));
        List<String> everyRotation = Rotation.every().stream().map(Rotation::code).toList();
        summarise("all 24 rotations", twoCopies(everyRotation));
        System.out.printf("  %-22s %s\n", "orientations used", orientations(twoCopies(everyRotation)));

        System.out.print("\ndeformable_boundary -- one pouch, flat and gusseted\n");
        summarise("flat_bag", pouch(Map.of("kind", "flat_bag")));
        summarise("gusseted_bag, 25 mm", pouch(Map.of("kind", "gusseted_bag", "side_gusset_depth", "25")));

        System.out.print("\nbottom_gusset_depth: one pouch, lying flat and standing\n");
        stand("flat, 60 mm gusset", Map.of("kind", "gusseted_bag", "bottom_gusset_depth", "60"));
        stand("standing, 60 mm gusset",
                Map.of("kind", "gusseted_bag", "bottom_gusset_depth", "60", "orientation", "standing"));
    }

    // -------------------------------------------------------- 24 rotations for a hull
    //
    // The two wedges above are mirror images of each other, so the six rotations a box knows --
    // each one a permutation of the axes -- can turn the lower wedge into the upper one. Two
    // *copies of the same wedge* are a different problem: the second copy must be turned half a
    // revolution about the vertical axis to meet the first along the diagonal, and that is a
    // signed rotation, `-L-W+H`, which no permutation of the axes reaches.
    //
    // A `convex_hull` item may list all 24 proper rotations of a cube. The six legacy codes keep
    // their names and stay the default list, so a request that names no signed code is answered
    // exactly as before; a signed code on anything but a hull is refused.

    /** Two copies of the lower wedge; an empty list keeps the default rotations. */
    private static Map<String, Object> twoCopies(List<String> rotations) {
        Map<String, Object> item = wedge("wedge", LOWER_WEDGE);
        item.put("quantity", 2L);
        if (!rotations.isEmpty()) {
            item.put("allowed_rotations", rotations);
        }
        return request(List.of(item), crate("100", "100", "100"));
    }

    private static String orientations(Map<String, Object> request) {
        List<?> containers = (List<?>) RequestPacker.pack(request).get("containers");
        return containers.stream().flatMap(container -> placements(container).stream())
                .map(placement -> String.valueOf(((Map<?, ?>) placement).get("orientation")))
                .collect(Collectors.joining(", "));
    }

    // ------------------------------------------------------------------ gusseted bags
    //
    // A flat bag (`deformable_boundary.kind: flat_bag`) is a pouch with no sides: whatever goes in
    // pushes its two faces apart, and the bag's width pays for that thickness. Its rule is
    // `b + c <= W` -- the load's width plus its thickness within the bag's flat width. A gusseted
    // bag folds extra material into its sides, `side_gusset_depth` of it, so the same rule reads
    // `b + c <= W + G`. Everything else about the bag is the flat bag's.
    //
    // The books are 100 mm wide and 20 mm thick, and the pouch is 150 mm wide. Flat, it holds
    // 50 mm of thickness, so two books; a 25 mm gusset lets it hold 75 mm, so three.

    private static Map<String, Object> pouch(Map<String, String> boundary) {
        Map<String, Object> book = Map.of("id", "book", "quantity", 4L, "weight", "300 g",
                "allowed_rotations", List.of("LWH"),
                "dimensions", Map.of("length", "200", "width", "100", "height", "20"));
        return request(List.of(book), List.of(Map.of("id", "pouch", "quantity", 1L, "deformable_boundary", boundary,
                "inner_dimensions", Map.of("length", "300", "width", "150", "height", "100"))));
    }

    // ------------------------------------------------------------------ a standing pouch
    //
    // A bottom gusset is one panel of depth K folded into the closed end of the bag. Opened, it
    // lets the pouch stand on it: `"orientation": "standing"` inside `deformable_boundary`. On the
    // typed `Container` the same two facts are `bottomGussetDepth` and `bagOrientation`. Standing
    // needs a bottom gusset, so one without it is refused.
    //
    // Standing turns the frame. The bag's length becomes the vertical axis, so the solving frame
    // is W x H x L: x across the bag's width, y through its depth, z up the bag. Two loops of film
    // bound the load: `a + b <= W + G` round the section, and `2(b + c) <= 2L + K` down the front,
    // across the bottom and up the back.
    //
    // The bottles are 150 mm tall and may only stand upright (`LWH`). Lying flat, the pouch is
    // 100 mm thick, so no rotation they allow fits, and each is refused as `rotation_restricted`.
    // Standing, the pouch is 300 mm tall. Two bottles fill its 150 mm section (50 + 100); a third
    // would need 200.

    private static Map<String, Object> bottles(Map<String, String> boundary) {
        Map<String, Object> bottle = Map.of("id", "bottle", "quantity", 3L, "weight", "300 g",
                "allowed_rotations", List.of("LWH"),
                "dimensions", Map.of("length", "50", "width", "50", "height", "150"));
        return request(List.of(bottle), List.of(Map.of("id", "pouch", "quantity", 1L, "deformable_boundary", boundary,
                "inner_dimensions", Map.of("length", "300", "width", "150", "height", "100"))));
    }

    /** One pouch: how many it took, what was refused and why, and the size it stands at. */
    private static void stand(String label, Map<String, String> boundary) {
        Map<String, Object> result = RequestPacker.pack(bottles(boundary));
        List<?> containers = (List<?>) result.get("containers");
        List<?> refused = (List<?>) result.get("unpacked_items");
        // Each reason once, sorted, so the line is the same on every run.
        String reasons = refused.stream().map(unpacked -> "'" + ((Map<?, ?>) unpacked).get("reason") + "'")
                .distinct().sorted().collect(Collectors.joining(", ", "[", "]"));
        System.out.printf("  %-22s %d pouch(es), %d refused %s\n", label, containers.size(), refused.size(), reasons);
        // `achieved_dimensions` is the parcel as it stands, in the standing frame: what a carrier
        // measures, and what dimensional weight is billed on.
        for (Object container : containers) {
            Map<?, ?> achieved = (Map<?, ?>) ((Map<?, ?>) container).get("achieved_dimensions");
            System.out.printf("  %-22s achieved %s x %s x %s mm (across, deep, tall)\n", "",
                    measure(achieved, "length"), measure(achieved, "width"), measure(achieved, "height"));
        }
    }

    private static Object measure(Map<?, ?> measures, String key) {
        return ((Map<?, ?>) measures.get(key)).get("value");
    }

    private static Map<String, String> vertex(String x, String y, String z) {
        return Map.of("x", x, "y", y, "z", z);
    }

    /**
     * Every solve here carries a safety fuse. An example must not change answer merely because the
     * host was busy: these solves need a fraction of the budget, and the generous wall-clock value
     * only stops a loaded machine cutting the multi-start portfolio short and letting a different
     * start win.
     */
    private static Map<String, Object> request(List<Map<String, Object>> items, List<Map<String, Object>> containers) {
        return Map.of("units", Map.of("length", "mm"), "configuration", Map.of("time_limit_ms", 60_000L),
                "items", items, "containers", containers);
    }

    private static List<Map<String, Object>> crate(String length, String width, String height) {
        return List.of(Map.of("id", "crate",
                "inner_dimensions", Map.of("length", length, "width", width, "height", height)));
    }

    /** A 100 mm, 1 kg cube, declared as a plain cuboid. */
    private static Map<String, Object> wedge(String id) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", id);
        item.put("quantity", 1L);
        item.put("dimensions", CUBE);
        item.put("weight", Map.of("value", "1", "unit", "kg"));
        return item;
    }

    /** The same cube, declared as the solid part of it the vertices enclose. */
    private static Map<String, Object> wedge(String id, List<Map<String, String>> vertices) {
        Map<String, Object> item = wedge(id);
        item.put("shape_type", "convex_hull");
        item.put("hull_vertices", vertices);
        return item;
    }

    /** Run one request and print only what the shape changed: containers and refusals. */
    private static void summarise(String label, Map<String, Object> request) {
        Map<String, Object> result = RequestPacker.pack(request);
        List<?> containers = (List<?>) result.get("containers");
        int placed = containers.stream().mapToInt(container -> placements(container).size()).sum();
        System.out.printf("  %-22s %-10s %d container(s), %d placed, %d refused\n",
                label, result.get("status"), containers.size(), placed,
                ((List<?>) result.get("unpacked_items")).size());
    }

    private static List<?> placements(Object container) {
        return (List<?>) ((Map<?, ?>) container).get("placements");
    }

    // ----------------------------------------------------------------- compressible
    //
    // `compression_ratio` is the fraction of its own height an item may lose when something
    // rests on it -- 0.25 means it can give up a quarter. The mass above it is what decides how
    // much it actually gives, so the occupied height of a compressible item is not a property
    // of the item alone; it depends on what the solver put on top.
    //
    // `max_compression_pressure_kpa` is the other half of the same field. Past that pressure the
    // item is not compressed further, it is crushed, and the load is refused instead.
    //
    // Note `must_be_on_floor` on the cushion. Without it the solver is free to put the brick
    // underneath, nothing bears on the cushion, and the feature never engages -- which is the
    // honest reason the rule is here and not an incidental detail of the example.

    private static Map<String, Object> cushion(long crushKpa) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", "cushion");
        item.put("quantity", 1L);
        item.put("dimensions", CUBE);
        item.put("weight", Map.of("value", "2", "unit", "kg"));
        item.put("must_be_on_floor", true);
        item.put("shape_type", "compressible");
        item.put("compression_ratio", 0.25);
        item.put("max_compression_pressure_kpa", crushKpa);
        return item;
    }

    private static Map<String, Object> brick(long kilograms) {
        return Map.of("id", "brick", "quantity", 1L, "dimensions", CUBE,
                "weight", Map.of("value", Long.toString(kilograms), "unit", "kg"));
    }

    /** One crate, one cushion, one brick -- only the brick's mass changes. */
    private static void load(String label, long kilograms) {
        Map<String, Object> result = RequestPacker.pack(request(
                List.of(cushion(100), brick(kilograms)),
                crate("100", "100", "200")));
        System.out.printf("  %-22s %d container(s), unused volume %d ppm\n",
                label, ((List<?>) result.get("containers")).size(), ((List<?>) result.get("score")).get(3));
    }
}
