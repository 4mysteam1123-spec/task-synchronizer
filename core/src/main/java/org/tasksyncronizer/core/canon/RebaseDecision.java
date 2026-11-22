package org.tasksyncronizer.core.canon;

import java.util.Objects;
import java.util.UUID;

/**
 * What a rebasing pass may do with one pair: recompute it, or leave it exactly
 * as it is (D48, D116).
 *
 * <p>Two cases rather than a nullable plan, because the difference matters to
 * the pass in two ways at once — it must not persist anything for a pair it was
 * told to leave alone, and it must publish how many pairs it left alone, which
 * is the operational signal that the pass did not cover the flow's whole
 * selection (RR-9).
 */
public sealed interface RebaseDecision {

    /** The pair this decision is about. */
    UUID pairId();

    /** The pair may be realigned, and this is what realigning it would change. */
    record Rebase(RebasePlan plan) implements RebaseDecision {

        public Rebase {
            Objects.requireNonNull(plan, "plan");
        }

        @Override
        public UUID pairId() {
            return plan.pairId();
        }
    }

    /**
     * The pair is left untouched: its snapshot, its hashes and its replay
     * progress stay exactly where they are.
     *
     * <p>No plan is produced for it at all — not even an unapplied one. A plan
     * is what {@link Rebaser#apply} takes, and a skipped pair that carried one
     * would be one forgetful line away from being persisted.
     */
    record Skipped(UUID pairId) implements RebaseDecision {

        public Skipped {
            Objects.requireNonNull(pairId, "pairId");
        }
    }
}
