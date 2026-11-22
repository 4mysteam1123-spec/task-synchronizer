package org.tasksyncronizer.core.changeapplication;

import org.tasksyncronizer.core.flowconfig.SideLabel;

/**
 * What the three-way comparison found for one unit of comparison — a field, or
 * the record's existence (APL-1).
 *
 * <p>The truth table of §6.1 with its master arm left out: this capability
 * carries what nobody disputes and stops where somebody does.
 * {@code conflict-resolution} adds the tie-break <em>over</em>
 * {@link Diverged}, and no branch is reserved for it here — a stub is where a
 * default gets put a month later, and a default here is a master declared
 * outside the section master is declared in (CR-10).
 */
public sealed interface ThreeWayOutcome {

    /**
     * Neither side moved away from the snapshot (§6.1 row 1, APL-2). Nothing is
     * written, nothing is raised, and the snapshot stays where it is.
     */
    record InAgreement() implements ThreeWayOutcome {
    }

    /**
     * Exactly one side moved (§6.1 rows 2 and 3, APL-3). The value travels to
     * the other side, and which side moved is data rather than a declaration —
     * no master is needed to read this row.
     */
    record ChangedOnOneSide(SideLabel side) implements ThreeWayOutcome {
    }

    /**
     * Both sides moved, to the same value (§6.1 row 6 — "both deleted, a
     * tombstone" — and its living twin, both sides edited alike).
     *
     * <p>Not a conflict: there is nothing to choose between, and nothing to
     * carry either. What is behind is the <em>snapshot</em>, which is why this
     * is not folded into {@link InAgreement}: read as "nothing happened", the
     * pair would be compared afresh every tick for ever, and the crash window
     * between a write and its snapshot advance — the one place this row is
     * ordinarily reached — would present two agreeing systems to an operator as
     * a conflict.
     */
    record Converged() implements ThreeWayOutcome {
    }

    /**
     * Both sides moved, to different values (§6.1 rows 4, 5 and 7, APL-5).
     * Stopped and presented; resolved by nothing until {@code
     * conflict-resolution} declares a master.
     */
    record Diverged() implements ThreeWayOutcome {
    }
}
