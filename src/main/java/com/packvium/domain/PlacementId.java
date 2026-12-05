package com.packvium.domain;

import com.packvium.support.CanonicalJson;
import java.util.List;

/**
 * A placement's cross-language id: the RFC 8785 canonical JSON text of
 * {@code [container id, x, y, z, item type, orientation]}, with the physical position in ticks as
 * integers. Two valid placements never share that tuple, since the same solid in the same place
 * would coincide, and canonical JSON spells any id with no grammar of its own to escape. A pure
 * function of the placement, so a validator recomputes it. O(length of the ids).
 */
public final class PlacementId {
    private PlacementId() {
    }

    /** The id of {@code placement} in the packed container {@code containerId} ({@code "box#1"}). */
    public static String of(String containerId, Placement placement) {
        Point position = placement.position();
        return of(containerId, position.x(), position.y(), position.z(), placement.instance().item().id(),
                placement.rotation().code());
    }

    public static String of(String containerId, long x, long y, long z, String itemType, String orientation) {
        return CanonicalJson.identifier(List.of(containerId, x, y, z, itemType, orientation));
    }
}
