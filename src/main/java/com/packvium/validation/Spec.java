package com.packvium.validation;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The request, read independently of the engine's own model. */
final class Spec {
    /** The six axis-aligned exit directions a placement could be slid out through. */
    static final List<String> EXIT_DIRECTIONS = List.of("+x", "-x", "+y", "-y", "+z", "-z");

    private Spec() {
    }

    static Ordered<ItemSpec> items(Object request, String unit) {
        Ordered<ItemSpec> items = new Ordered<>();
        List<?> entries = Json.items(Json.at(request, "items"), "request.items");
        for (int index = 0; index < entries.size(); index++) {
            Object raw = entries.get(index);
            String where = "items[" + index + "]";
            boolean keepUpright = Json.flag(raw, "keep_upright", false, where);
            boolean stackable = Json.flag(raw, "stackable", true, where);
            boolean mustBeOnFloor = Json.flag(raw, "must_be_on_floor", false, where);
            List<?> allowed = allowedRotations(raw, keepUpright);
            if (allowed.isEmpty()) {
                throw MalformedResult.contract(where + ".allowed_rotations must allow at least one rotation after keep_upright");
            }
            Object id = Json.at(raw, "id");
            Object ratio = Json.get(raw, "compression_ratio");
            Object accepted = Json.get(raw, "accepts_stacking_groups");
            ItemSpec spec = new ItemSpec(
                    Json.text(id, "an item id"),
                    Units.dimensions(Json.at(raw, "dimensions"), unit),
                    Units.toTicks(Json.field(raw, "weight", 0L), "g", Units.WEIGHT),
                    Json.field(raw, "quantity", 1L),
                    List.copyOf(allowed),
                    stackable,
                    mustBeOnFloor,
                    measured(raw, "max_top_load", "g", Units.WEIGHT),
                    Units.ratioOf(Json.field(raw, "minimum_support_ratio", 0L)),
                    tagSet(Json.field(raw, "tags", List.of()), "tags"),
                    tagSet(Json.field(raw, "eligible_container_tags", List.of()), "eligible_container_tags"),
                    Json.optionalInteger(Json.get(raw, "max_stacked_items"), "max_stacked_items"),
                    Json.get(raw, "ground_contact_rule"),
                    measured(raw, "nesting_height", unit, Units.LENGTH),
                    tagSet(Json.field(raw, "incompatible_tags", List.of()), "incompatible_tags"),
                    Json.optionalInteger(Json.get(raw, "stop_index"), "stop_index"),
                    Json.get(raw, "value"),
                    Json.get(raw, "shape_type", "rigid_cuboid"),
                    hull(raw, unit),
                    // The solvers' ratio rule, applied once: floor(ratio * 1000000 + 0.5) on the double.
                    ratio == null ? null : ContainerCheck.ratioPpm(Units.ratioOf(ratio)),
                    Json.optionalInteger(Json.get(raw, "max_compression_pressure_kpa"), "max_compression_pressure_kpa"),
                    Json.get(raw, "stacking_group"),
                    Json.truthy(accepted) ? tagSet(accepted, "accepts_stacking_groups") : Set.of());
            items.set(id, spec);
        }
        return items;
    }

    /** A pallet's deck inside its solving frame, or null without an overhang limit. */
    private static ContainerSpec.Deck deck(List<BigInteger> declared, Object limit, String unit) {
        if (limit == null) {
            return null;
        }
        return new ContainerSpec.Deck(Units.toTicks(Json.at(limit, "length"), unit, Units.LENGTH),
                Units.toTicks(Json.at(limit, "width"), unit, Units.LENGTH), declared.get(0), declared.get(1));
    }

    /** A gusseted bag's side or bottom gusset depth in ticks, else 0. */
    private static BigInteger gusset(Object boundary, String name, String unit) {
        if (boundary == null || Json.get(boundary, name) == null) {
            return BigInteger.ZERO;
        }
        return Units.toTicks(Json.at(boundary, name), unit, Units.LENGTH);
    }

