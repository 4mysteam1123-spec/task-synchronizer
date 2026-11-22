package org.tasksyncronizer.core.canon;

import java.util.Set;
import java.util.UUID;

/**
 * Which pairs a rebasing pass may not recompute, asked once per pair (D116,
 * RR-9).
 *
 * <p><b>Why rebasing has to ask at all.</b> Its whole contract is to take the
 * current state of both sides for agreed by definition and align the snapshot
 * to it without producing a conflict (D48) — which is correct exactly while
 * there is nothing outstanding left to lose. A pair stopped in the middle of a
 * per-revision replay has an outstanding remainder by construction: the
 * revisions after the point it stopped at. Recomputed, its snapshot would say
 * the partial history is the whole of it, and the invariant D111 exists to
 * protect would be lost by a second route, silently.
 *
 * <p><b>A required argument and not a default.</b> Rebasing cannot answer the
 * question itself — what holds a pair is an open incident no applied decision
 * has answered since it last fired, which lives in another capability's store —
 * and a parameter that could be left out is a rule that is followed until
 * somebody writes the shorter call. {@link #none()} exists for a context that
 * genuinely has no such store, and says so at the call site.
 */
@FunctionalInterface
public interface RebaseHold {

    /** Whether something outstanding holds this pair's snapshot where it is. */
    boolean holds(UUID pairId);

    /** For a context with no incident store: nothing is outstanding anywhere. */
    static RebaseHold none() {
        return pairId -> false;
    }

    /** Exactly these pairs, which is what a pass reads once per flow. */
    static RebaseHold of(Set<UUID> pairIds) {
        Set<UUID> copy = Set.copyOf(pairIds);
        return copy::contains;
    }
}
