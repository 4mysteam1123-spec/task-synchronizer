package org.tasksyncronizer.core.orchestration;

import org.jooq.DSLContext;

import java.util.UUID;

/**
 * What a {@link FlowJobKind} actually does. This is the extension point for
 * every capability that owns scheduled work: entity-pair-lifecycle (poll/merge
 * tick, initial load), revision-replay-steady-state, cross-flow-dependencies
 * (recompute tick), and any future job type — including the db-scheduler-based
 * retry tier of connector-contract (D35).
 *
 * <p><b>The exclusivity contract is structural, not documentary.</b> A handler
 * is only ever invoked by {@link FlowJobScheduler} from inside
 * {@link FlowLock#tryRunExclusively}, and the {@link DSLContext} it is handed
 * is the connection holding that flow's advisory lock. Doing the flow's work
 * through that context is therefore all a handler has to do to satisfy D34 —
 * and conversely, a handler that reaches for its own connection or data source
 * steps outside the lock and reintroduces exactly the cross-node interleaving
 * the lock exists to prevent.
 *
 * <p>A handler is expected to be idempotent per tick: db-scheduler guarantees
 * a given execution runs on one node at a time, and reschedules a failed
 * execution, so the same tick's work can be attempted more than once.
 */
@FunctionalInterface
public interface FlowJobHandler {

    /**
     * The same, for the one job kind that is allowed to put the flow's lock
     * down while it works an external system and take it up again (D145,
     * ORCH-3).
     *
     * <p>Defaulted to ignoring the window, so that every other handler stays
     * what it was: the exception is opted into, never inherited.
     */
    default void run(UUID flowId, DSLContext lockedContext, FlowLockWindow window) {
        run(flowId, lockedContext);
    }

    /**
     * @param flowId        the flow whose rows this invocation may mutate — and
     *                      only this flow's
     * @param lockedContext database access over the connection holding the
     *                      flow's advisory lock
     */
    void run(UUID flowId, DSLContext lockedContext);
}
