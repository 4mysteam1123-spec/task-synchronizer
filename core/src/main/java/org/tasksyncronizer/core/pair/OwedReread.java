package org.tasksyncronizer.core.pair;

import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.time.Instant;
import java.util.Objects;

/**
 * One side of one pair that owes a pass through the applying half, and since
 * when (PAIR-26, D150).
 *
 * @param pair       the pair, as it stood when the debt was read
 * @param side       the side whose record is owed a read
 * @param owedSince  the moment the debt was set, which a read has to be no
 *                   older than to settle it (CD-23.8)
 */
public record OwedReread(EntityPair pair, SideLabel side, Instant owedSince) {

    public OwedReread {
        Objects.requireNonNull(pair, "pair");
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(owedSince, "owedSince");
    }

    /** The record identifier the debt is about, on {@link #side()}. */
    public String externalId() {
        return side == SideLabel.A ? pair.identity().externalIdA() : pair.identity().externalIdB();
    }
}
