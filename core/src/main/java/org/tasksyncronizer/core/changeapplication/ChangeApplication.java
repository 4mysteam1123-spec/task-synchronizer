package org.tasksyncronizer.core.changeapplication;

import org.jooq.DSLContext;
import org.tasksyncronizer.core.initialload.LoadedRecord;

/**
 * What a detecting pass does with a record whose {@code entity_pair} row
 * already exists (CD-19, APL-8).
 *
 * <p>A port with a no-op default, like {@code IncidentReview} beside it in the
 * same tick: a deployment that has not been given an applier detects and
 * creates exactly as {@code change-detection} shipped, and the difference is
 * one bean rather than a branch inside the cycle.
 *
 * <p>Handed the {@link DSLContext} of the tick rather than opening one, for the
 * reason every writer of a flow's rows is: that context is the connection
 * holding the flow's advisory lock (D34).
 */
@FunctionalInterface
public interface ChangeApplication {

    /**
     * Carries whatever this record's pair owes, in either direction, and stops
     * on whatever is contested.
     *
     * <p>Given a record that has no pair, or one whose pair is not
     * {@code SYNCED}, it does nothing: creating is the sink's, and a pair
     * parked on a rule, a dependency or an operator is not a pair anything may
     * write around.
     *
     * <p><b>It does not read the flow's document.</b> The tick has already read
     * one, and a second read could return a newer version than the tick is
     * stamping decisions with ({@link ConfiguredSelection}).
     *
     * @param selection the flow's document as this tick read it, resolved for
     *                  the selection {@code record} belongs to
     */
    void apply(LoadedRecord record, ConfiguredSelection selection, DSLContext lockedContext);

    /** For a deployment that detects and creates but does not apply (CD-19). */
    static ChangeApplication none() {
        return (record, selection, lockedContext) -> { };
    }
}
