package org.tasksyncronizer.core.pair;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * PAIR-25: the pair carries a permit to create its counterpart — the one fact
 * that tells "no {@code create} that could have written was ever issued" apart
 * from the uncertainty of IL-8.2, which the same row otherwise expresses.
 *
 * <p>Three events set it (a reservation's birth, a release from
 * {@code SKIPPED}, a named refusal), the creation path takes it away before
 * the external call, and gives it back only where nothing can have been
 * written (D149 as amended by {@code create-permit}).
 */
class PairCreatePermitTest extends AbstractPairPostgresTest {

    private static final Instant NOW = Instant.parse("2026-09-25T12:00:00Z");

    private final PairLifecycle lifecycle = new PairLifecycle(
            Clock.fixed(NOW, ZoneOffset.UTC), new InMemoryDeferredOperations());
    private final EntityPairRepository pairs = new EntityPairRepository();

    private EntityPair reserved(String sourceId) {
        return lifecycle.createPending(dsl(), new EntityPairIdentity(newFlow(), "task", null, sourceId));
    }

    @Test
    @DisplayName("PAIR-25.5: a reservation is born with the permit, in the same insert")
    void aReservationIsBornPermitted() {
        EntityPair pair = reserved("3558");

        assertThat(pairs.createPermittedAt(dsl(), pair.id())).contains(NOW);
    }

    @Test
    @DisplayName("PAIR-25.1: a refusal sets the permit together with the move to ERROR")
    void aRefusalIsPermittedWithTheTransition() {
        EntityPair pair = reserved("3558");
        lifecycle.consumeCreatePermit(dsl(), pair.id());

        EntityPair refused = lifecycle.refuseCreation(dsl(), pair.id());

        assertThat(refused.state()).isEqualTo(PairState.ERROR);
        assertThat(pairs.createPermittedAt(dsl(), pair.id())).contains(NOW);
    }

    @Test
    @DisplayName("PAIR-25.2: a retry keeps the permit")
    void aRetryKeepsThePermit() {
        EntityPair pair = reserved("3558");
        lifecycle.consumeCreatePermit(dsl(), pair.id());
        lifecycle.refuseCreation(dsl(), pair.id());

        EntityPair retried = lifecycle.retry(dsl(), pair.id());

        assertThat(retried.state()).isEqualTo(PairState.PENDING);
        assertThat(pairs.createPermittedAt(dsl(), pair.id()))
                .as("without it the pair back in PENDING reads as an interrupted creation (IL-8.2)")
                .isPresent();
    }

    @Test
    @DisplayName("PAIR-25.3: a pair naming its counterpart carries no permit")
    void theCounterpartLeavesNoPermit() {
        EntityPair pair = reserved("3558");
        lifecycle.consumeCreatePermit(dsl(), pair.id());

        lifecycle.recordCounterpart(dsl(), pair.id(), SideLabel.A, "PPTS-9");

        assertThat(pairs.createPermittedAt(dsl(), pair.id())).isEmpty();
    }

    @Test
    @DisplayName("PAIR-25.4 / PAIR-25.6: a consumed permit stays consumed — nothing gives it back on an unnamed outcome")
    void aConsumedPermitIsTheUncertaintyOfIl82() {
        EntityPair pair = reserved("3558");

        lifecycle.consumeCreatePermit(dsl(), pair.id());

        assertThat(pairs.createPermittedAt(dsl(), pair.id()))
                .as("the create about to be issued may write; a second one would be a duplicate")
                .isEmpty();
        assertThat(pairs.find(dsl(), pair.id()).orElseThrow().state()).isEqualTo(PairState.PENDING);
    }

    @Test
    @DisplayName("PAIR-25.8: a create that was never issued gives the permit back")
    void aCreateNeverIssuedRestoresThePermit() {
        EntityPair pair = reserved("3558");
        lifecycle.consumeCreatePermit(dsl(), pair.id());

        lifecycle.restoreCreatePermit(dsl(), pair.id());

        assertThat(pairs.createPermittedAt(dsl(), pair.id())).contains(NOW);
    }

