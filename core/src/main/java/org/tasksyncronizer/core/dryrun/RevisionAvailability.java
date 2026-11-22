package org.tasksyncronizer.core.dryrun;

/**
 * Whether a feed of the record's history can be offered, and when it cannot,
 * why (DRY-8.1).
 *
 * <p>Four answers, and the first three are required to stay apart: an absent
 * option is indistinguishable from "this record has no history", and those are
 * different pieces of news — the second means the transfer creates from the
 * current state (D88), the first means it always will.
 */
public enum RevisionAvailability {

    /** The side's connector does not declare {@code supportsRevisions} (D83). */
    SOURCE_KEEPS_NO_HISTORY,

    /** The system keeps history and has none for this record: creation from the current state (D88). */
    RECORD_HAS_NO_HISTORY,

    /** There is a history, and a feed of patches can be asked for. */
    AVAILABLE,

    /**
     * The record was pasted rather than read. The pasted body may differ from
     * what the system stores, so asking that system for this record's history
     * would be walking one record's history over another record's state.
     */
    NOT_ASKED_FOR_A_PASTED_RECORD
}
