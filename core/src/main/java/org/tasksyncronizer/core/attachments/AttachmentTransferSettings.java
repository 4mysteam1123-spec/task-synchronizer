package org.tasksyncronizer.core.attachments;

import java.time.Duration;
import java.util.Objects;

/**
 * What the <b>deployment</b> decides about carrying attachment bytes, as
 * against what a flow declares ({@link AttachmentSettings}).
 *
 * <p>Both numbers here answer questions about these nodes rather than about any
 * flow's data, which is why neither is in the configuration document (LINK-30,
 * LINK-31, and the same border CD-13 draws for the poll interval): how often
 * these nodes take a flow's lock to look for work, and how much of their own
 * disk one transfer may occupy.
 *
 * @param interval      how often a declaring flow's attachment job runs
 * @param maxSizeBytes  the largest single attachment this deployment will spill
 *                      onto its disk, or {@code -1} for "no limit" — which is
 *                      the default, and deliberately. A finite default would be
 *                      a number the platform invented: the first operator whose
 *                      project documentation runs to two hundred megabytes
 *                      would find it as incidents about healthy files, and
 *                      refusing to activate a flow without one would be
 *                      refusing over a parameter most deployments do not need.
 *                      Where no limit is set nothing is cut off by size at all,
 *                      and the platform does not pretend to have protected
 *                      anything (LINK-30.7)
 * @param budget        how much one tick of the job will move before leaving the
 *                      rest to the next
 */
public record AttachmentTransferSettings(Duration interval, long maxSizeBytes, AttachmentBudget budget) {

    /** No limit, a tick every five minutes, and the default budget. */
    public static final AttachmentTransferSettings DEFAULTS =
            new AttachmentTransferSettings(Duration.ofMinutes(5), -1, AttachmentBudget.DEFAULTS);

    public AttachmentTransferSettings {
        Objects.requireNonNull(interval, "interval");
        Objects.requireNonNull(budget, "budget");
        if (interval.isZero() || interval.isNegative()) {
            throw new IllegalArgumentException("interval must be positive: " + interval);
        }
    }
}