    @Test
    @DisplayName("PAIR-25.8: the permit is never given back to a pair that names its counterpart")
    void thePermitIsNotRestoredOntoACreatedPair() {
        EntityPair pair = reserved("3558");
        lifecycle.consumeCreatePermit(dsl(), pair.id());
        lifecycle.recordCounterpart(dsl(), pair.id(), SideLabel.A, "PPTS-9");

        assertThatThrownBy(() -> lifecycle.restoreCreatePermit(dsl(), pair.id()))
                .isInstanceOf(IllegalStateException.class);
        assertThat(pairs.createPermittedAt(dsl(), pair.id())).isEmpty();
    }

    @Test
    @DisplayName("PAIR-25.9: leaving SKIPPED sets the permit in the same statement as the move")
    void leavingSkippedSetsThePermit() {
        EntityPair pair = reserved("3558");
        lifecycle.consumeCreatePermit(dsl(), pair.id());
        lifecycle.skip(dsl(), pair.id(), 1L);

        EntityPair released = lifecycle.releaseFromSkip(dsl(), pair.id());

        assertThat(released.state()).isEqualTo(PairState.PENDING);
        assertThat(released.skipConfigVersion()).isNull();
        assertThat(pairs.createPermittedAt(dsl(), pair.id())).contains(NOW);
    }

    @Test
    @DisplayName("PAIR-25.9: the general transition refuses to take a pair out of SKIPPED")
    void theGeneralTransitionDoesNotLeaveSkipped() {
        EntityPair pair = reserved("3558");
        lifecycle.skip(dsl(), pair.id(), 1L);

        assertThatThrownBy(() -> lifecycle.transition(dsl(), pair.id(), PairState.PENDING))
                .as("taken there, the pair would leave SKIPPED without the permit its release owes it")
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("PAIR-25: only a bare reservation can be refused")
    void onlyABareReservationCanBeRefused() {
        EntityPair pair = reserved("3558");
        lifecycle.consumeCreatePermit(dsl(), pair.id());
        lifecycle.recordCounterpart(dsl(), pair.id(), SideLabel.A, "PPTS-9");

        assertThatThrownBy(() -> lifecycle.refuseCreation(dsl(), pair.id()))
                .as("a pair that names its counterpart carries no permit (PAIR-25)")
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("PAIR-23.3: a permitted pair whose source is gone is released")
    void aPermittedPairIsReleasable() {
        EntityPair pair = reserved("3558");
        lifecycle.consumeCreatePermit(dsl(), pair.id());
        lifecycle.refuseCreation(dsl(), pair.id());
        lifecycle.retry(dsl(), pair.id());

        lifecycle.releaseReservation(dsl(), pair.id());

        assertThat(pairs.find(dsl(), pair.id())).isEmpty();
    }

    @Test
    @DisplayName("IL-21.4: the pass takes permitted reservations in PENDING, and nothing else")
    void thePassTakesOnlyPermittedReservationsInPending() {
        UUID flowId = newFlow();
        EntityPair waiting = lifecycle.createPending(dsl(), new EntityPairIdentity(flowId, "task", null, "1"));
        EntityPair stillInError = lifecycle.createPending(dsl(), new EntityPairIdentity(flowId, "task", null, "2"));
        lifecycle.consumeCreatePermit(dsl(), stillInError.id());
        lifecycle.refuseCreation(dsl(), stillInError.id());
        EntityPair unconfirmed = lifecycle.createPending(dsl(), new EntityPairIdentity(flowId, "task", null, "3"));
        lifecycle.consumeCreatePermit(dsl(), unconfirmed.id());
        EntityPair skipped = lifecycle.createPending(dsl(), new EntityPairIdentity(flowId, "task", null, "4"));
        lifecycle.skip(dsl(), skipped.id(), 1L);
        EntityPair otherSelection = lifecycle.createPending(dsl(), new EntityPairIdentity(flowId, "bug", null, "5"));

        assertThat(pairs.awaitingPermittedCreation(dsl(), flowId, "task", 10))
                .as("in ERROR it waits for a decision, in SKIPPED for its rule; without the permit it is"
                        + " IL-8.2 and may not be created again")
                .extracting(EntityPair::id)
                .containsExactly(waiting.id())
                .doesNotContain(stillInError.id(), unconfirmed.id(), skipped.id(), otherSelection.id());
    }
}
