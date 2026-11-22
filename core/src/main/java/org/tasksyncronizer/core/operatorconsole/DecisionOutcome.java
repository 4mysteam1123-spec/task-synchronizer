package org.tasksyncronizer.core.operatorconsole;

/**
 * What became of a decision a tick took off the queue (DEC-7, OPS-8).
 *
 * <p>A question apart from "was it taken" ({@code applied_at}). A form with
 * nothing to go stale and nowhere to be refused from — a retry, a skipped
 * revision, a rewind, a re-read — is {@link #APPLIED} the moment a tick takes
 * it. The destructive forms are settled by the executor that meets them, which
 * may find the state the operator was shown gone, or the way it would travel
 * closed.
 *
 * <p>Said on the decision itself because silence reads as "it did not work, I
 * will press again" — and pressing again on a stale decision destroys an edit
 * nobody was shown (DEC-6).
 */
public enum DecisionOutcome {

    /** Carried out. */
    APPLIED,

    /** What the operator was shown no longer stands on the sides (DEC-6). */
    STALE,

    /**
     * The tick cannot carry it out: a direction closed after it was taken, the
     * document stopped declaring what it needs, the pair moved on (DEC-7).
     */
    REFUSED
}
