package org.tasksyncronizer.core.initialload;

import org.jooq.DSLContext;

/**
 * What a batch does with each record it read.
 *
 * <p>The seam between paging and meaning. Matching a record to a counterpart
 * (§3), creating one where there is none (§6) and deferring one whose
 * dependency has not arrived yet (§6) all happen here — and all of them write
 * {@code entity_pair} rows, which is why the sink is handed the batch's
 * {@link DSLContext} rather than opening one: that context is the connection
 * holding the flow's advisory lock (D34).
 */
@FunctionalInterface
public interface LoadedRecordSink {

    /**
     * @return whether this record caused a write to the counterpart system —
     *         a counterpart created for a record that had none. False for a
     *         record already paired, one a rule suppressed, and one deferred on
     *         a dependency.
     *
     *         <p>Returned rather than counted by the sink itself, because the
     *         number belongs to the <em>pass</em>: the backfill accumulates it
     *         in its progress row so an operator sees it on any node (OPS-14),
     *         while a steady-state cycle over the same sink has no progress row
     *         to accumulate into and ignores it. A counter kept inside the sink
     *         could not tell the two callers apart, and would inflate a finished
     *         backfill's totals for as long as the flow ran.
     */
    boolean accept(LoadedRecord record, DSLContext lockedContext);

    /**
     * Reads the source side and does nothing with it — what the batch does
     * until matching and creation land.
     */
    static LoadedRecordSink ignoring() {
        return (record, lockedContext) -> false;
    }
}
