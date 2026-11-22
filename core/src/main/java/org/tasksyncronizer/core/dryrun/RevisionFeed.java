package org.tasksyncronizer.core.dryrun;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * One page of the record's history, as the patches a replay would apply
 * (DRY-8, DRY-9, DRY-10).
 *
 * @param nextAnchor      the revision the next page is asked by, or {@code null}
 *                        when the history is exhausted — an anchor there would
 *                        invite one more empty page and one more call
 * @param failedAtRevision the revision a read refused on, or {@code null}. What
 *                        was computed before it is kept: a feed that lost three
 *                        hundred patches over a refusal on the next one would be
 *                        useless on exactly the record it was opened for
 * @param linksAreAttachedSeparately said once for the whole feed, never per
 *                        patch: links are in no replay patch by construction
 *                        (D29), and without this a working link mapping reads as
 *                        broken on every one of them
 */
public record RevisionFeed(
        int totalRevisions,
        List<RevisionPatchReport> patches,
        int emptyPatches,
        String nextAnchor,
        boolean linksAreAttachedSeparately,
        String failedAtRevision,
        String failureDetail) {

    public RevisionFeed {
        patches = List.copyOf(Objects.requireNonNull(patches, "patches"));
        if (emptyPatches < 0 || emptyPatches > patches.size()) {
            throw new IllegalArgumentException(
                    "there are " + patches.size() + " patches and " + emptyPatches + " empty ones");
        }
    }

    public Optional<String> nextAnchorIfAny() {
        return Optional.ofNullable(nextAnchor);
    }

    public Optional<String> failedAtRevisionIfAny() {
        return Optional.ofNullable(failedAtRevision);
    }

    public Optional<String> failureDetailIfAny() {
        return Optional.ofNullable(failureDetail);
    }
}
