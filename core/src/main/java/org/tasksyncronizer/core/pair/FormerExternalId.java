package org.tasksyncronizer.core.pair;

import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One row of the journal of former numbers: the number a record had on
 * {@code side} before the platform re-created it there (RST-6, D152).
 *
 * @param pairId     the pair that was rebound — by value, since the journal
 *                   outlives the pair (RST-6.2)
 * @param externalId the number the record had on {@code side}, which that side
 *                   no longer serves
 */
public record FormerExternalId(
        UUID flowId,
        String selection,
        UUID pairId,
        SideLabel side,
        String externalId,
        Instant at,
        RestoreReason reason) {

    public FormerExternalId {
        Objects.requireNonNull(flowId, "flowId");
        Objects.requireNonNull(selection, "selection");
        Objects.requireNonNull(pairId, "pairId");
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(externalId, "externalId");
        Objects.requireNonNull(at, "at");
        Objects.requireNonNull(reason, "reason");
    }
}
