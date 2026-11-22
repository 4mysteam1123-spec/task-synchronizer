package org.tasksyncronizer.core.pair;

/**
 * Why a pair was rebound to be created again (RST-6, D152) — the closed
 * vocabulary of {@code former_external_id.reason}.
 */
public enum RestoreReason {

    /**
     * Master edited the record while the slave's went, and the rule decided to
     * restore it on the slave (CR-5, RST-2).
     */
    MASTER_RESTORE("MasterRestore"),

    /**
     * The record came back under a tombstone on the opposite side (RST-3).
     */
    RECORD_RETURNED("RecordReturned"),

    /**
     * An operator decided to re-create the record on a contested deletion, on a
     * flow that may declare neither {@code restore} nor a master (DEC-4, D153).
     * Told apart from {@link #MASTER_RESTORE} because the restore count reads
     * this column, and a person's word is not the rule's.
     */
    OPERATOR_RESTORE("OperatorRestore");

    private final String errorType;

    RestoreReason(String errorType) {
        this.errorType = errorType;
    }

    /**
     * The value an {@code ENTITY_RESTORED} incident's {@code errorType} carries
     * for this reason (RST-9).
     */
    public String errorType() {
        return errorType;
    }
}
