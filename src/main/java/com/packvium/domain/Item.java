package com.packvium.domain;

import com.packvium.support.ObjectRefusal;
import com.packvium.support.PythonRepr;
import com.packvium.unit.Length;
import com.packvium.unit.Weight;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public record Item(
        String id,
        Dimensions dimensions,
        Weight weight,
        long quantity,
        List<Rotation> allowedRotations,
        boolean keepUpright,
        boolean stackable,
        boolean mustBeOnFloor,
        Optional<Weight> maxTopLoad,
        double minimumSupportRatio,
        Optional<String> groundContactRule,
        Optional<String> group,
        List<String> tags,
        List<String> incompatibleTags,
        long priority,
        Map<String, Object> metadata,
        Optional<Long> maxStackedItems,
        List<String> eligibleContainerTags,
        Optional<Length> nestingHeight,
        Optional<Long> stopIndex,
        Optional<Long> value,
        ShapeType shapeType,
        Optional<List<Vertex>> hullVertices,
        Optional<Long> compressionRatioPpm,
        Optional<Long> maxCompressionPressureKpa,
        Optional<String> stackingGroup,
        List<String> acceptsStackingGroups) {

    /**
     * The largest {@code stop_index} every engine can carry identically. JavaScript holds
     * numbers as doubles, so two consecutive stops above 2^53 - 1 would become one number there.
     */
    public static final long MAX_EXACT_STOP_INDEX = 9_007_199_254_740_991L;

    public static final List<String> GROUND_CONTACT_RULES = List.of("free", "covered", "single", "multiple");

    public Item {
        tags = Immutables.distinct(tags);
        incompatibleTags = Immutables.distinct(incompatibleTags);
        eligibleContainerTags = Immutables.distinct(eligibleContainerTags);
        // Which stacking class this item belongs to, and which classes it may carry directly on
        // its top face. An empty list is unconstrained, like tags; a non-empty one is
        // closed, so an item with no class rests on no constrained item.
        acceptsStackingGroups = Immutables.distinct(acceptsStackingGroups);
        metadata = Immutables.orderedMap(metadata);
        requireScalarRules(id, quantity, minimumSupportRatio, maxStackedItems, groundContactRule);
        requireRouteAndValue(dimensions, nestingHeight, stopIndex, value);
        allowedRotations = admitRotations(allowedRotations, keepUpright, shapeType);
        hullVertices = admitShape(shapeType, hullVertices, compressionRatioPpm, maxCompressionPressureKpa,
                dimensions, nestingHeight);
    }

    public static Builder builder(String id, Dimensions dimensions) {
        return new Builder(id, dimensions);
    }

    /**
     * Whether what rests on this item can change a verdict: it refuses load, or -- when
     * compressible -- yields to it.
     */
    public boolean isStackSensitive() {
        // A stacking group alone does not count: such an item is refused only by a constrained
        // item beneath it, which already switched the graph on.
        return !stackable || !acceptsStackingGroups.isEmpty() || maxTopLoad.isPresent()
                || maxStackedItems.isPresent() || maxCompressionPressureKpa.isPresent();
    }

    /** Whether an item of {@code upperGroup} may rest directly on this one, ignoring stackable. */
    public boolean acceptsStackingGroup(Optional<String> upperGroup) {
        return acceptsStackingGroups.isEmpty()
                || upperGroup.isPresent() && acceptsStackingGroups.contains(upperGroup.get());
    }

    /** Whether a column of this one item type passes every stacking edge. */
    public boolean carriesItself() {
        return stackable && acceptsStackingGroup(stackingGroup);
    }

    public List<ItemInstance> instances() {
        List<ItemInstance> copies = new ArrayList<>();
        for (long sequence = 1; sequence <= quantity; sequence++) {
            copies.add(new ItemInstance(this, sequence));
        }
        return List.copyOf(copies);
    }

    private static void requireScalarRules(String id, long quantity, double minimumSupportRatio,
            Optional<Long> maxStackedItems, Optional<String> groundContactRule) {
        if (id.isEmpty()) {
            throw new ObjectRefusal("invalid_value", "item id is required");
        }
        if (quantity <= 0) {
            throw new ObjectRefusal("below_minimum", "item quantity must be positive");
        }
        if (!ObjectRefusal.isRatio(minimumSupportRatio)) {
            throw ObjectRefusal.ratio(minimumSupportRatio, "minimum_support_ratio must be between 0 and 1");
        }
        if (maxStackedItems.isPresent() && maxStackedItems.get() < 1) {
            throw new ObjectRefusal("below_minimum", "max_stacked_items must be at least 1");
        }
        if (groundContactRule.isPresent() && !GROUND_CONTACT_RULES.contains(groundContactRule.get())) {
            throw new ObjectRefusal("not_allowed", "ground_contact_rule must be one of "
                    + PythonRepr.strings(GROUND_CONTACT_RULES.stream().sorted().toList()));
        }
    }

    private static void requireRouteAndValue(Dimensions dimensions, Optional<Length> nestingHeight,
            Optional<Long> stopIndex, Optional<Long> value) {
        if (nestingHeight.isPresent() && nestingHeight.get().ticks() >= dimensions.height().ticks()) {
            throw new ObjectRefusal("invalid_value",
                    "nesting_height must be at least zero and strictly less than the item's own height");
        }
        if (stopIndex.isPresent() && (stopIndex.get() < 0 || stopIndex.get() > MAX_EXACT_STOP_INDEX)) {
            throw new ObjectRefusal(stopIndex.get() < 0 ? "below_minimum" : "above_maximum",
                    "stop_index must be a non-negative safe integer");
        }
        if (value.isPresent() && value.get() < 0) {
            throw new ObjectRefusal("below_minimum", "value must be non-negative");
        }
    }

    /** A signed code is a hull's alone; {@code keep_upright} keeps the codes that leave z on {@code +H}. */
    private static List<Rotation> admitRotations(List<Rotation> allowed, boolean keepUpright, ShapeType shape) {
        if (shape != ShapeType.CONVEX_HULL && allowed.stream().anyMatch(Rotation::isSigned)) {
            throw new ObjectRefusal("invalid_value", Rotation.SIGNED_CODE_NEEDS_A_HULL);
        }
        List<Rotation> admitted = keepUpright
                ? allowed.stream().filter(Rotation::isUpright).toList()
                : List.copyOf(allowed);
        if (admitted.isEmpty()) {
            throw new ObjectRefusal("invalid_value", "at least one rotation must be allowed");
        }
        return admitted;
    }

    /**
     * Admit this item's shape, or refuse it with the reason. Each shape field belongs
     * to exactly one shape; one set against the wrong shape is refused rather than ignored,
     * because a compression_ratio silently dropped on a convex_hull reads as an item packed to
     * limits it never had.
     */
    private static Optional<List<Vertex>> admitShape(ShapeType shapeType, Optional<List<Vertex>> hullVertices,
            Optional<Long> ratioPpm, Optional<Long> limitKpa, Dimensions dimensions,
            Optional<Length> nestingHeight) {
        // First, so an oversized hull is refused before any per-vertex work runs.
        hullVertices.ifPresent(vertices -> HullShape.admitVertexCount(vertices.size()));
        // The value's own floor first, as the JSON rules check it before the shape.
        if (limitKpa.isPresent() && limitKpa.get() < 0) {
            throw new ObjectRefusal("below_minimum", "max_compression_pressure_kpa cannot be negative");
        }
        for (Map.Entry<String, Boolean> field : foreignFields(shapeType, hullVertices, ratioPpm, limitKpa).entrySet()) {
            if (field.getValue()) {
                throw new ObjectRefusal("invalid_value",
                        field.getKey() + " is not part of a " + shapeType.wireName() + " item");
            }
        }
        // Both rewrite occupied height; choosing an order silently would give each engine its own
        // contract, so the interaction is refused until a task defines it.
        if (nestingHeight.isPresent() && shapeType != ShapeType.RIGID_CUBOID) {
            throw new ObjectRefusal("invalid_value",
                    "nesting_height with shape_type " + shapeType.wireName() + " is not supported yet");
        }
        return switch (shapeType) {
            case CONVEX_HULL -> Optional.of(admitHull(hullVertices, dimensions));
            case COMPRESSIBLE -> {
                admitCompression(ratioPpm, limitKpa);
                yield hullVertices;
            }
            case RIGID_CUBOID -> hullVertices;
        };
    }

    private static Map<String, Boolean> foreignFields(ShapeType shapeType, Optional<List<Vertex>> hullVertices,
            Optional<Long> ratioPpm, Optional<Long> limitKpa) {
        Map<String, Boolean> foreign = new LinkedHashMap<>();
        if (shapeType != ShapeType.CONVEX_HULL) {
            foreign.put("hull_vertices", hullVertices.isPresent());
        }
        if (shapeType != ShapeType.COMPRESSIBLE) {
            foreign.put("compression_ratio_ppm", ratioPpm.isPresent());
            foreign.put("max_compression_pressure_kpa", limitKpa.isPresent());
        }
        return foreign;
    }

    private static List<Vertex> admitHull(Optional<List<Vertex>> hullVertices, Dimensions dimensions) {
        List<Vertex> vertices = HullShape.validate(hullVertices.orElseThrow(
                () -> new ObjectRefusal("invalid_value", "a convex_hull item requires hull_vertices")));
        Vertex[] extent = HullShape.boundingExtent(vertices);
        long[] declared = {dimensions.length().ticks(), dimensions.width().ticks(), dimensions.height().ticks()};
        for (int axis = 0; axis < 3; axis++) {
            // `dimensions` stays the broad phase and the candidate envelope, so a hull poking out
            // of it would be collision-tested against space the solver never reserved.
            if (extent[1].component(axis) - extent[0].component(axis) > declared[axis]) {
                throw new ObjectRefusal("invalid_value", "hull_vertices span " + PythonRepr.integers(List.of(
                        extent[1].x() - extent[0].x(), extent[1].y() - extent[0].y(), extent[1].z() - extent[0].z()))
                        + " does not fit inside dimensions " + PythonRepr.integers(List.of(declared[0], declared[1],
                        declared[2])));
            }
        }
        return vertices;
    }

    private static void admitCompression(Optional<Long> ratioPpm, Optional<Long> limitKpa) {
        if (ratioPpm.isEmpty() || limitKpa.isEmpty()) {
            throw new ObjectRefusal("invalid_value",
                    "a compressible item requires both compression_ratio and max_compression_pressure_kpa");
        }
        if (ratioPpm.get() < 0 || ratioPpm.get() > Compression.PPM) {
            throw new ObjectRefusal("invalid_value", "compression_ratio must be between zero and one");
        }
    }

    public static final class Builder {
        private final String id;
        private final Dimensions dimensions;
        private Weight weight = Weight.ZERO;
        private long quantity = 1;
        private List<Rotation> allowedRotations = Rotation.all();
        private boolean keepUpright;
        private boolean stackable = true;
        private boolean mustBeOnFloor;
        private Weight maxTopLoad;
        private double minimumSupportRatio;
        private String groundContactRule;
        private String group;
        private List<String> tags = List.of();
        private List<String> incompatibleTags = List.of();
        private long priority;
        private Map<String, Object> metadata = Map.of();
        private Long maxStackedItems;
        private List<String> eligibleContainerTags = List.of();
        private Length nestingHeight;
        private Long stopIndex;
        private Long value;
        private ShapeType shapeType = ShapeType.RIGID_CUBOID;
        private List<Vertex> hullVertices;
        private Long compressionRatioPpm;
        private Long maxCompressionPressureKpa;
        private String stackingGroup;
        private List<String> acceptsStackingGroups = List.of();

        private Builder(String id, Dimensions dimensions) {
            this.id = id;
            this.dimensions = dimensions;
        }

        public Builder weight(Weight value) {
            weight = value;
            return this;
        }

        public Builder quantity(long value) {
            quantity = value;
            return this;
        }

        public Builder allowedRotations(List<Rotation> value) {
            allowedRotations = value;
            return this;
        }

        public Builder keepUpright(boolean value) {
            keepUpright = value;
            return this;
        }

        public Builder stackable(boolean value) {
            stackable = value;
            return this;
        }

        public Builder mustBeOnFloor(boolean value) {
            mustBeOnFloor = value;
            return this;
        }

        public Builder maxTopLoad(Weight value) {
            maxTopLoad = value;
            return this;
        }

        public Builder minimumSupportRatio(double value) {
            minimumSupportRatio = value;
            return this;
        }

        public Builder groundContactRule(String value) {
            groundContactRule = value;
            return this;
        }

        public Builder group(String value) {
            group = value;
            return this;
        }

        public Builder tags(List<String> value) {
            tags = value;
            return this;
        }

        public Builder incompatibleTags(List<String> value) {
            incompatibleTags = value;
            return this;
        }

        public Builder priority(long value) {
            priority = value;
            return this;
        }

        public Builder metadata(Map<String, Object> value) {
            metadata = value;
            return this;
        }

        public Builder maxStackedItems(Long value) {
            maxStackedItems = value;
            return this;
        }

        public Builder eligibleContainerTags(List<String> value) {
            eligibleContainerTags = value;
            return this;
        }

        public Builder nestingHeight(Length value) {
            nestingHeight = value;
            return this;
        }

        public Builder stopIndex(Long value) {
            stopIndex = value;
            return this;
        }

        public Builder value(Long worth) {
            value = worth;
            return this;
        }

        public Builder shapeType(ShapeType value) {
            shapeType = value;
            return this;
        }

        public Builder hullVertices(List<Vertex> value) {
            hullVertices = value;
            return this;
        }

        public Builder compressionRatioPpm(Long value) {
            compressionRatioPpm = value;
            return this;
        }

        public Builder maxCompressionPressureKpa(Long value) {
            maxCompressionPressureKpa = value;
            return this;
        }

        public Builder stackingGroup(String value) {
            stackingGroup = value;
            return this;
        }

        public Builder acceptsStackingGroups(List<String> value) {
            acceptsStackingGroups = value;
            return this;
        }

        public Item build() {
            return new Item(id, dimensions, weight, quantity, allowedRotations, keepUpright, stackable,
                    mustBeOnFloor, Optional.ofNullable(maxTopLoad), minimumSupportRatio,
                    Optional.ofNullable(groundContactRule), Optional.ofNullable(group), tags, incompatibleTags,
                    priority, metadata, Optional.ofNullable(maxStackedItems), eligibleContainerTags,
                    Optional.ofNullable(nestingHeight), Optional.ofNullable(stopIndex), Optional.ofNullable(value),
                    shapeType, Optional.ofNullable(hullVertices), Optional.ofNullable(compressionRatioPpm),
                    Optional.ofNullable(maxCompressionPressureKpa), Optional.ofNullable(stackingGroup),
                    acceptsStackingGroups);
        }
    }
}
