package org.tasksyncronizer.core.changedetection;

import java.time.Duration;
import java.util.Objects;

/**
 * How much one poll cycle may do before it gives the flow's advisory lock back
 * (D34, §7.7).
 *
 * <p>A cycle is bounded for the same reason a backfill batch is, and against the
 * same competitor. The lock is held for a job's whole duration, so an unbounded
 * cycle would hold it for as long as the listing took — and the listing is not
 * always small: a flow that has never polled has observed nothing, so its lower
 * bound is the beginning of time (D37) and its first cycle sees the whole of
 * both sides. Left to run, it would lock out that flow's own backfill, which is
 * exactly the gating §7.7 forbids.
 *
 * <p><b>Stopping early is safe, and the overlap window is why.</b> Pages run in
 * ascending {@code updated_at} (D40), so a cycle that stops at its budget has
 * observed every record up to the one it stopped on; the watermark it commits is
 * that record's, and the next cycle asks from there less Δ — which re-reads the
 * boundary rather than stepping over it. Duplicates are free (D4); this is the
 * one place that matters.
 *
 * <p>Two bounds rather than one, because they fail in different directions. A
 * record count alone does not bound a cycle whose source is slow — a hundred
 * records can be a hundred pages. A time bound alone leaves the cycle's size at
 * the mercy of how fast the external system happens to be that minute, which is
 * not a number anyone can reason about when sizing a deployment.
 *
 * <p><b>The record budget is shared out, not spent first-come.</b> A cycle
 * divides it equally between the (selection, side) pairs it is going to poll and
 * rotates which one it starts with. Spent in a fixed order it was not a budget
 * but a race: one side changing faster than the whole budget consumed it every
 * cycle, and every other side and selection of that flow was never polled at all
 * — permanently, silently, since a side that is never polled writes no watermark
 * row and so registers no staleness gauge either.
 *
 * <p><b>And the D69 sweep counts in its own units.</b> A suppressed pair is not
 * a record: it costs one read of an external system, but it is selected by a
 * different query, bounded by a different concern and drains as a backlog rather
 * than arriving as a stream. Deducted from the record budget, a few hundred
 * suppressed pairs left a tick with nothing to poll with and the flow detected no
 * changes at all — for as long as the backlog lasted.
 *
 * <p><b>The same holds for the two steps operator-console adds</b> (OPS-18):
 * an accepted decision is not a record and neither is an open incident, and
 * deducting either from the record budget is the identical defect — a flow that
 * stops detecting changes because something else was busy.
 *
 * @param records      the most records a cycle handles before stopping, shared
 *                     out between the sides it polls
 * @param skippedPairs the most suppressed pairs its D69 sweep re-evaluates,
 *                     bounding a query of its own
 * @param decisions    the most accepted operator decisions a cycle applies
 *                     (OPS-8), bounding a query of its own
 * @param incidents    the most open incidents a cycle re-evaluates on the pull
 *                     (OPS-10), bounding a query of its own
 * @param links        the most pairs whose owed links a cycle writes (LINK-25),
 *                     bounding a query of its own. Not deducted from {@code
 *                     records} for the reason the sweep is not: a pair owed a
 *                     link is not a record the cycle read, and subtracting one
 *                     from the other would leave a cycle with nothing to poll
 *                     with — the flow detecting no changes for as long as the
 *                     backlog lasted
 * @param rereads      the most re-reads a verdict owed that a cycle carries out
 *                     (CD-23, D150), bounding a query of its own. Not deducted
 *                     from {@code records} either: one decision over a large
 *                     cause owes every pair of it, and subtracted from the poll
 *                     it would leave the tick after the decision polling
 *                     nothing
 * @param time         the longest a cycle keeps the flow's lock, checked between
 *                     pages — a cycle never abandons a page it has already read
 */
public record PollBudget(
        int records, int skippedPairs, int decisions, int incidents, int links, int rereads,
        Duration time) {

    public PollBudget {
        Objects.requireNonNull(time, "time");
        if (records < 1) {
            throw new IllegalArgumentException("a cycle that handles no records never detects anything");
        }
        if (skippedPairs < 1) {
            throw new IllegalArgumentException(
                    "a sweep that re-evaluates no pair never releases one, so a rule edit would never"
                            + " reach a suppressed record");
        }
        if (decisions < 1) {
            throw new IllegalArgumentException(
                    "a cycle that applies no decision leaves every operator decision pending for ever,"
                            + " and the console has already told the operator it would be applied");
        }
        if (incidents < 1) {
            throw new IllegalArgumentException(
                    "a cycle that re-evaluates no incident makes a document edit reach nothing that"
                            + " the edit fixed (D69)");
        }
        if (links < 1) {
            throw new IllegalArgumentException(
                    "a cycle that writes no owed link never carries a link change at all: the"
                            + " detection would keep finding it and the carrier row would stand");
        }
        if (rereads < 1) {
            throw new IllegalArgumentException(
                    "a cycle that re-reads nothing leaves every verdict on a pair's incident owed for"
                            + " ever, while the decision already reads as applied");
        }
        if (time.isZero() || time.isNegative()) {
            throw new IllegalArgumentException("a cycle needs some time to read its first page");
        }
    }

    /**
     * Every bound at the same number as the poll's, which is the default sizing.
     *
     * <p>Equal rather than tuned because the three non-record bounds all drain
     * backlogs whose size nobody knows in advance, and a number chosen without a
     * measurement is better read as "the same order as a cycle's work" than as a
     * decision.
     */
    public static PollBudget of(int records, Duration time) {
        return new PollBudget(records, records, records, records, records, records, time);
    }

    public static PollBudget of(int records, int skippedPairs, Duration time) {
        return new PollBudget(records, skippedPairs, skippedPairs, skippedPairs, skippedPairs, skippedPairs, time);
    }
}
