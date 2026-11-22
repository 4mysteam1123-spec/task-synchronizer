package org.tasksyncronizer.core.changeapplication;

/**
 * Why a deletion one side made was not carried, or why a record that came back
 * under a tombstone was not restored — the {@code errorType} of a
 * {@code DELETE_CONTESTED} incident (DEL-7, RST-2, RST-3).
 *
 * <p><b>A classified field and nothing else.</b> The detail is hashed whole into
 * the fingerprint the threshold groups by (OPS-4), and the threshold counts
 * distinct pairs within a fingerprint (OPS-11). The previous form carried the
 * surviving record's number and one of two sentences, which gave every pair a
 * cause of its own: a hundred contested deletions never reached a threshold.
 * The number is in the incident row's external-id columns, and what an operator
 * reads to decide is this reason.
 */
public enum ContestedBecause {

    /**
     * The surviving side stands apart from the snapshot, and the flow declares no
     * master to decide the row (DEL-7.3, CR-10.3).
     */
    SURVIVOR_MOVED("SurvivorMoved"),

    /**
     * A poll tick observed the surviving side changed since that side was last
     * reconciled through; the net effect is back at the snapshot, but somebody
     * was working in the record — and no master is declared (DEL-7.2, D76).
     */
    SURVIVOR_OBSERVED_CHANGED("SurvivorObservedChanged"),

    /**
     * Master edited the record while the slave's went, and the decision — restore
     * it on the slave — is not performed because the flow does not declare
     * {@code restore} (CR-5.2, RST-2.3).
     */
    RESTORE_NOT_ENABLED("RestoreNotEnabled"),

    /**
     * A restore was decided, and the way into the side it would be re-created on
     * is closed: that side declares no {@code write}, or the side it would be
     * read from is not polled (D139, CR-7.2, RST-2.5, RST-3.4). A pair rebound
     * with nowhere to be created would wait for a permit for ever.
     */
    DIRECTION_SUPPRESSED("DirectionSuppressed"),

    /**
     * A record came back under a tombstone and the flow does not declare
     * {@code restore}: the pair stays a tombstone, and the returned record is
     * left alone (RST-3.3).
     */
    RECORD_RETURNED("RecordReturned");

    private final String errorType;

    ContestedBecause(String errorType) {
        this.errorType = errorType;
    }

    /** The value the incident detail's {@code errorType} carries. */
    public String errorType() {
        return errorType;
    }
}
