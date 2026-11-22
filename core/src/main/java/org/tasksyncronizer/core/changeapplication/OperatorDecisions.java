package org.tasksyncronizer.core.changeapplication;

import org.jooq.DSLContext;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * What {@code conflict-decisions} answers the applying half: the decisions an
 * operator took about this pair, and where their outcome and what they destroy
 * are written (DEC-1, DEC-7, DEC-8, D153).
 *
 * <p><b>A port, in the form of {@link MasterRule}, {@link DeletionTransfer} and
 * {@link Restoration}.</b> An operator's decision is a one-off master of one
 * event of one pair, and it is executed where the rule is asked and by the
 * paths the rule's outcomes take — the one write of a changed field, the one
 * deletion transfer, the one rebinding. A second executor reading and writing
 * the external system for itself would part company with the first on the
 * first field with a link (D153). What this half cannot answer is whether such
 * a decision exists, which is another capability's store.
 *
 * <p>{@link #none()} is a supported shape: a deployment that offers no decisions
 * executes none, and every pair behaves exactly as before.
 */
public interface OperatorDecisions {

    /**
     * The decisions about this pair a tick has taken and nobody has settled,
     * oldest first. Asked of every delivered record that has a pair; the store
     * keeps the question an empty index lookup in a flow nobody decided anything
     * about.
     */
    List<OperatorDecision> openFor(DSLContext dsl, UUID pairId);

    /** Records that a decision was carried out (DEC-7). */
    void applied(DSLContext dsl, UUID decisionId);

    /**
     * Records that a decision was not carried out, and why — {@code stale}
     * where what was shown no longer stands (DEC-6), refused where the tick
     * could not carry it out (DEC-7).
     */
    void notApplied(DSLContext dsl, UUID decisionId, boolean stale, String reason);

    /**
     * Writes the row for a value an operator's decision is about to destroy, in
     * a unit of work of its own and before the external write (DEC-8, CR-8.2).
     */
    void recordDiscarded(DSLContext dsl, DiscardedValue discarded);

    /** Marks the rows whose write went through, in the caller's unit of work (CR-8.2). */
    void confirmDiscarded(DSLContext unit, Collection<DiscardedValue> discarded);

    /** A deployment that offers no decisions: there are none to carry out. */
    static OperatorDecisions none() {
        return new OperatorDecisions() {

            @Override
            public List<OperatorDecision> openFor(DSLContext dsl, UUID pairId) {
                return List.of();
            }

            @Override
            public void applied(DSLContext dsl, UUID decisionId) {
                // Unreachable while `openFor` answers nothing.
            }

            @Override
            public void notApplied(DSLContext dsl, UUID decisionId, boolean stale, String reason) {
                // Likewise.
            }

            @Override
            public void recordDiscarded(DSLContext dsl, DiscardedValue discarded) {
                // Likewise.
            }

            @Override
            public void confirmDiscarded(DSLContext unit, Collection<DiscardedValue> discarded) {
                // Likewise.
            }
        };
    }
}
