package org.tasksyncronizer.core.operatorconsole;

import org.jooq.DSLContext;

import java.time.Instant;
import java.util.UUID;

/**
 * The two steps this capability adds to a flow's tick: applying the decisions an
 * operator accepted, and re-evaluating incidents whose configuration has since
 * changed (OPS-8, OPS-10, OPS-18).
 *
 * <p><b>Before the poll.</b> An operator's decision is the freshest information
 * there is about a flow, and the poll has to work against the corrected state
 * rather than against one the operator has just overridden.
 *
 * <p><b>Each step under its own bound</b>, never deducted from the poll's record
 * budget: neither a decision nor an incident is a record, and subtracting one
 * from the other leaves the tick with nothing to poll with, so the flow stops
 * detecting changes altogether. That caution is the suppressed-pair sweep's,
 * paid for once already.
 *
 * <p><b>These two steps run in the poll tick and nowhere else.</b> Decisions
 * arrive rarely, the one-tick delay is already what the console tells the
 * operator (OPS-8.2), and a job that carried a whole cycle's budgets and failure
 * boundaries in order to do nothing would pay for them on every execution. The
 * threshold and the closing of incidents are the opposite case: those must run
 * in every job, because that is where an explosion and a success happen
 * (OPS-9, OPS-11).
 */
public interface IncidentReview {

    /**
     * Applies the decisions an operator has accepted for this flow, oldest
     * first (OPS-8).
     *
     * <p>Applying does not close the incident: a decision that did not work has
     * to leave the row open with its count moving (OPS-9). What it does is put
     * the pair back to work and mark the decision consumed, so a decision is
     * acted on once rather than retried on the operator's behalf every tick.
     *
     * @return how many decisions this tick took off the queue, whatever their
     *         outcome
     */
    int applyAcceptedDecisions(
            UUID flowId, long runningVersion, int budget, Instant deadline, DSLContext lockedContext);

    /**
     * Offers again every open incident this flow raised under some other
     * configuration version — the pull half of D69 (OPS-10).
     *
     * <p>A comparison, not a notification. The save path holds no flow lock,
     * runs on whichever node took the request (N11), and a lost signal is
     * undetectable — the incidents would simply stay open for ever with nobody
     * to ask. The suppressed-pair sweep settled this for pairs; this is the same
     * mechanic for incidents.
     *
     * <p>What the pull cannot cover is everything the platform does not observe:
     * a right granted in the external system, corrected data, a filled-in
     * directory. Those need the explicit decision, which is why both exist.
     *
     * @return how many incidents this tick reached a verdict on
     */
    int reevaluateOutdatedIncidents(
            UUID flowId, long runningVersion, int budget, Instant deadline, DSLContext lockedContext);

    /** For a context with no incident store: nothing accepted, nothing to review. */
    static IncidentReview none() {
        return new IncidentReview() {

            @Override
            public int applyAcceptedDecisions(
                    UUID flowId, long version, int budget, Instant deadline, DSLContext dsl) {
                return 0;
            }

            @Override
            public int reevaluateOutdatedIncidents(
                    UUID flowId, long version, int budget, Instant deadline, DSLContext dsl) {
                return 0;
            }
        };
    }
}
