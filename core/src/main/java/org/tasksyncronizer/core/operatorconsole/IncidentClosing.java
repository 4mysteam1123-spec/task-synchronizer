package org.tasksyncronizer.core.operatorconsole;

import org.jooq.DSLContext;

import java.util.UUID;

/**
 * How a job that processes pairs closes the incidents of the pairs it put right
 * (OPS-9).
 *
 * <p><b>Success closes an incident; the operator's decision does not.</b> An
 * incident closed on the insertion of a {@code resolution} and reopened moments
 * later reads to an operator as a new problem, when it is their own fix not
 * having worked. Closed on success instead, a failed fix leaves the row open
 * with its count moving, which says exactly that.
 *
 * <p><b>Any</b> success closes it, not only one a retry caused: an incident
 * whose cause was fixed and whose pair was then handled by an ordinary poll —
 * its record having changed by itself — would otherwise stay open for ever and
 * go on counting towards the threshold (OPS-11).
 *
 * <p>A port for the reason the load's other collaborators are ports: a
 * deployment or a test without the store runs {@link #none()} rather than a
 * second, quieter implementation of the same idea.
 */
@FunctionalInterface
public interface IncidentClosing {

    /**
     * Notes what is stuck before the job does its work.
     *
     * <p>Called at the top of a job that processes pairs — the backfill batch
     * and the poll cycle. The TTL sweep is not one: it only ever moves pairs to
     * {@code ERROR}, so nothing there goes through.
     */
    Session open(DSLContext dsl, UUID flowId);

    /** One job execution's view of what was stuck when it began. */
    @FunctionalInterface
    interface Session {

        /**
         * Closes the incidents of those pairs this job moved into a healthy
         * state. Called once, at the end, whatever the job's outcome.
         */
        void closeWhatWentThrough(DSLContext dsl);
    }

    /** For a context with no incident store: nothing was noted, nothing closes. */
    static IncidentClosing none() {
        return (dsl, flowId) -> context -> { };
    }
}
