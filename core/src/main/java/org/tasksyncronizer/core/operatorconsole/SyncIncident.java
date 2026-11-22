package org.tasksyncronizer.core.operatorconsole;

import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.time.Instant;
import java.util.UUID;

/**
 * One stored row of {@code sync_incident}, as an operator reads it — flow,
 * record, cause and where to go and fix it, without a join (D67, OPS-2).
 *
 * @param occurrences how many times this cause has fired since the row opened.
 *                    Together with {@link #lastSeenAt()} this is what answers
 *                    "did my fix take": one row per cause means row count says
 *                    nothing about scale, and these two say all of it
 */
public record SyncIncident(
        UUID id,
        UUID flowId,
        String selection,
        UUID pairId,
        SideLabel side,
        String externalIdA,
        String externalIdB,
        String urlA,
        String urlB,
        IncidentClassifier classifier,
        IncidentDetail detail,
        long occurrences,
        Instant firstSeenAt,
        Instant lastSeenAt,
        boolean open,
        Instant closedAt,
        long configVersion) {

    /**
     * Whether a {@code RETRY_CAUSE} can do anything about this cause (OPS-26) —
     * carried on the read so the shell offers the button by it rather than by a
     * list of classifiers of its own: the shell carries no fact of its own.
     */
    @com.fasterxml.jackson.annotation.JsonProperty("retryable")
    public boolean retryable() {
        return classifier.retryable();
    }

    /** Read off the pair column, exactly as {@link RaisedIncident#level()} is. */
    public IncidentLevel level() {
        return pairId == null ? IncidentLevel.FLOW : IncidentLevel.PAIR;
    }
}
