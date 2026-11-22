package org.tasksyncronizer.core.pair;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One {@code entity_pair} row as this capability sees it: its identity and its
 * lifecycle state (D12, F13).
 *
 * <p>The snapshot columns on the same row — {@code fields},
 * {@code field_hashes}, {@code canon_version} — are canon-model's
 * ({@code EntityPairSnapshot}) and deliberately absent here. The two views of
 * the row are written through one connection inside one job, so they stay one
 * unit of work without either capability modeling the other's columns.
 *
 * @param id                the pair's surrogate key, shared with its snapshot
 * @param identity          which two records this pair links
 * @param state             one of the seven states of D12
 * @param deferredFrom      the state a deferred pair returns to, or null
 *                          outside {@link PairState#DEFERRED}
 * @param stateEnteredAt    when the pair entered its current state — an
 *                          operator-facing "how long has it been here", not
 *                          the deferral clock
 * @param skipConfigVersion the flow's configuration version at the moment the
 *                          pair was suppressed, or null outside
 *                          {@link PairState#SKIPPED} (D69)
 */
public record EntityPair(
        UUID id,
        EntityPairIdentity identity,
        PairState state,
        PairState deferredFrom,
        Instant stateEnteredAt,
        Long skipConfigVersion) {

    public EntityPair {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(stateEnteredAt, "stateEnteredAt");
    }

    public UUID flowId() {
        return identity.flowId();
    }
}
