package org.tasksyncronizer.core.initialload;

import java.time.Duration;
import java.util.Objects;

/**
 * How much one batch of a backfill may do before it gives the flow's advisory
 * lock back (D34, §7.7).
 *
 * <p>Three bounds rather than one, because they fail in different directions. A
 * record count alone does not bound a batch whose source is slow or whose
 * history is deep — a hundred records can be a hundred pages and a thousand
 * writes (D89). A time bound alone leaves the batch's size at the mercy of how
 * fast the external system happens to be that minute, which is not a number
 * anyone can reason about when sizing a load. And neither bounds one record: a
 * deadline is checked between pages, so a single entity with a deep history
 * would otherwise replay every revision it has, synchronously, under the lock.
 *
 * @param records   the most records a batch reads before stopping
 * @param time      the longest a batch keeps the flow's lock before stopping,
 *                  checked between pages — a batch never abandons a page it has
 *                  already read
 * @param revisions the most revisions one entity's replay applies before
 *                  yielding; a replay that stops there keeps its pair in
 *                  {@code PENDING} and is finished by the resume pass of a
 *                  later batch (D84, D86)
 */
public record InitialLoadBatchBudget(int records, Duration time, int revisions) {

    /**
     * What a batch bounds one entity's replay by when the deployment says
     * nothing. High enough that an ordinary history is applied in one go, low
     * enough that a pathological one yields rather than holding the lock for
     * its whole depth.
     */
    public static final int DEFAULT_REVISIONS = 200;

    public InitialLoadBatchBudget {
        Objects.requireNonNull(time, "time");
        if (records < 1) {
            throw new IllegalArgumentException("a batch that reads no records never finishes a load");
        }
        if (time.isZero() || time.isNegative()) {
            throw new IllegalArgumentException("a batch needs some time to read its first page");
        }
        if (revisions < 1) {
            throw new IllegalArgumentException("a replay that applies no revision never creates anything");
        }
    }

    public static InitialLoadBatchBudget of(int records, Duration time) {
        return new InitialLoadBatchBudget(records, time, DEFAULT_REVISIONS);
    }

    public static InitialLoadBatchBudget of(int records, Duration time, int revisions) {
        return new InitialLoadBatchBudget(records, time, revisions);
    }
}