    /**
     * The codes an item may be placed in: its list, or the six legacy codes, narrowed to the
     * upright ones under {@code keep_upright}. A signed code counts only on a hull -- the engines
     * refuse it anywhere else -- so a box placed in one reads as a forbidden rotation.
     */
    private static List<?> allowedRotations(Object raw, boolean keepUpright) {
        Object listed = Json.get(raw, "allowed_rotations");
        List<?> rotations = listed == null ? Geometry.BOX_ROTATIONS : Json.items(listed, "allowed_rotations");
        if (!Json.isText(Json.get(raw, "shape_type"), "convex_hull")) {
            rotations = within(rotations, Geometry.BOX_ROTATIONS);
        }
        return keepUpright ? within(rotations, Geometry.UPRIGHT_ROTATIONS) : rotations;
    }

    private static List<?> within(List<?> rotations, List<String> codes) {
        return rotations.stream().filter(code -> codes.stream().anyMatch(known -> Json.equals(known, code))).toList();
    }

    static Ordered<ContainerSpec> containers(Object request, String unit) {
        Ordered<ContainerSpec> containers = new Ordered<>();
        for (Object raw : Json.items(Json.at(request, "containers"), "request.containers")) {
            Object id = Json.at(raw, "id");
            Object outer = Json.get(raw, "outer_dimensions");
            Object machine = Json.get(raw, "made_to_measure");
            Object boundary = Json.get(raw, "deformable_boundary");
            boolean flatBag = boundary != null;
            boolean standing = flatBag && Json.isText(Json.get(boundary, "orientation"), "standing");
            List<BigInteger> declared = Units.dimensions(Json.at(raw, "inner_dimensions"), unit);
            if (standing) {
                declared = List.of(declared.get(1), declared.get(2), declared.get(0));
            }
            ContainerSpec.Deck deck = deck(declared, Json.get(raw, "pallet_overhang_limit"), unit);
            ContainerSpec spec = new ContainerSpec(
                    id,
                    deck == null ? declared : List.of(declared.get(0).add(deck.x().multiply(Exact.TWO)),
                            declared.get(1).add(deck.y().multiply(Exact.TWO)), declared.get(2)),
                    outer == null ? null : Units.dimensions(outer, unit),
                    Json.integer(Json.field(raw, "cost_minor", 0L), "cost_minor"),
                    measured(raw, "max_payload", "g", Units.WEIGHT),
                    Json.optionalInteger(Json.get(raw, "max_items"), "max_items"),
                    Json.optionalInteger(Json.get(raw, "quantity"), "quantity"),
                    obstacles(raw, unit),
                    tagSet(Json.field(raw, "tags", List.of()), "tags"),
                    tagLimits(raw),
                    Units.ratioOf(Json.field(raw, "void_fill_reserve_ratio", 0L)),
                    Units.toTicks(Json.field(raw, "tare_weight", 0L), "g", Units.WEIGHT),
                    axles(raw, unit),
                    measured(raw, "max_stack_density", "g", Units.WEIGHT),
                    Json.get(raw, "rate_table"),
                    accessDirections(raw),
                    flatBag,
                    gusset(boundary, "side_gusset_depth", unit),
                    gusset(boundary, "bottom_gusset_depth", unit),
                    standing,
                    flatBag || machine != null || deck != null,
                    machine == null ? null : machine(machine, unit),
                    deck);
            containers.set(id, spec);
        }
        return containers;
    }

    /** {@code None if raw.get(key) is None else to_ticks(...)}. */
    private static BigInteger measured(Object raw, String key, String unit, Map<String, BigInteger> table) {
        Object value = Json.get(raw, key);
        return value == null ? null : Units.toTicks(value, unit, table);
    }

    /** {@code frozenset(value)} of a request's tag list; the contract's tags are strings. */
    private static Set<String> tagSet(Object value, String what) {
        Set<String> tags = new LinkedHashSet<>();
        for (Object tag : Json.items(value, what)) {
            tags.add(Json.text(tag, what));
        }
        return tags;
    }

