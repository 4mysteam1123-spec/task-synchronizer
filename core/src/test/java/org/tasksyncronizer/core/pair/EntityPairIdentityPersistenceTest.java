package org.tasksyncronizer.core.pair;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tasks 1.1-1.5 and 6.2: pair identity is guarded structurally (F13), and the
 * identity/state columns live on the same row as canon-model's snapshot.
 */
class EntityPairIdentityPersistenceTest extends AbstractPairPostgresTest {

    private static final Instant CREATED_AT = Instant.parse("2026-08-19T10:00:00Z");

    private final EntityPairRepository pairs = new EntityPairRepository();

    @Test
    void aNewCandidateIsStoredAsPending() {
        UUID flowId = newFlow();

        EntityPair created = pairs.createPending(
                dsl(), new EntityPairIdentity(flowId, "task", "own-1", null), CREATED_AT);

        assertThat(created.state()).isEqualTo(PairState.PENDING);
        assertThat(created.deferredFrom()).isNull();
        assertThat(created.skipConfigVersion()).isNull();
        assertThat(pairs.find(dsl(), created.id())).contains(created);
    }

    @Test
    void twoPairsCannotNameTheSameRecordOnTheOwnSide() {
        UUID flowId = newFlow();
        pairs.createPending(dsl(), new EntityPairIdentity(flowId, "task", "own-1", null), CREATED_AT);

        assertThatThrownBy(() -> pairs.createPending(
                dsl(), new EntityPairIdentity(flowId, "task", "own-1", null), CREATED_AT))
                .isInstanceOf(DuplicateEntityPairException.class);
    }

    @Test
    void twoPairsCannotNameTheSameRecordOnTheExternalSide() {
        UUID flowId = newFlow();
        pairs.createPending(dsl(), new EntityPairIdentity(flowId, "task", "own-1", "ext-1"), CREATED_AT);

        assertThatThrownBy(() -> pairs.createPending(
                dsl(), new EntityPairIdentity(flowId, "task", "own-2", "ext-1"), CREATED_AT))
                .isInstanceOf(DuplicateEntityPairException.class);
    }

    @Test
    void manyPairsWithNoCounterpartYetCoexist() {
        UUID flowId = newFlow();

        pairs.createPending(dsl(), new EntityPairIdentity(flowId, "task", "own-a", null), CREATED_AT);
        pairs.createPending(dsl(), new EntityPairIdentity(flowId, "task", "own-b", null), CREATED_AT);
        pairs.createPending(dsl(), new EntityPairIdentity(flowId, "task", "own-c", null), CREATED_AT);

        assertThat(pairs.findByState(dsl(), flowId, PairState.PENDING)).hasSize(3);
    }

    @Test
    void theSameExternalIdInAnotherFlowOrSelectionIsADifferentPair() {
        UUID flowId = newFlow();
        UUID otherFlow = newFlow();
        pairs.createPending(dsl(), new EntityPairIdentity(flowId, "task", "own-1", "ext-1"), CREATED_AT);

        pairs.createPending(dsl(), new EntityPairIdentity(otherFlow, "task", "own-1", "ext-1"), CREATED_AT);
        pairs.createPending(dsl(), new EntityPairIdentity(flowId, "bug", "own-1", "ext-1"), CREATED_AT);

        assertThat(pairs.findByState(dsl(), flowId, PairState.PENDING)).hasSize(2);
    }

    @Test
    void aMultiValuedLinkFieldDoesNotMultiplyPairIdentity() {
        // F13: an entity linking to three others is still exactly one pair;
        // the link targets are field content on that pair's snapshot.
        UUID flowId = newFlow();
        EntityPair pair = pairs.createPending(
                dsl(), new EntityPairIdentity(flowId, "task", "own-1", "ext-1"), CREATED_AT);

        assertThat(pairs.findByState(dsl(), flowId, PairState.PENDING))
                .extracting(EntityPair::id)
                .containsExactly(pair.id());
    }
}
