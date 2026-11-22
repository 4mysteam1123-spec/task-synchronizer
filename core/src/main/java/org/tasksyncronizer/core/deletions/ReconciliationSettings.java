package org.tasksyncronizer.core.deletions;

import java.time.Duration;
import java.util.Objects;

/**
 * What a <em>deployment</em> decides about reconciliation (DEL-2, DEL-6).
 *
 * <p>Three numbers, and none of them is a key of the flow's document — a
 * document declaring one is refused by that name (DEL-6.1). Each answers a
 * question that belongs to whoever runs these nodes rather than to whoever
 * configures a flow: how often the nodes take a flow's advisory lock, how much
 * of an external system they are willing to read while holding it, and how many
 * rows this deployment is prepared to keep for ever.
 *
 * <p><b>All four have a property behind them</b>, which is what makes the
 * paragraph above true rather than merely intended: the interval is {@code
 * tasksyncronizer.activation.reconciliation-interval} (activation reads it too),
 * and the other three are {@code tasksyncronizer.deletions.reads},
 * {@code .time} and {@code .tombstone-retention}. {@link #DEFAULTS} is what a
 * deployment that sets none of them gets, and not the only value it can have —
 * with the document refusing these keys by name, a constant here would leave an
 * operator with nowhere at all to say how much of their external system this
 * may read.
 *
 * <p><b>The read budget is its own, and not a share of {@link
 * org.tasksyncronizer.core.changedetection.PollBudget}.</b> The pass is a job
 * kind with a tick and an interval of its own, so there is no share of the
 * poll's budget for it to take — and taken from there, it would be subtracted
 * from carrying changes in favour of an enumeration that is under no obligation
 * to hurry, tying two intervals that are chosen independently.
 *
 * <p><b>Shared out between the (selection, side) pairs, by CD-16's rule and for
 * CD-16's reason.</b> Spent first-come, an enumeration that used a whole tick on
 * one side would leave the others unreconciled for ever and in silence.
 *
 * @param interval          how often a declaring flow's reconciliation pass
 *                          takes its advisory lock. The asymmetry this creates
 *                          is named rather than mitigated (D75): deletions are
 *                          observed at this rhythm and field changes at the poll
 *                          interval's, so a deletion is an order of magnitude
 *                          likelier to meet an independent edit than an ordinary
 *                          field change is — and a flow that needs a tighter one
 *                          cannot declare it, exactly as it cannot declare a
 *                          tighter poll interval
 * @param reads             the most identifiers one tick of the pass reads,
 *                          shared out between the (selection, side) pairs it
 *                          reconciles. It bounds the enumeration and the
 *                          addressed reads that confirm candidates alike, since
 *                          both are reads of the external system made under the
 *                          flow's lock
 * @param time              the longest one tick keeps the flow's lock, checked
 *                          between pages — a tick never abandons a page it has
 *                          already read
 * @param tombstoneRetention how long a pair whose record is gone from both sides
 *                          stays queryable before its row is cleaned up (D23).
 *                          It is a window of <em>recognizability</em> rather
 *                          than a depth of history: while the tombstone stands,
 *                          a record that comes back is recognized as a
 *                          restoration, and after the row is gone the ordinary
 *                          creation path makes a second counterpart for it,
 *                          silently (F17, F13)
 */
public record ReconciliationSettings(
        Duration interval, int reads, Duration time, Duration tombstoneRetention) {

    /**
     * What a deployment that sets nothing gets.
     *
     * <p>A day for the interval, which is the rhythm D75 assumes when it puts
     * deletion detection two orders of magnitude behind field changes; five
     * hundred reads and two minutes, sized like the poll cycle's own bounds
     * because the work is the same kind of work; thirty days of tombstone,
     * which is longer than any recycle bin an operator is likely to empty by
     * hand and short enough that the table does not grow without limit.
     */
    public static final ReconciliationSettings DEFAULTS = new ReconciliationSettings(
            Duration.ofHours(24), 500, Duration.ofMinutes(2), Duration.ofDays(30));

    public ReconciliationSettings {
        requirePositive(interval, "interval");
        requirePositive(time, "time");
        requirePositive(tombstoneRetention, "tombstoneRetention");
        if (reads < 1) {
            throw new IllegalArgumentException(
                    "a pass that reads nothing never finishes an enumeration, so it never concludes"
                            + " anything and no deletion is ever detected");
        }
    }

    private static void requirePositive(Duration value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(name + " must be positive: " + value);
        }
    }
}