    private static List<Vertex> hull(Object raw, String unit) {
        Object declared = Json.get(raw, "hull_vertices");
        if (declared == null) {
            return null;
        }
        List<Vertex> vertices = new ArrayList<>();
        for (Object vertex : Json.items(declared, "hull_vertices")) {
            vertices.add(new Vertex(Units.toTicks(Json.at(vertex, "x"), unit, Units.LENGTH),
                    Units.toTicks(Json.at(vertex, "y"), unit, Units.LENGTH),
                    Units.toTicks(Json.at(vertex, "z"), unit, Units.LENGTH)));
        }
        return vertices;
    }

    private static List<String> accessDirections(Object raw) {
        List<?> declared = Json.items(Json.field(raw, "access_directions", List.of()), "access_directions");
        declared.forEach(Json::hashKey);
        return EXIT_DIRECTIONS.stream().filter(direction -> declared.stream()
                .anyMatch(named -> Json.isText(named, direction))).toList();
    }

    private static List<Cuboid> obstacles(Object raw, String unit) {
        List<Cuboid> boxes = new ArrayList<>();
        for (Object obstacle : Json.items(Json.field(raw, "obstacles", List.of()), "obstacles")) {
            List<Object> components = new ArrayList<>();
            components.add(obstacle);
            components.addAll(Json.items(Json.field(obstacle, "additional_boxes", List.of()), "additional_boxes"));
            for (Object component : components) {
                Object origin = Json.get(component, "origin", Map.of());
                List<BigInteger> sides = Units.dimensions(Json.at(component, "dimensions"), unit);
                boxes.add(new Cuboid(Units.toTicks(Json.get(origin, "x", 0L), unit, Units.LENGTH),
                        Units.toTicks(Json.get(origin, "y", 0L), unit, Units.LENGTH),
                        Units.toTicks(Json.get(origin, "z", 0L), unit, Units.LENGTH),
                        sides.get(0), sides.get(1), sides.get(2)));
            }
        }
        return boxes;
    }

    /** {@code {str(tag): int(limit)}}, sorted by tag as the reference iterates it. */
    private static List<Map.Entry<String, BigInteger>> tagLimits(Object raw) {
        Object declared = Json.field(raw, "tag_limits", Map.of());
        if (!Json.isDict(declared)) {
            throw MalformedResult.shape("tag_limits must be an object");
        }
        List<Map.Entry<String, BigInteger>> limits = new ArrayList<>();
        for (Map.Entry<?, ?> entry : Json.dict(declared).entrySet()) {
            limits.add(Map.entry(String.valueOf(entry.getKey()), Json.pyInt(entry.getValue(), "tag_limits")));
        }
        limits.sort((left, right) -> Json.compare(left.getKey(), right.getKey()));
        return limits;
    }

    private static List<BigInteger[]> axles(Object raw, String unit) {
        Object declared = Json.get(raw, "axles");
        if (declared == null) {
            return null;
        }
        List<BigInteger[]> axles = new ArrayList<>();
        for (Object axle : Json.items(declared, "axles")) {
            axles.add(new BigInteger[] {Units.toTicks(Json.at(axle, "position"), unit, Units.LENGTH),
                measured(axle, "max_load", "g", Units.WEIGHT)});
        }
        return axles;
    }

    private static MachineSpec machine(Object raw, String unit) {
        Object price = Json.get(raw, "cost_per_square_metre_minor");
        Object tare = Json.get(raw, "tare_per_square_metre");
        return new MachineSpec(sides(raw, "minimum", unit), sides(raw, "increment", unit),
                Json.truthy(price) ? Json.integer(price, "cost_per_square_metre_minor") : BigInteger.ZERO,
                tare == null ? BigInteger.ZERO : Units.toTicks(tare, "g", Units.WEIGHT),
                sides(raw, "outer_allowance", unit));
    }

    private static List<BigInteger> sides(Object raw, String name, String unit) {
        Object value = Json.get(raw, name);
        return value == null ? List.of(BigInteger.ZERO, BigInteger.ZERO, BigInteger.ZERO) : Units.dimensions(value, unit);
    }
}
