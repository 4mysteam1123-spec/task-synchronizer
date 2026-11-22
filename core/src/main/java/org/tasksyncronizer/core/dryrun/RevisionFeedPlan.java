package org.tasksyncronizer.core.dryrun;

import java.util.Objects;

/**
 * What walking the record's history would cost, answered before any of it is
 * walked (DRY-9.2).
 *
 * <p>Enumerating the revisions costs one call and gives the length straight
 * away, while the feed itself costs one call per revision — so the operator is
 * told what they are about to ask of somebody else's system, and the feed is
 * computed only once they have said yes.
 *
 * @param revisions how long the history is, and {@code 0} when there is none to
 *                  have a length
 * @param reads     how many calls to the external system walking the whole of it
 *                  would take, the enumeration already made included
 */
public record RevisionFeedPlan(RevisionAvailability availability, int revisions, int reads) {

    public RevisionFeedPlan {
        Objects.requireNonNull(availability, "availability");
        if (revisions < 0 || reads < 0) {
            throw new IllegalArgumentException("a history is not shorter than nothing");
        }
    }

    static RevisionFeedPlan unavailable(RevisionAvailability availability) {
        return new RevisionFeedPlan(availability, 0, 0);
    }

    /** One read per revision, plus the enumeration that produced this plan. */
    static RevisionFeedPlan of(int revisions) {
        return new RevisionFeedPlan(RevisionAvailability.AVAILABLE, revisions, revisions + 1);
    }
}
