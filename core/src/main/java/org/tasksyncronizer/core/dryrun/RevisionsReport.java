package org.tasksyncronizer.core.dryrun;

import java.util.Objects;

/**
 * What is known about the record's history before any of it is walked (DRY-8,
 * DRY-9).
 *
 * <p>The count is named up front because enumerating the revisions costs one
 * call and gives the length straight away, while the feed itself costs one call
 * per revision — so an operator is told what a feed would ask of the external
 * system before it is asked (DRY-9.2).
 *
 * @param count how many revisions there are, and {@code 0} when there is no
 *              history to have a length
 */
public record RevisionsReport(RevisionAvailability availability, int count) {

    public RevisionsReport {
        Objects.requireNonNull(availability, "availability");
        if (count < 0) {
            throw new IllegalArgumentException("a history is not shorter than nothing");
        }
        if (availability != RevisionAvailability.AVAILABLE && count != 0) {
            throw new IllegalArgumentException(
                    "a history that cannot be walked has no length to report: " + availability
                            + " with " + count + " revisions");
        }
    }

    static RevisionsReport of(RevisionAvailability availability) {
        return new RevisionsReport(availability, 0);
    }

    static RevisionsReport available(int count) {
        return new RevisionsReport(RevisionAvailability.AVAILABLE, count);
    }
}
