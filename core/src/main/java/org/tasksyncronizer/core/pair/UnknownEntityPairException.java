package org.tasksyncronizer.core.pair;

import java.util.UUID;

/**
 * A transition was attempted for a pair that has no {@code entity_pair} row.
 *
 * <p>No transition ever removes a row — {@code DELETED} is a state, not a
 * missing row — so this always means the caller named a pair that was never
 * created, rather than one that used to exist.
 */
public class UnknownEntityPairException extends RuntimeException {

    private final UUID pairId;

    public UnknownEntityPairException(UUID pairId) {
        super("no entity_pair " + pairId + "; no transition removes a pair's row, so this id"
                + " names a pair that was never created rather than one that is gone");
        this.pairId = pairId;
    }

    public UUID pairId() {
        return pairId;
    }
}
