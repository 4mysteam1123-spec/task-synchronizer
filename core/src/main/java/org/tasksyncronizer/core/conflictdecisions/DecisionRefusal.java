package org.tasksyncronizer.core.conflictdecisions;

/**
 * Why a decision about one pair was refused on submission (DEC-2 … DEC-5) —
 * the code a caller branches on, never the sentence beside it.
 *
 * <p>Refused rather than accepted and later settled: a decision the tick can
 * only refuse would read as "taken" to an operator for as long as nobody looked
 * at its outcome, and pressing again would change nothing.
 */
public enum DecisionRefusal {

    /** The incident is not of the cause this form decides (DEC-2, DEC-3, DEC-4). */
    NOT_THIS_CAUSE,

    /**
     * The incident is closed: the pair went through, and what the operator was
     * shown is not what stands (DEC-6).
     */
    INCIDENT_CLOSED,

    /**
     * The way the decided value would travel is closed — a write there would
     * declare a direction outside the section that declares one (CR-7.2,
     * DEL-11.4).
     */
    DIRECTION_SUPPRESSED,

    /**
     * The side taken wins by an absence: carrying it is clearing a field on the
     * other side, and this path clears nothing anywhere (CR-16.2).
     */
    MASTER_WINS_BY_ABSENCE,

    /** The flow does not declare the transfer of deletions (DEL-13). */
    DELETIONS_NOT_DECLARED,

    /** The receiving side's connector serves no deletion (DEL-11.3). */
    DELETION_NOT_SUPPORTED,

    /** No such pair (DEC-5). */
    NO_SUCH_PAIR,

    /**
     * The pair is in {@code PENDING}: its counterpart is the creation door's,
     * and {@code CREATE_UNCONFIRMED} is not retried (OPS-26).
     */
    PAIR_PENDING,

    /** The pair is suppressed, and it leaves {@code SKIPPED} by the rule (D69). */
    PAIR_SKIPPED,

    /** The pair is a tombstone, which belongs to reconciliation (RST-3). */
    PAIR_DELETED,

    /** The flow has no document to decide anything against. */
    NO_DOCUMENT
}
