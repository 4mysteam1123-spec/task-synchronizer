package org.tasksyncronizer.core.changeapplication;

import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.Objects;

/**
 * The one algorithm §6.1 asks for, and the whole of it.
 *
 * <p>Applied identically whatever the unit of comparison is — one field, or
 * the record's existence — because "deleted" is a value of the input domain
 * ({@link ComparedValue#absent()}) rather than a path of its own (D14, D15,
 * APL-1).
 *
 * <p>{@link ComparedValue#unknown()} is the one input that is <em>not</em> a
 * value: a side whose mapping never reads the field cannot have moved it, so it
 * takes no part in this table rather than entering it as an absence (APL-1.4).
 *
 * <p>Field granularity is the caller's doing and the reason this takes three
 * values rather than three records: a record whose one field moved must not
 * escalate to a comparison of the whole record, or a pair with one contested
 * field would hold back every uncontested one (APL-4).
 */
public final class ThreeWayComparison {

    private ThreeWayComparison() {
    }

    /**
     * @param snapshot what the pair last agreed on (owned by {@code canon-model})
     * @param a        what side A carries now
     * @param b        what side B carries now
     */
    public static ThreeWayOutcome compare(ComparedValue snapshot, ComparedValue a, ComparedValue b) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(a, "a");
        Objects.requireNonNull(b, "b");

        // A side that maps the field at all is the only one that can have moved
        // it. Read as a value, "unknown" equals no snapshot hash and would make
        // a side that was never asked about the field look like one that had
        // just dropped it — and, the moment the other side edits that field,
        // like one that disagrees about it (APL-1.4).
        boolean movedA = a.known() && !a.equals(snapshot);
        boolean movedB = b.known() && !b.equals(snapshot);
        if (!movedA && !movedB) {
            return new ThreeWayOutcome.InAgreement();
        }
        if (!movedB) {
            return new ThreeWayOutcome.ChangedOnOneSide(SideLabel.A);
        }
        if (!movedA) {
            return new ThreeWayOutcome.ChangedOnOneSide(SideLabel.B);
        }
        // Both moved, so both know the field. Whether that is a conflict is
        // decided by the sides against each other and not against the snapshot:
        // two systems that arrived at one value have nothing for an operator to
        // settle, and §6.1's "both deleted" row says so in the table itself.
        return a.equals(b) ? new ThreeWayOutcome.Converged() : new ThreeWayOutcome.Diverged();
    }
}
