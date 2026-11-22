package org.tasksyncronizer.core.coverage;

import java.time.Duration;
import java.util.Objects;

/**
 * How much one page of an enumeration may read (COV-16).
 *
 * <p>A <b>deployment's</b> parameter, never the flow document's and never the
 * caller's. Its question belongs to whoever runs these nodes and is answerable
 * only against the external system they point at — the same ground on which the
 * job intervals and the backfill's batch budget are deployment properties. Left
 * to the caller, a page size would let one request read a whole selection.
 *
 * <p>Two bounds rather than one, for the reason the backfill's batch has three:
 * a record count does not bound a page whose source is slow, and a deadline
 * alone leaves the page's size at the mercy of how fast that system happens to
 * be this minute — which is not a number anyone can reason about when sizing a
 * report.
 *
 * @param records the most records one page reads before it stops
 * @param time    the longest one page spends reading, checked between the
 *                connector's own pages — a page never abandons one it has
 *                already read, because what was read was paid for
 */
public record CoverageBudget(int records, Duration time) {

    public CoverageBudget {
        Objects.requireNonNull(time, "time");
        if (records < 1) {
            throw new IllegalArgumentException("a page that reads no record never finishes an enumeration");
        }
        if (time.isZero() || time.isNegative()) {
            throw new IllegalArgumentException("a page needs some time to read its first records");
        }
    }
}
