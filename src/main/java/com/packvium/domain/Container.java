package com.packvium.domain;

import com.packvium.support.ObjectRefusal;
import com.packvium.support.PythonRepr;
import com.packvium.unit.Length;
import com.packvium.unit.Weight;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public record Container(
        String id,
        Dimensions innerDimensions,
        Optional<Dimensions> outerDimensions,
        Weight tareWeight,
        Optional<Weight> maxPayload,
        long costMinor,
        Optional<Long> quantity,
        List<Obstacle> obstacles,
        List<String> tags,
        Optional<Long> maxItems,
        Map<String, Object> metadata,
        double voidFillReserveRatio,
        Map<String, Long> tagLimits,
        Optional<Weight> maxStackDensity,
        Optional<AxlePair> axles,
        Optional<RateTable> rateTable,
        List<String> accessDirections,
        List<Placement> preloaded,
        Optional<String> deformableBoundary,
        Optional<MadeToMeasure> madeToMeasure,
        Optional<OverhangLimit> palletOverhangLimit,
        Optional<Deck> deck,
        Optional<Length> sideGussetDepth,
        Optional<Length> bottomGussetDepth,
        String bagOrientation,
        boolean uprightFrame) {

    /**
     * {@code accessDirections} are the walls this container can be unloaded through.
     * Empty means the horizontal half of route order is not enforced for it -- not that it is
     * sealed: defaulting to all six would be a different nearly-nothing and would change answers
     * for every caller who never set the field. Canonicalised here because every construction
     * path passes through this constructor.
     *
     * <p>{@code preloaded}: items already in this one container instance before search starts.
     * Set only by the orchestrator, on the instance a request's {@code fixed_placements} name, so
     * every solver's {@code ContainerState} starts from them without knowing they exist; a packed
     * result carries the container with this emptied again.
     *
     * <p>{@code deformableBoundary}: {@code "flat_bag"} makes this a flexible bag whose package
     * conforms to its contents ({@link FlatBag}). {@code madeToMeasure}: cut to measure by
     * an on-demand box machine whose largest box is {@code innerDimensions}; a packed
     * result carries the fabricated box instead.
     *
     * <p>{@code sideGussetDepth}: a {@code "gusseted_bag"}'s side gusset G, which widens its width
     * girth to W + G. {@code bottomGussetDepth}: its bottom gusset K, which lengthens its length
     * girth to 2L + K. That kind declares either or both, and every other container refuses them.
     *
     * <p>{@code bagOrientation}: {@code "flat"} or {@code "standing"}; a gusseted bag with a bottom
     * gusset may stand on it. {@code uprightFrame}: set only by {@link PalletOverhang#solvingFrame},
     * whose {@code innerDimensions} is then the standing W x H x L frame, which
     * {@link #declaredInner} turns back. A frame is never turned twice.
     *
     * <p>{@code palletOverhangLimit}: how far a load may pass this pallet deck's edges
     * ({@link PalletOverhang}). {@code deck}: the deck inside a solving frame, set only by
     * {@link PalletOverhang#solvingFrame}, which widens {@code innerDimensions} to the frame and
     * drops the limit, so a frame is never widened twice.
     */
    public Container {
        preloaded = List.copyOf(preloaded);
        obstacles = List.copyOf(obstacles);
        tags = List.copyOf(tags);
        metadata = Immutables.orderedMap(metadata);
        tagLimits = Immutables.orderedMap(tagLimits);
        if (bagOrientation == null) {
            bagOrientation = FlatBag.FLAT;
        }
        if (id.isEmpty()) {
            throw new ObjectRefusal("invalid_value", "container id is required");
        }
        if (deformableBoundary.isPresent()) {
            // The gussets belong to the bag's own block, which the JSON order reads before the exclusions.
            requireGussetRule(deformableBoundary.get().equals(FlatBag.GUSSETED_BAG),
                    declaredInnerOf(innerDimensions, deck, uprightFrame), sideGussetDepth, bottomGussetDepth,
                    bagOrientation);
            requireBagFields(deformableBoundary.get(), obstacles, axles, accessDirections, maxStackDensity,
                    outerDimensions, voidFillReserveRatio, palletOverhangLimit);
        } else {
            refuseGussetFields(sideGussetDepth, bottomGussetDepth, bagOrientation);
        }
        if (palletOverhangLimit.isPresent()) {
            requirePalletFields(obstacles, axles, accessDirections, voidFillReserveRatio, madeToMeasure);
        }
        madeToMeasure.ifPresent(machine -> machine.admits(Sides.of(innerDimensions)));
        if (quantity.isPresent() && quantity.get() <= 0) {
            throw new ObjectRefusal("below_minimum", "container quantity must be positive");
        }
        if (costMinor < 0) {
            throw new ObjectRefusal("below_minimum", "container cost cannot be negative");
        }
        if (maxItems.isPresent() && maxItems.get() < 1) {
            throw new ObjectRefusal("below_minimum", "container max_items must be at least 1");
        }
        if (!ObjectRefusal.isRatio(voidFillReserveRatio)) {
            throw ObjectRefusal.ratio(voidFillReserveRatio, "void_fill_reserve_ratio must be between 0 and 1");
        }
        if (tagLimits.values().stream().anyMatch(limit -> limit < 1)) {
            throw new ObjectRefusal("below_minimum", "tag_limits must be at least 1");
        }
        if (outerDimensions.isPresent() && !declaredInnerOf(innerDimensions, deck, uprightFrame).fitsInside(outerDimensions.get())) {
            throw new ObjectRefusal("invalid_value", "outer dimensions cannot be smaller than inner dimensions");
        }
        requireObstaclesInside(innerDimensions, obstacles);
        axles.ifPresent(pair -> requireAxlesInside(innerDimensions, pair));
        accessDirections = canonicalDirections(accessDirections);
    }

    /** The same container holding {@code placements} before search. */
    public Container withPreloaded(List<Placement> placements) {
        return new Container(id, innerDimensions, outerDimensions, tareWeight, maxPayload, costMinor, quantity,
                obstacles, tags, maxItems, metadata, voidFillReserveRatio, tagLimits, maxStackDensity, axles,
                rateTable, accessDirections, placements, deformableBoundary, madeToMeasure, palletOverhangLimit, deck,
                sideGussetDepth, bottomGussetDepth, bagOrientation, uprightFrame);
    }

    /**
     * The 1.10 component list: no bottom gusset, lying flat, not a standing frame. Kept so code
     * written against 1.10 still compiles.
     */
    public Container(String id, Dimensions innerDimensions, Optional<Dimensions> outerDimensions, Weight tareWeight,
            Optional<Weight> maxPayload, long costMinor, Optional<Long> quantity, List<Obstacle> obstacles,
            List<String> tags, Optional<Long> maxItems, Map<String, Object> metadata, double voidFillReserveRatio,
            Map<String, Long> tagLimits, Optional<Weight> maxStackDensity, Optional<AxlePair> axles,
            Optional<RateTable> rateTable, List<String> accessDirections, List<Placement> preloaded,
            Optional<String> deformableBoundary, Optional<MadeToMeasure> madeToMeasure,
            Optional<OverhangLimit> palletOverhangLimit, Optional<Deck> deck, Optional<Length> sideGussetDepth) {
        this(id, innerDimensions, outerDimensions, tareWeight, maxPayload, costMinor, quantity, obstacles, tags,
                maxItems, metadata, voidFillReserveRatio, tagLimits, maxStackDensity, axles, rateTable,
                accessDirections, preloaded, deformableBoundary, madeToMeasure, palletOverhangLimit, deck,
                sideGussetDepth, Optional.empty(), FlatBag.FLAT, false);
    }

    public boolean isFlatBag() {
        return deformableBoundary.isPresent();
    }

    /** The side gusset depth G in ticks; 0 for a flat bag and every rigid container. */
    public long sideGussetTicks() {
        return sideGussetDepth.map(Length::ticks).orElse(0L);
    }

    /** The bottom gusset depth K in ticks; 0 where none is declared. */
    public long bottomGussetTicks() {
        return bottomGussetDepth.map(Length::ticks).orElse(0L);
    }

    /** A bag's two loops in the frame it is packed in; empty for a rigid container. O(1). */
    public Optional<Girth> girth() {
        if (deformableBoundary.isEmpty()) {
            return Optional.empty();
        }
        Dimensions declared = declaredInner();
        return Optional.of(FlatBag.girthFor(declared.length().ticks(), declared.width().ticks(), sideGussetTicks(),
                bottomGussetTicks(), uprightFrame));
    }

    /**
     * The same bag packed in its standing W x H x L frame: how {@link PalletOverhang} builds a
     * standing bag's solving frame. O(1).
     */
    Container upright() {
        return new Container(id, FlatBag.standingDimensions(innerDimensions), outerDimensions, tareWeight, maxPayload,
                costMinor, quantity, obstacles, tags, maxItems, metadata, voidFillReserveRatio, tagLimits,
                maxStackDensity, axles, rateTable, accessDirections, preloaded, deformableBoundary, madeToMeasure,
                palletOverhangLimit, deck, sideGussetDepth, bottomGussetDepth, bagOrientation, true);
    }

    /**
     * The same container packed in {@code inner} with {@code frameDeck} as its only weight-bearing
     * floor, and no overhang limit: how {@link PalletOverhang} builds a pallet's solving frame and
     * its deck rung. A frame states no limit, so it is never widened twice. O(1).
     */
    Container framed(Dimensions inner, Optional<Deck> frameDeck) {
        return new Container(id, inner, outerDimensions, tareWeight, maxPayload, costMinor, quantity, obstacles, tags,
                maxItems, metadata, voidFillReserveRatio, tagLimits, maxStackDensity, axles, rateTable,
                accessDirections, preloaded, deformableBoundary, madeToMeasure, Optional.empty(), frameDeck,
                sideGussetDepth, bottomGussetDepth, bagOrientation, uprightFrame);
    }

    /**
     * The inner size the caller declared: a solving frame's deck at its height, a standing bag's
     * frame turned back to L x W x H, else {@code innerDimensions}.
     */
    public Dimensions declaredInner() {
        return declaredInnerOf(innerDimensions, deck, uprightFrame);
    }

    private static Dimensions declaredInnerOf(Dimensions inner, Optional<Deck> deck, boolean uprightFrame) {
        if (uprightFrame) {
            return new Dimensions(inner.height(), inner.length(), inner.width());
        }
        return deck.map(floor -> Dimensions.ofTicks(floor.length(), floor.width(), inner.height().ticks()))
                .orElse(inner);
    }

    /** The declared container solved inside {@code rung}: same id, everything else unchanged. */
    public Container withEnvelope(Sides rung) {
        return resized(rung.toDimensions(), outerDimensions, costMinor, tareWeight);
    }

    /**
     * The box cut for an achieved extent: equal to this declared machine except its size, outer
     * size, price and tare. O(1). Containment is a theorem, not a check: every placement lies
     * inside {@code achieved}, and the grid never rounds below it or past the maximum.
     */
    public Container fabricate(Sides achieved) {
        MadeToMeasure machine = madeToMeasure.orElseThrow(
                () -> new IllegalStateException("container " + id + " is not made to measure"));
        long[] sides = new long[3];
        long[] outer = new long[3];
        for (int axis = 0; axis < 3; axis++) {
            sides[axis] = machine.grid(axis, achieved.get(axis));
            if (sides[axis] > Sides.of(innerDimensions).get(axis)) {
                throw new IllegalStateException("fabricated box exceeds the machine");
            }
            outer[axis] = Math.addExact(sides[axis], machine.outerAllowance().get(axis));
        }
        Sides box = new Sides(sides[0], sides[1], sides[2]);
        return resized(box.toDimensions(), Optional.of(Dimensions.ofTicks(outer[0], outer[1], outer[2])),
                machine.boxCostMinor(costMinor, box), new Weight(machine.boxTareTicks(tareWeight.ticks(), box)));
    }

    private Container resized(Dimensions inner, Optional<Dimensions> outer, long cost, Weight tare) {
        return new Container(id, inner, outer, tare, maxPayload, cost, quantity, obstacles, tags, maxItems, metadata,
                voidFillReserveRatio, tagLimits, maxStackDensity, axles, rateTable, accessDirections, preloaded,
                deformableBoundary, madeToMeasure, palletOverhangLimit, deck, sideGussetDepth, bottomGussetDepth,
                bagOrientation, uprightFrame);
    }

    /**
     * A bag has no walls, floor plan or chassis for a wall-anchored field to refer to, so those
     * fields are refused rather than read against a frame that moves with its contents.
     */
    private static void requireBagFields(String kind, List<Obstacle> obstacles, Optional<AxlePair> axles,
            List<String> accessDirections, Optional<Weight> maxStackDensity, Optional<Dimensions> outerDimensions,
            double voidFillReserveRatio, Optional<OverhangLimit> palletOverhangLimit) {
        if (!FlatBag.KINDS.contains(kind)) {
            throw new ObjectRefusal("not_allowed", "unknown deformable_boundary kind " + PythonRepr.string(kind));
        }
        Map<String, Boolean> present = new LinkedHashMap<>();
        present.put("obstacles", !obstacles.isEmpty());
        present.put("axles", axles.isPresent());
        present.put("access_directions", !accessDirections.isEmpty());
        present.put("max_stack_density", maxStackDensity.isPresent());
        present.put("outer_dimensions", outerDimensions.isPresent());
        present.put("void_fill_reserve_ratio", voidFillReserveRatio > 0);
        present.put("pallet_overhang_limit", palletOverhangLimit.isPresent());
        refuseFirst(present, "deformable_boundary");
    }

    /** Gusset depths and a standing orientation describe a gusseted bag and nothing else. */
    private static void refuseGussetFields(Optional<Length> side, Optional<Length> bottom, String orientation) {
        Map<String, Boolean> present = new LinkedHashMap<>();
        present.put("side_gusset_depth", side.isPresent());
        present.put("bottom_gusset_depth", bottom.isPresent());
        present.put("orientation", !FlatBag.FLAT.equals(orientation));
        for (Map.Entry<String, Boolean> field : present.entrySet()) {
            if (field.getValue()) {
                throw new ObjectRefusal("not_allowed", field.getKey() + " requires deformable_boundary gusseted_bag");
            }
        }
    }

    /**
     * A gusseted bag declares a side gusset, a bottom gusset or both, each positive. A side gusset
     * is no deeper than the bag is wide and a bottom one no deeper than twice its length: a deeper
     * fold would have no flat sheet left to fold from. Standing needs a bottom gusset to stand on.
     * A flat bag takes none of them. O(1).
     */
    private static void requireGussetRule(boolean gusseted, Dimensions declared, Optional<Length> side,
            Optional<Length> bottom, String orientation) {
        if (!gusseted) {
            refuseGussetFields(side, bottom, orientation);
            return;
        }
        if (side.isEmpty() && bottom.isEmpty()) {
            throw new ObjectRefusal("missing_field", "a gusseted_bag requires side_gusset_depth");
        }
        requireFold("side_gusset_depth", side, declared.width().ticks(), "inner_dimensions width");
        requireFold("bottom_gusset_depth", bottom, 2 * declared.length().ticks(), "twice inner_dimensions length");
        if (!FlatBag.ORIENTATIONS.contains(orientation)) {
            throw new ObjectRefusal("not_allowed", "orientation must be one of ['flat', 'standing']");
        }
        if (FlatBag.STANDING.equals(orientation) && bottom.isEmpty()) {
            throw new ObjectRefusal("missing_field", "bottom_gusset_depth is required when orientation is standing");
        }
    }

    private static void requireFold(String name, Optional<Length> depth, long limit, String what) {
        if (depth.isEmpty()) {
            return;
        }
        if (depth.get().ticks() <= 0) {
            throw new ObjectRefusal("invalid_value", name + " must be positive");
        }
        if (depth.get().ticks() > limit) {
            throw new ObjectRefusal("invalid_value", name + " exceeds " + what);
        }
    }

    /**
     * The fields a pallet with an overhang limit refuses: each reads the declared frame or a wall
     * the widened frame moves. The JSON path refuses the same combinations as
     * {@code unsupported_feature} first.
     */
    private static void requirePalletFields(List<Obstacle> obstacles, Optional<AxlePair> axles,
            List<String> accessDirections, double voidFillReserveRatio, Optional<MadeToMeasure> madeToMeasure) {
        Map<String, Boolean> present = new LinkedHashMap<>();
        present.put("obstacles", !obstacles.isEmpty());
        present.put("axles", axles.isPresent());
        present.put("access_directions", !accessDirections.isEmpty());
        present.put("void_fill_reserve_ratio", voidFillReserveRatio > 0);
        present.put("made_to_measure", madeToMeasure.isPresent());
        refuseFirst(present, "pallet_overhang_limit");
    }

    private static void refuseFirst(Map<String, Boolean> present, String beside) {
        for (Map.Entry<String, Boolean> field : present.entrySet()) {
            if (field.getValue()) {
                throw new ObjectRefusal("not_allowed", field.getKey() + " cannot be combined with " + beside);
            }
        }
    }

    public static Builder builder(String id, Dimensions innerDimensions) {
        return new Builder(id, innerDimensions);
    }

    private static void requireObstaclesInside(Dimensions inner, List<Obstacle> obstacles) {
        AxisAlignedBox boundary = new AxisAlignedBox(Point.ORIGIN, inner);
        for (Obstacle obstacle : obstacles) {
            for (AxisAlignedBox box : obstacle.boxes()) {
                if (!boundary.contains(box)) {
                    throw new ObjectRefusal("invalid_value", "obstacle " + obstacle.id() + " lies outside container");
                }
            }
        }
    }

    private static void requireAxlesInside(Dimensions inner, AxlePair axles) {
        if (axles.rear().position().ticks() > inner.length().ticks()) {
            throw new ObjectRefusal("invalid_value", "axle positions must lie within the container's length");
        }
    }

    /**
     * Deduplicated into the canonical order rather than kept as given: two callers naming the
     * same doors in a different order must search identically.
     */
    private static List<String> canonicalDirections(List<String> requested) {
        for (String direction : requested) {
            if (!SweptRegion.ALL_DIRECTIONS.contains(direction)) {
                throw new IllegalArgumentException("unknown movement direction " + direction);
            }
        }
        return SweptRegion.ALL_DIRECTIONS.stream().filter(requested::contains).toList();
    }

    public static final class Builder {
        private final String id;
        private final Dimensions innerDimensions;
        private Dimensions outerDimensions;
        private Weight tareWeight = Weight.ZERO;
        private Weight maxPayload;
        private long costMinor;
        private Long quantity;
        private List<Obstacle> obstacles = List.of();
        private List<String> tags = List.of();
        private Long maxItems;
        private Map<String, Object> metadata = Map.of();
        private double voidFillReserveRatio;
        private Map<String, Long> tagLimits = Map.of();
        private Weight maxStackDensity;
        private AxlePair axles;
        private RateTable rateTable;
        private List<String> accessDirections = List.of();
        private String deformableBoundary;
        private MadeToMeasure madeToMeasure;
        private OverhangLimit palletOverhangLimit;
        private Length sideGussetDepth;
        private Length bottomGussetDepth;
        private String bagOrientation = FlatBag.FLAT;

        private Builder(String id, Dimensions innerDimensions) {
            this.id = id;
            this.innerDimensions = innerDimensions;
        }

        public Builder outerDimensions(Dimensions value) {
            outerDimensions = value;
            return this;
        }

        public Builder tareWeight(Weight value) {
            tareWeight = value;
            return this;
        }

        public Builder maxPayload(Weight value) {
            maxPayload = value;
            return this;
        }

        public Builder costMinor(long value) {
            costMinor = value;
            return this;
        }

        public Builder quantity(Long value) {
            quantity = value;
            return this;
        }

        public Builder obstacles(List<Obstacle> value) {
            obstacles = value;
            return this;
        }

        public Builder tags(List<String> value) {
            tags = value;
            return this;
        }

        public Builder maxItems(Long value) {
            maxItems = value;
            return this;
        }

        public Builder metadata(Map<String, Object> value) {
            metadata = value;
            return this;
        }

        public Builder voidFillReserveRatio(double value) {
            voidFillReserveRatio = value;
            return this;
        }

        public Builder tagLimits(Map<String, Long> value) {
            tagLimits = value;
            return this;
        }

        public Builder maxStackDensity(Weight value) {
            maxStackDensity = value;
            return this;
        }

        public Builder axles(AxlePair value) {
            axles = value;
            return this;
        }

        public Builder rateTable(RateTable value) {
            rateTable = value;
            return this;
        }

        public Builder accessDirections(List<String> value) {
            accessDirections = value;
            return this;
        }

        public Builder deformableBoundary(String kind) {
            deformableBoundary = kind;
            return this;
        }

        public Builder madeToMeasure(MadeToMeasure value) {
            madeToMeasure = value;
            return this;
        }

        public Builder palletOverhangLimit(OverhangLimit value) {
            palletOverhangLimit = value;
            return this;
        }

        public Builder sideGussetDepth(Length value) {
            sideGussetDepth = value;
            return this;
        }

        public Builder bottomGussetDepth(Length value) {
            bottomGussetDepth = value;
            return this;
        }

        public Builder bagOrientation(String value) {
            bagOrientation = value;
            return this;
        }

        public Container build() {
            return new Container(id, innerDimensions, Optional.ofNullable(outerDimensions), tareWeight,
                    Optional.ofNullable(maxPayload), costMinor, Optional.ofNullable(quantity), obstacles, tags,
                    Optional.ofNullable(maxItems), metadata, voidFillReserveRatio, tagLimits,
                    Optional.ofNullable(maxStackDensity), Optional.ofNullable(axles),
                    Optional.ofNullable(rateTable), accessDirections, List.of(), Optional.ofNullable(deformableBoundary),
                    Optional.ofNullable(madeToMeasure), Optional.ofNullable(palletOverhangLimit), Optional.empty(),
                    Optional.ofNullable(sideGussetDepth), Optional.ofNullable(bottomGussetDepth), bagOrientation,
                    false);
        }
    }
}
