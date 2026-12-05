package com.packvium.algorithm;

import com.packvium.config.PackingConfig;
import com.packvium.constraint.ConstraintContext;
import com.packvium.constraint.SupportConstraint;
import com.packvium.domain.AxisAlignedBox;
import com.packvium.domain.Container;
import com.packvium.domain.Deck;
import com.packvium.domain.ItemInstance;
import com.packvium.domain.PalletOverhang;
import com.packvium.domain.Placement;
import com.packvium.domain.Point;
import java.util.List;

/**
 * One round's trial of a pallet's solving frame: the deck alone first, the overhang only when it
 * places more.
 *
 * <p>Every solver starts at its frame's origin, the corner of the overhang zone, so a frame solve
 * overhangs even a load the deck holds, and is billed for it. The deck rung is the container as
 * declared; its trial moves onto the frame unchanged. At most two solves; a deck rung that did not
 * place everything proves nothing about the frame, so a trial that needed both is never
 * exhaustive. A frame with fixed items skips the rung, since they may already overhang.
 */
final class PalletTrial {
    private PalletTrial() {
    }

    /** The trial and how many single-container solves it spent, 1 or 2. */
    record Outcome(SingleContainerSolution solution, long solves) {
    }

    static Outcome run(SingleContainerSolver solver, Container frame, long sequence, List<ItemInstance> items,
            PackingConfig config, SearchStats stats, Deadline deadline) {
        PackingConfig rungConfig = config.requirePlacementCoordinates() ? config : config.withPlacementCoordinates();
        Deck deck = frame.deck().orElseThrow();
        SingleContainerSolution onDeck = solver.packOne(PalletOverhang.deckAlone(frame), sequence, items, rungConfig,
                stats, deadline);
        if (onDeck.state().placementCount() == items.size() || onDeck.timeLimitReached() || deadline.expired()) {
            return new Outcome(moved(frame, onDeck, deck.x(), deck.y()), 1);
        }
        SingleContainerSolution framed;
        try {
            framed = solver.packOne(frame, sequence, items, rungConfig, stats, deadline);
        } catch (TimeLimitReached cut) {
            return new Outcome(flagged(moved(frame, onDeck, deck.x(), deck.y()), true), 1);
        }
        if (framed.state().placementCount() > onDeck.state().placementCount()) {
            SingleContainerSolution seated = seated(frame, framed, config);
            return new Outcome(flagged(seated, seated.timeLimitReached()), 2);
        }
        return new Outcome(flagged(moved(frame, onDeck, deck.x(), deck.y()), framed.timeLimitReached()), 2);
    }

    /** {@code one}, never exhaustive, with its time-limit flag set to {@code timeLimitReached}. */
    private static SingleContainerSolution flagged(SingleContainerSolution one, boolean timeLimitReached) {
        return new SingleContainerSolution(one.state(), one.unpacked(), false, timeLimitReached,
                one.dominantLattice());
    }

    /**
     * A trial's whole load moved by {@code (dx, dy)} on the frame, rebuilt so the state's points
     * and index describe the frame. Relative geometry is unchanged, so only a floor placement's
     * support, its overlap with the deck, is measured again. O(p) adds.
     */
    private static SingleContainerSolution moved(Container frame, SingleContainerSolution one, long dx, long dy) {
        ContainerState state = new ContainerState(frame, one.state().sequence);
        for (Placement placement : one.state().placements) {
            Point envelopeOrigin = shifted(placement.envelopeOrigin(), dx, dy);
            double support = placement.supportRatio();
            if (envelopeOrigin.z() == 0) {
                support = PalletOverhang.floorSupportRatio(frame.deck(),
                        new AxisAlignedBox(envelopeOrigin, placement.envelopeDimensions()));
            }
            state.add(new Placement(placement.instance(), shifted(placement.position(), dx, dy), placement.rotation(),
                    placement.dimensions(), envelopeOrigin, placement.envelopeDimensions(), support,
                    placement.topLoad(), placement.fixed()));
        }
        return new SingleContainerSolution(state, one.unpacked(), one.exhaustive(), one.timeLimitReached(), false);
    }

    /**
     * A frame trial moved to the least overhang ({@link PalletOverhang#centringOffset}), kept where
     * the solver left it if the move would leave a floor placement short of support. O(p).
     */
    private static SingleContainerSolution seated(Container frame, SingleContainerSolution one, PackingConfig config) {
        List<AxisAlignedBox> boxes = one.state().placements.stream().map(Placement::envelopeBox).toList();
        long[] offset = PalletOverhang.centringOffset(frame.deck().orElseThrow(), boxes);
        if (offset[0] == 0 && offset[1] == 0) {
            return one;
        }
        SingleContainerSolution seated = moved(frame, one, offset[0], offset[1]);
        SupportConstraint support = new SupportConstraint(config.minimumSupportRatio());
        for (Placement placement : seated.state().placements) {
            if (placement.envelopeOrigin().z() != 0) {
                continue;
            }
            ConstraintContext context = new ConstraintContext(frame, List.of(), placement.instance(),
                    placement.envelopeOrigin(), placement.rotation(), placement.dimensions(),
                    placement.envelopeDimensions());
            if (!support.evaluate(context).allowed()) {
                return one;
            }
        }
        return seated;
    }

    private static Point shifted(Point point, long dx, long dy) {
        return new Point(point.x() + dx, point.y() + dy, point.z());
    }
}
