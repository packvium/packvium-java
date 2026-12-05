package com.packvium.domain;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The 24 proper rotations an item may be packed in, in canonical table order.
 *
 * <p>A box has six distinguishable orientations and a convex hull has 24, so the vocabulary is
 * the six legacy codes followed by 18 signed ones. A legacy code names the declared side each
 * container axis takes ({@code LHW}: x spans the length, y the height, z the width) and keeps the
 * matrix it has always had: an even permutation carries no sign, an odd one negates x. A signed
 * code spells the sign out per axis ({@code -L-W+H} is the half-turn about the vertical), and
 * only a convex hull may ask for one, because on a box it is a legacy box under another name.
 *
 * <p>Declaration order is the tie-break order; codes are never compared as strings. The hull
 * geometry and the box geometry both read this table, so they cannot disagree on a code.
 */
public enum Rotation {
    LWH("LWH", 0, 1, 2, 1, 1, 1),
    LHW("LHW", 0, 2, 1, -1, 1, 1),
    WLH("WLH", 1, 0, 2, -1, 1, 1),
    WHL("WHL", 1, 2, 0, 1, 1, 1),
    HLW("HLW", 2, 0, 1, 1, 1, 1),
    HWL("HWL", 2, 1, 0, -1, 1, 1),
    PL_NW_NH("+L-W-H", 0, 1, 2, 1, -1, -1),
    NL_PW_NH("-L+W-H", 0, 1, 2, -1, 1, -1),
    NL_NW_PH("-L-W+H", 0, 1, 2, -1, -1, 1),
    PL_NH_PW("+L-H+W", 0, 2, 1, 1, -1, 1),
    PL_PH_NW("+L+H-W", 0, 2, 1, 1, 1, -1),
    NL_NH_NW("-L-H-W", 0, 2, 1, -1, -1, -1),
    PW_NL_PH("+W-L+H", 1, 0, 2, 1, -1, 1),
    PW_PL_NH("+W+L-H", 1, 0, 2, 1, 1, -1),
    NW_NL_NH("-W-L-H", 1, 0, 2, -1, -1, -1),
    PW_NH_NL("+W-H-L", 1, 2, 0, 1, -1, -1),
    NW_PH_NL("-W+H-L", 1, 2, 0, -1, 1, -1),
    NW_NH_PL("-W-H+L", 1, 2, 0, -1, -1, 1),
    PH_NL_NW("+H-L-W", 2, 0, 1, 1, -1, -1),
    NH_PL_NW("-H+L-W", 2, 0, 1, -1, 1, -1),
    NH_NL_PW("-H-L+W", 2, 0, 1, -1, -1, 1),
    PH_NW_PL("+H-W+L", 2, 1, 0, 1, -1, 1),
    PH_PW_NL("+H+W-L", 2, 1, 0, 1, 1, -1),
    NH_NW_NL("-H-W-L", 2, 1, 0, -1, -1, -1);

    /** What a signed code on anything but a hull is refused with, at its own pointer. */
    public static final String SIGNED_CODE_NEEDS_A_HULL = "a signed rotation code requires shape_type convex_hull";

    private static final List<Rotation> EVERY = List.of(values());
    private static final List<Rotation> LEGACY = EVERY.subList(0, 6);
    private static final List<Rotation> UPRIGHT = List.of(LWH, WLH);
    private static final List<String> LEGACY_CODES = LEGACY.stream().map(Rotation::code).toList();
    private static final List<String> EVERY_CODE = EVERY.stream().map(Rotation::code).toList();
    private static final Map<String, Rotation> BY_CODE = EVERY.stream()
            .collect(Collectors.toUnmodifiableMap(Rotation::code, Function.identity()));

    private final String code;
    private final int[] sourceAxes;
    private final int[] signs;

    Rotation(String code, int axisX, int axisY, int axisZ, int signX, int signY, int signZ) {
        this.code = code;
        this.sourceAxes = new int[] {axisX, axisY, axisZ};
        this.signs = new int[] {signX, signY, signZ};
    }

    /** The six legacy codes: an item's default list, and every box a cuboid can make. */
    public static List<Rotation> all() {
        return LEGACY;
    }

    /** The legacy codes {@code keep_upright} leaves of the default list. */
    public static List<Rotation> upright() {
        return UPRIGHT;
    }

    /** All 24 proper rotations in table order; the 18 past {@link #all()} need a hull. */
    public static List<Rotation> every() {
        return EVERY;
    }

    /** The codes an item may name: all 24 for a hull, the six legacy codes otherwise. */
    public static List<String> vocabulary(boolean hull) {
        return hull ? EVERY_CODE : LEGACY_CODES;
    }

    /** The rotation a code names, or null for any other value. O(1). */
    public static Rotation fromCode(Object code) {
        return code instanceof String text ? BY_CODE.get(text) : null;
    }

    /**
     * Why {@code value} cannot orient an item of this shape, or null when it can:
     * {@code invalid_value} for a signed code beside a non-hull (a rule broken, not an unknown
     * word) and {@code not_allowed} for anything outside the item's vocabulary. O(1).
     */
    public static String refusalReason(Object value, boolean hull) {
        Rotation rotation = fromCode(value);
        if (rotation == null) {
            return "not_allowed";
        }
        return !hull && rotation.isSigned() ? "invalid_value" : null;
    }

    /** The code a request and a result spell this rotation with. */
    public String code() {
        return code;
    }

    /** The declared side (L=0, W=1, H=2) container axis {@code axis} takes its extent from. */
    public int sourceAxis(int axis) {
        return sourceAxes[axis];
    }

    /** The sign container axis {@code axis} carries; a box ignores it, a hull does not. */
    public int sign(int axis) {
        return signs[axis];
    }

    public boolean isSigned() {
        return ordinal() >= LEGACY.size();
    }

    /** Whether the item's own height stays vertical and pointing up: z takes {@code +H}. */
    public boolean isUpright() {
        return sourceAxes[2] == 2 && signs[2] == 1;
    }

    @Override
    public String toString() {
        return code;
    }
}
