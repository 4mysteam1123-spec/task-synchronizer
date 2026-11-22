package org.tasksyncronizer.core.dryrun;

import com.fasterxml.jackson.databind.JsonNode;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * One page of the feed of patches over a record's history (DRY-9).
 *
 * <p>The record is named by identifier only: a history belongs to a record the
 * system holds, and a pasted body may be a different state of it than the one
 * stored, so walking one record's history over another record's state is not
 * something this offers.
 *
 * @param anchorRevision the revision the previous page ended at, or {@code null}
 *                       for the first page. The same mechanism a resumed replay
 *                       continues by (D86, D110) — a second way to carry on from
 *                       a place would be a second thing to keep correct
 */
public record RevisionFeedRequest(
        UUID flowId,
        JsonNode document,
        String selection,
        SideLabel side,
        String recordId,
        String anchorRevision) {

    public RevisionFeedRequest {
        Objects.requireNonNull(flowId, "flowId");
        Objects.requireNonNull(document, "document");
        Objects.requireNonNull(selection, "selection");
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(recordId, "recordId");
    }

    public Optional<String> anchor() {
        return Optional.ofNullable(anchorRevision);
    }
}
