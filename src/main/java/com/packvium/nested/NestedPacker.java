package com.packvium.nested;

import com.packvium.Packer;
import com.packvium.config.PackingConfig;
import com.packvium.domain.Container;
import com.packvium.domain.Dimensions;
import com.packvium.domain.Item;
import com.packvium.domain.PackedContainer;
import com.packvium.extension.ExtensionRegistry;
import com.packvium.result.PackingResult;
import com.packvium.support.SortKey;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Packs levels in order, each level's packed containers becoming the next level's items.
 *
 * <p>{@code levelBeamWidth} K carries the K best chains from one level to the next. A chain is a
 * sequence of level results; it extends by packing its handoff against the level's whole
 * container list and, when K is above 1 and the level offers more than one, against each
 * container alone. Chains rank by their outermost result's score, then each earlier level's
 * outward in, then generation order; two chains handing up the same items keep only the better.
 * A level with no complete candidate ends every chain, and the best incomplete one is the
 * answer. K = 1 is exactly the greedy chain. At most {@code L * K * (T + 1)} level packs for L
 * levels offering at most T containers each.
 */
public final class NestedPacker {
    private static final Comparator<List<Long>> SCORE_ORDER = NestedPacker::compareScores;
    private static final Comparator<List<PackingResult>> CHAIN_ORDER = NestedPacker::compareChains;
    private static final Comparator<HandedUp> HANDED_UP_ORDER = Comparator
            .comparing(HandedUp::containerId, SortKey::compareCodePoints)
            .thenComparingLong(HandedUp::length)
            .thenComparingLong(HandedUp::width)
            .thenComparingLong(HandedUp::height)
            .thenComparingLong(HandedUp::grossWeight);

    private final int levelBeamWidth;

    public NestedPacker() {
        this(1);
    }

    public NestedPacker(int levelBeamWidth) {
        if (levelBeamWidth < 1) {
            throw new IllegalArgumentException("level_beam_width must be a positive integer");
        }
        this.levelBeamWidth = levelBeamWidth;
    }

    public int levelBeamWidth() {
        return levelBeamWidth;
    }

    public NestedPackingResult pack(List<Item> items, List<PackingLevel> levels) {
        List<List<PackingResult>> beam = List.of(List.of());
        List<List<Item>> handoffs = List.of(items);
        for (PackingLevel level : levels) {
            List<List<PackingResult>> ranked = rankedExtensions(level, beam, handoffs);
            List<List<PackingResult>> complete = ranked.stream().filter(chain -> last(chain).complete()).toList();
            if (complete.isEmpty()) {
                return new NestedPackingResult(ranked.get(0));
            }
            beam = distinctHandoffs(complete);
            handoffs = beam.stream().map(chain -> handoff(last(chain))).toList();
        }
        return new NestedPackingResult(beam.get(0));
    }

    /** Every extension of every chain, best first; the stable sort keeps generation order on ties. */
    private List<List<PackingResult>> rankedExtensions(PackingLevel level, List<List<PackingResult>> beam,
            List<List<Item>> handoffs) {
        Packer packer = new Packer(level.config().orElseGet(PackingConfig::balanced), ExtensionRegistry.none());
        List<List<PackingResult>> extensions = new ArrayList<>();
        for (int index = 0; index < beam.size(); index++) {
            for (PackingResult result : candidates(packer, handoffs.get(index), level.containers())) {
                List<PackingResult> extension = new ArrayList<>(beam.get(index));
                extension.add(result);
                extensions.add(List.copyOf(extension));
            }
        }
        extensions.sort(CHAIN_ORDER);
        return extensions;
    }

    private List<PackingResult> candidates(Packer packer, List<Item> items, List<Container> containers) {
        List<List<Container>> offers = new ArrayList<>();
        offers.add(containers);
        if (levelBeamWidth > 1 && containers.size() > 1) {
            containers.forEach(container -> offers.add(List.of(container)));
        }
        return offers.stream().map(offer -> packer.pack(items, offer)).toList();
    }

    /** The first K chains, best first, that hand distinct containers up to the next level. */
    private List<List<PackingResult>> distinctHandoffs(List<List<PackingResult>> ranked) {
        List<List<PackingResult>> kept = new ArrayList<>();
        Set<List<HandedUp>> seen = new HashSet<>();
        for (List<PackingResult> chain : ranked) {
            if (!seen.add(handoffKey(last(chain)))) {
                continue;
            }
            kept.add(chain);
            if (kept.size() == levelBeamWidth) {
                break;
            }
        }
        return kept;
    }

    /** Each packed container as one upright item of the next level. */
    private static List<Item> handoff(PackingResult result) {
        return result.containers().stream().map(PackedContainer::asItem).toList();
    }

    /**
     * The handed-up containers as a multiset: instance numbers and emission order are not part
     * of a packing's contract, so two engines must collapse the same chains.
     */
    private static List<HandedUp> handoffKey(PackingResult result) {
        return result.containers().stream().map(HandedUp::of).sorted(HANDED_UP_ORDER).toList();
    }

    /** Outermost level first, then each earlier level outward in; compared chains share a length. */
    private static int compareChains(List<PackingResult> left, List<PackingResult> right) {
        for (int index = left.size() - 1; index >= 0; index--) {
            int order = SCORE_ORDER.compare(left.get(index).score(), right.get(index).score());
            if (order != 0) {
                return order;
            }
        }
        return 0;
    }

    /** Lexicographic, lower is better; a strict prefix ranks first. */
    private static int compareScores(List<Long> left, List<Long> right) {
        int shared = Math.min(left.size(), right.size());
        for (int index = 0; index < shared; index++) {
            int order = Long.compare(left.get(index), right.get(index));
            if (order != 0) {
                return order;
            }
        }
        return Integer.compare(left.size(), right.size());
    }

    private static PackingResult last(List<PackingResult> chain) {
        return chain.get(chain.size() - 1);
    }

    private record HandedUp(String containerId, long length, long width, long height, long grossWeight) {
        static HandedUp of(PackedContainer packed) {
            Dimensions billed = packed.billedDimensions();
            return new HandedUp(packed.container().id(), billed.length().ticks(), billed.width().ticks(),
                    billed.height().ticks(), packed.grossWeight().ticks());
        }
    }
}
