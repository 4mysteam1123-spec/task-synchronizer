package org.tasksyncronizer.core.dryrun;

import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.Objects;

/**
 * What asking for the history answered — the plan, a page of it, or one of the
 * refusals that stop it before there is anything to walk (DRY-8 — DRY-11).
 *
 * <p>The refusals are the dry run's own (DRY-11), for the same reason: "there is
 * no such record", "access was refused" and "the system did not answer" send an
 * operator to three different places.
 */
public sealed interface RevisionFeedOutcome {

    /** What walking the history would cost, before any of it is walked. */
    record Planned(RevisionFeedPlan plan) implements RevisionFeedOutcome {

        public Planned {
            Objects.requireNonNull(plan, "plan");
        }
    }

    record Computed(RevisionFeed feed) implements RevisionFeedOutcome {

        public Computed {
            Objects.requireNonNull(feed, "feed");
        }
    }

    record UnknownSelection(String selection) implements RevisionFeedOutcome {
    }

    record UnservedConnector(SideLabel side, String connector) implements RevisionFeedOutcome {
    }

    /** The system refused the read; never reported as an absent record (CONN-21). */
    record AccessDenied(String detail) implements RevisionFeedOutcome {
    }

    record SystemUnavailable(String detail) implements RevisionFeedOutcome {
    }
}
