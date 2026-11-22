package org.tasksyncronizer.core.dryrun;

/**
 * What would become of one target of one link field (DRY-7).
 *
 * <p>Waiting is an outcome of its own — neither a success nor an error. A flow
 * that has never run has no pairs at all, so <em>every</em> link comes back
 * waiting; presented as a failure that would teach an operator to stop reading
 * this part of the answer.
 *
 * <p>And waiting is kept apart from an ambiguous target: the first ends when the
 * counterpart is created, the second never resolves at all.
 */
public enum LinkStatus {

    /** The target has a pair naming a counterpart, and the link would be written to it. */
    RESOLVED,

    /**
     * No pair names this target yet, or the pair names no counterpart. At
     * transfer time the whole entity would wait for it (D28, D93); whether it
     * ever arrives is not something a dry run can know.
     */
    AWAITING_COUNTERPART,

    /**
     * The target's pair exists and is suppressed by a skip rule, so the wait
     * ends on a configuration edit and on nothing else (D69, D106) — which is
     * different news from waiting for a record that is simply not loaded yet.
     */
    AWAITING_SUPPRESSED_COUNTERPART,

    /**
     * The identifier selects more than one pair of this flow, so choosing one
     * would point the link at an arbitrary record and hide the violation for
     * good (D-U3).
     */
    MATCH_AMBIGUOUS,

    /**
     * Another flow of this deployment pairs the target, so this flow never
     * will (LINK-23) — and the analyst reading the run has to know that this is
     * not a wait: it is a link the transfer reports and does not write, and
     * carrying it belongs to {@code cross-flow-dependencies} (F19, D95).
     */
    PAIRED_BY_ANOTHER_FLOW
}
