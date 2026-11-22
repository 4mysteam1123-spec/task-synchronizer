package org.tasksyncronizer.core.pair;

/**
 * A candidate pair would have named a record that an existing pair of the same
 * flow and selection already names (F13).
 *
 * <p>Refused rather than stored. One record with two pairs is the failure F13
 * exists to prevent: the two pairs would each carry their own snapshot of the
 * same record and each drive their own writes, and the divergence between them
 * has no correct resolution after the fact.
 */
public class DuplicateEntityPairException extends RuntimeException {

    private final EntityPairIdentity identity;

    public DuplicateEntityPairException(EntityPairIdentity identity, Throwable cause) {
        super("a pair of flow " + identity.flowId() + " and selection '" + identity.selection()
                + "' already names one of the records " + identity.externalIdA() + " / "
                + identity.externalIdB() + " (F13: one record, one pair)", cause);
        this.identity = identity;
    }

    public EntityPairIdentity identity() {
        return identity;
    }
}
