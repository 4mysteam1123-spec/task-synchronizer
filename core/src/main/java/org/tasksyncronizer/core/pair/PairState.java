package org.tasksyncronizer.core.pair;

/**
 * The seven states an {@code entity_pair} can be in (D12) — the closed
 * vocabulary every other capability drives transitions on.
 *
 * <p>Closed on purpose. A capability that needs finer-grained cause
 * information records it as an incident ({@code sync_incident.code}, owned by
 * operator-console), never as an eighth state and never as a boolean column
 * duplicating one of these: an operator reading a pair's status has to be able
 * to reason about it without knowing which capability put it there.
 */
public enum PairState {

    /** A candidate pair discovered but not yet synchronized. */
    PENDING,

    /** The two sides agree, as of the persisted snapshot. */
    SYNCED,

    /** A conflict automatic resolution could not settle; waits for an operator. */
    NEEDS_ATTENTION,

    /** Waiting on a dependency that has been recorded as a deferred operation. */
    DEFERRED,

    /** Deleted on both sides — a tombstone, still a queryable row. */
    DELETED,

    /** Synchronization failed for a reason outside the pair's own data. */
    ERROR,

    /** A skip rule suppressed the pair's creation; a resting state, not a terminal one. */
    SKIPPED
}
