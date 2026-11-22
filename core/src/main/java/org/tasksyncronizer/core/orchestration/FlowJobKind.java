package org.tasksyncronizer.core.orchestration;

/**
 * The kinds of scheduled work a flow can have. Every one of them mutates that
 * flow's {@code entity_pair} rows, which is why the scheduler runs all of them
 * through the same per-flow advisory lock (D34) rather than letting each job
 * type arrange its own exclusivity.
 *
 * <p>What each job <em>does</em> is owned elsewhere — this capability only
 * schedules them and guarantees they do not overlap across nodes. A new kind
 * is added here together with its {@link FlowJobHandler}; nothing else about
 * the scheduling substrate changes.
 */
public enum FlowJobKind {

    /** Poll a source for changes and merge them (owned by entity-pair-lifecycle). */
    POLL_MERGE_TICK,

    /** Initial population of pairs for a newly activated flow (owned by initial-load). */
    INITIAL_LOAD,

    /** Per-revision replay of an entity's history (owned by revision-replay-steady-state). */
    REVISION_REPLAY,

    /** Recompute of cross-flow lookup values, D102 (owned by cross-flow-dependencies). */
    CROSS_FLOW_RECOMPUTE,

    /**
     * Expiry of the flow's deferred pairs whose wait exceeded its TTL, D30
     * (owned by entity-pair-lifecycle).
     *
     * <p>A job kind rather than a timer inside that capability, for the reason
     * this enum exists: expiry moves pairs from {@code DEFERRED} to
     * {@code ERROR}, so it mutates {@code entity_pair} and owes D34 the flow's
     * lock like everything else here.
     */
    DEFERRED_TTL_EXPIRY,

    /**
     * Reconciliation of a flow's sides against its pairs, and the cleanup of the
     * tombstones whose retention has run out (D22, D23, owned by
     * {@code deletions}).
     *
     * <p>The one mechanism by which the platform learns of a physical deletion:
     * a pull poll cannot see one, so {@code listChanged} never reports it and no
     * watermark can tell "deleted" from "unchanged since T".
     *
     * <p><b>The first kind that is scheduled for some flows and not others.</b>
     * Every other kind here is scheduled for every activated flow; this one is
     * scheduled only where the flow's document declares it (DEL-13), because
     * what it costs is reads of both external systems and the flow's advisory
     * lock, and what it enables cannot be undone.
     *
     * <p>Cleaning up an expired tombstone is a <em>step</em> of this job and not
     * a kind of its own: a kind whose handler does nothing in the ordinary case
     * still takes the flow's lock every tick to find out (D34).
     */
    RECONCILIATION_PASS,

    /**
     * Carrying attachment <b>bytes</b> between a pair's two sides (D16, owned
     * by {@code links-attachments}).
     *
     * <p><b>The one kind that releases the flow's lock and takes it again</b>,
     * and it is allowed to because it writes no {@code entity_pair} row: D16
     * requires that attachments not block field synchronization, and a hundred
     * megabytes moving under the lock delays that flow's poll tick by exactly
     * its own duration — so the two rules cannot both hold with the lock held
     * throughout. Reading what is to be carried and writing the result happen
     * under the lock; the bytes move between the two (ORCH-3, D145).
     *
     * <p>Scheduled only where the flow's document declares the transfer
     * (LINK-31) — the second kind here that is, after the reconciliation pass.
     */
    ATTACHMENT_TRANSFER,

    /**
     * Carrying comments between a pair's two sides (D18, D147, owned by
     * {@code comment-transfer}).
     *
     * <p>A kind of its own rather than a step of the poll tick — reading
     * comments costs a call per record, and a permanent refusal here would land
     * in the same tick as field changes and their incident bookkeeping — and
     * rather than a part of the attachment job, because that one puts the lock
     * down while bytes move (D145) and a comment's text needs no such
     * exception. <b>It holds the flow's lock for its whole duration</b>, like
     * every kind here except the one above.
     *
     * <p>Scheduled only where the flow's document declares the transfer
     * (CMT-4) — the third kind here that is.
     */
    COMMENT_TRANSFER
}
