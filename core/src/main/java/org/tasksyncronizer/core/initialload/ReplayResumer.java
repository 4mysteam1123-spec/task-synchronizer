package org.tasksyncronizer.core.initialload;

import org.jooq.DSLContext;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.time.Instant;
import java.util.UUID;

/**
 * The pass that finishes replays an interruption or a revision budget left
 * half-done, as the batch sees it.
 *
 * <p>A port so the batch depends on the pass rather than on pairs, lifecycle
 * and mapping — and so a deployment that does no per-revision creation runs no
 * such pass at all.
 */
@FunctionalInterface
public interface ReplayResumer {

    /**
     * @param budget   the most entities to work on in this batch
     * @param deadline when the batch gives the flow's lock back, whatever is
     *                 left — checked between entities, never inside one
     * @return how many entities this pass worked on, in the same unit the
     *         batch's budget counts: an entity whose history outruns the
     *         revision bound costs one here and continues on the next batch
     */
    int resume(
            UUID flowId,
            String selection,
            SideLabel sourceSide,
            int budget,
            Instant deadline,
            DSLContext lockedContext);

    /** For a deployment with no per-revision creation: nothing is ever half-done. */
    static ReplayResumer none() {
        return (flowId, selection, sourceSide, budget, deadline, lockedContext) -> 0;
    }
}
