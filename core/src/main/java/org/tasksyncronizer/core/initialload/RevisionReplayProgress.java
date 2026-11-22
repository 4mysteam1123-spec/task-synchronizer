package org.tasksyncronizer.core.initialload;

import java.util.Objects;
import java.util.UUID;

/**
 * How far one entity's per-revision transfer has got (D86).
 *
 * @param lastAppliedRevision the connector's own opaque revision identifier
 * @param creationComplete    whether the history that existed at creation has
 *                            been applied in full
 */
public record RevisionReplayProgress(
        UUID flowId, String selection, String externalId, String lastAppliedRevision, boolean creationComplete) {

    public RevisionReplayProgress {
        Objects.requireNonNull(flowId, "flowId");
        Objects.requireNonNull(selection, "selection");
        Objects.requireNonNull(externalId, "externalId");
        Objects.requireNonNull(lastAppliedRevision, "lastAppliedRevision");
    }
}
