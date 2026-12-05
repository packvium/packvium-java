package com.packvium.domain;

import com.packvium.unit.Length;

/**
 * How far a load may pass a pallet deck's edge ({@link PalletOverhang}): {@code length} past each
 * end along the length axis, {@code width} past each side along the width axis. Zero forbids
 * overhang on that axis; it is not the same as the container stating no limit.
 */
public record OverhangLimit(Length length, Length width) {
}
