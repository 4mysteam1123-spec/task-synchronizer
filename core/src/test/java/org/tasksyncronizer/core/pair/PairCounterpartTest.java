package org.tasksyncronizer.core.pair;

import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The three operations a backfill needs from the capability that owns
 * {@code entity_pair}: finding the pair that already names a record, recording
 * a counterpart on a pair created without one, and releasing a reservation
 * whose creation never happened.
 *
 * <p>All three live here rather than in initial-load because a pair is created by
 * this capability and nothing writes its identity columns around it — a load
 * that wrote them itself would be the second writer that rule forbids.
 */
class PairCounterpartTest extends AbstractPairPostgresTest {

    private static final String TASK = "task";

    private final PairLifecycle lifecycle = new PairLifecycle(
            Clock.fixed(Instant.parse("2026-08-19T10:00:00Z"), ZoneOffset.UTC),
            new InMemoryDeferredOperations());
    private final EntityPairRepository pairs = new EntityPairRepository();

    @Test
    void aRecordThatNoPairNamesIsSimplyNotFound() {
        UUID flowId = newFlow();

        assertThat(pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, "EXT-1")).isEmpty();
    }

    @Test
    void aPairIsFoundByTheIdItsRecordIsKnownByOnItsSide() {
        UUID flowId = newFlow();
        EntityPair pair = lifecycle.createPending(dsl(),
                new EntityPairIdentity(flowId, TASK, null, "EXT-1"));

        assertThat(pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, "EXT-1"))
                .as("a re-read record must find its own pair rather than be paired twice")
                .hasValueSatisfying(found -> assertThat(found.id()).isEqualTo(pair.id()));
        assertThat(pairs.findBySideId(dsl(), flowId, TASK, SideLabel.A, "EXT-1"))
                .as("the same string on the other side is another system's record")
                .isEmpty();
    }

    @Test
    void aCounterpartIsRecordedWithoutMovingThePairsState() {
        UUID flowId = newFlow();
        EntityPair pair = lifecycle.createPending(dsl(),
                new EntityPairIdentity(flowId, TASK, null, "EXT-1"));

        EntityPair recorded = pairs.recordCounterpart(dsl(), pair.id(), SideLabel.A, "own-42");

        assertThat(recorded.identity().externalIdA()).isEqualTo("own-42");
        assertThat(recorded.state())
                .as("recording what the counterpart turned out to be is not an event of the state machine")
                .isEqualTo(PairState.PENDING);
    }

    @Test
    void aSideThatAlreadyNamesARecordIsNotOverwritten() {
        UUID flowId = newFlow();
        EntityPair pair = lifecycle.createPending(dsl(),
                new EntityPairIdentity(flowId, TASK, "own-42", "EXT-1"));

        assertThatThrownBy(() -> pairs.recordCounterpart(dsl(), pair.id(), SideLabel.A, "own-77"))
                .as("a pair silently changing which record it is about is worse than a failed write")
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aCounterpartAlreadyPairedElsewhereIsRefused() {
        UUID flowId = newFlow();
        lifecycle.createPending(dsl(), new EntityPairIdentity(flowId, TASK, "own-42", "EXT-9"));
        EntityPair pair = lifecycle.createPending(dsl(),
                new EntityPairIdentity(flowId, TASK, null, "EXT-1"));

        assertThatThrownBy(() -> pairs.recordCounterpart(dsl(), pair.id(), SideLabel.A, "own-42"))
                .as("two pairs naming one record is exactly what F13's per-side uniqueness forbids")
                .isInstanceOf(DuplicateEntityPairException.class);
    }

    @Test
    void recordingACounterpartOnAPairThatDoesNotExistIsRefused() {
        assertThatThrownBy(() -> pairs.recordCounterpart(dsl(), UUID.randomUUID(), SideLabel.A, "own-42"))
                .isInstanceOf(UnknownEntityPairException.class);
    }

    @Test
    void aReservationWhoseCreationNeverHappenedIsReleased() {
        UUID flowId = newFlow();
        EntityPair reserved = lifecycle.createPending(dsl(),
                new EntityPairIdentity(flowId, TASK, null, "EXT-1"));

        lifecycle.releaseReservation(dsl(), reserved.id());

        assertThat(pairs.find(dsl(), reserved.id()))
                .as("a pair reserved for a create that was never issued stands for nothing, and kept "
                        + "it would tell the next batch this record was handled")
                .isEmpty();
    }

    @Test
    void aReservationThatGainedACounterpartIsNoLongerReleasable() {
        UUID flowId = newFlow();
        EntityPair reserved = lifecycle.createPending(dsl(),
                new EntityPairIdentity(flowId, TASK, null, "EXT-1"));
        pairs.recordCounterpart(dsl(), reserved.id(), SideLabel.A, "own-42");

        assertThatThrownBy(() -> lifecycle.releaseReservation(dsl(), reserved.id()))
                .as("the counterpart exists; deleting the pair now loses the only record of it")
                .isInstanceOf(IllegalStateException.class);
        assertThat(pairs.find(dsl(), reserved.id())).isPresent();
    }

    @Test
    void aPairThatHasMovedOnIsNoLongerReleasable() {
        UUID flowId = newFlow();
        EntityPair reserved = lifecycle.createPending(dsl(),
                new EntityPairIdentity(flowId, TASK, null, "EXT-1"));
        lifecycle.skip(dsl(), reserved.id(), 1L);

        assertThatThrownBy(() -> lifecycle.releaseReservation(dsl(), reserved.id()))
                .as("a pair parked on a rule is a pair something else owns")
                .isInstanceOf(IllegalStateException.class);
        assertThat(pairs.find(dsl(), reserved.id())).isPresent();
    }
}
