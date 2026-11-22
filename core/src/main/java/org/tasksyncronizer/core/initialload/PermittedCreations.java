package org.tasksyncronizer.core.initialload;

import org.jooq.DSLContext;

import java.time.Instant;
import java.util.UUID;

/**
 * The pass that creates the counterparts of pairs carrying the permit to
 * create (IL-21, PAIR-25), as the batch sees it.
 *
 * <p>A port, as {@link ReplayResumer} is, so the batch depends on the pass and
 * not on connectors, pairs and the creation path — and so a deployment wired
 * without it simply runs none.
 */
@FunctionalInterface
public interface PermittedCreations {

    /**
     * @param budget   the most pairs to work on in this batch
     * @param deadline when the batch gives the flow's lock back — checked
     *                 between pairs, never inside one
     * @return how many pairs this pass worked on, in the unit the batch's
     *         budget counts (IL-6.4)
     */
    int create(UUID flowId, String selection, int budget, Instant deadline, DSLContext lockedContext);

    /** For a deployment wired without the pass. */
    static PermittedCreations none() {
        return (flowId, selection, budget, deadline, lockedContext) -> 0;
    }
}
