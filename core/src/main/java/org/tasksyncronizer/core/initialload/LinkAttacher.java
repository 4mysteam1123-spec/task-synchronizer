package org.tasksyncronizer.core.initialload;

import org.jooq.DSLContext;
import org.tasksyncronizer.core.links.LinkOrigin;

import java.time.Instant;
import java.util.UUID;

/**
 * The phase that gives a created entity the links it was created without (D29,
 * D31) — a phase of the load, run after a selection's records have been
 * read, because a link can only be written once the record it names has a
 * counterpart to point at.
 */
@FunctionalInterface
public interface LinkAttacher {

    /**
     * Attaches what it can of this selection's outstanding links, and defers
     * the pairs whose targets have not been loaded yet.
     *
     * @param origin  whose rows this run is for. A tick takes only its own:
     *                a load row closed by a poll tick would report a selection
     *                backfilled on the strength of a pass that never ran
     *                (IL-9.8)
     * @param records the most entities this pass may attach before returning
     *                the flow's lock (D34)
     * @return how many entities it attached, in the same currency the batch's
     *         budget is counted in
     */
    int attach(UUID flowId, String selection, LinkOrigin origin, int records, Instant deadline,
            DSLContext lockedContext);

    /** A deployment with no link pass — attaches nothing and reports it. */
    static LinkAttacher none() {
        return (flowId, selection, origin, records, deadline, lockedContext) -> 0;
    }
}
