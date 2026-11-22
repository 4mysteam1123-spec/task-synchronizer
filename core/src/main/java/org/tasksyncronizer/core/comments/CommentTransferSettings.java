package org.tasksyncronizer.core.comments;

import java.time.Duration;
import java.time.ZoneId;
import java.util.Objects;

/**
 * What the <b>deployment</b> decides about carrying comments, as against what a
 * flow declares ({@link CommentSettings}).
 *
 * <p>Every number here answers a question about these nodes rather than about
 * any flow's data — how often they take a flow's lock to look for work, how
 * hard they read the external systems, and what clock a signature is rendered
 * against — which is why none of them is in the configuration document (the
 * border CD-13 draws for the poll interval).
 *
 * @param interval  how often a declaring flow's comment job runs
 * @param pairSides how many pair-sides one tick will look at. The unit of work
 *                  is a pair-side and a look is one external call, so this is
 *                  what bounds the first pass after the transfer is turned on —
 *                  which is a call per pair-side of the whole flow (CMT-7)
 * @param writes    how many comments one tick will write before leaving the
 *                  rest to the next. Checked <b>between</b> comments: a
 *                  pair-side cut off part way comes back by itself, because its
 *                  untransferred originals are what select it (CMT-8.2)
 * @param timeZone  the zone an attribution header renders its time in, named
 *                  explicitly in the text. A property of the organization these
 *                  nodes are deployed for and not of a document, and read once
 *                  per copy: a deployment that changes it changes what future
 *                  copies say and nothing about the ones that stand (CMT-5)
 */
public record CommentTransferSettings(
        Duration interval, int pairSides, int writes, ZoneId timeZone) {

    /** A tick every five minutes, as the attachment job has, and UTC. */
    public static final CommentTransferSettings DEFAULTS = new CommentTransferSettings(
            Duration.ofMinutes(5), 50, 200, ZoneId.of("UTC"));

    public CommentTransferSettings {
        Objects.requireNonNull(interval, "interval");
        Objects.requireNonNull(timeZone, "timeZone");
        if (interval.isZero() || interval.isNegative()) {
            throw new IllegalArgumentException("interval must be positive: " + interval);
        }
        if (pairSides <= 0) {
            throw new IllegalArgumentException("pairSides must be positive: " + pairSides);
        }
        if (writes <= 0) {
            throw new IllegalArgumentException("writes must be positive: " + writes);
        }
    }
}
