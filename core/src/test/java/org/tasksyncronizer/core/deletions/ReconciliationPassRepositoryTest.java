package org.tasksyncronizer.core.deletions;

import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.PageCursor;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.orchestration.FlowRepository;
import org.tasksyncronizer.core.pair.DeferredOperations;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairIdentity;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.pair.PairState;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tasks 1.3, 1.4, 1.4b, 1.10: what a reconciliation pass stores between ticks,
 * and what it releases when it is over (DEL-12).
 *
 * <p>The two halves keep different company on purpose. <b>The accumulated
 * enumeration belongs to one pass</b> — left lying between passes it is an
 * answer a reconciliation interval old, so a record deleted since would read as
 * alive through it and the diff would never find it, while the table grew by a
 * whole selection every interval. <b>The moment of a successful reconciliation
 * outlives the pass</b>, because DEL-7 compares an observed-change mark against
 * it and a node restart leaves nowhere else to derive it from.
 */
class ReconciliationPassRepositoryTest extends AbstractFlowConfigPostgresTest {

    private static final String TASK = "task";
    private static final String SCOPE = "default";
    private static final Instant NOON = Instant.parse("2026-09-14T12:00:00Z");

    private final ReconciliationPassRepository passes = new ReconciliationPassRepository();
    private final EntityPairRepository pairs = new EntityPairRepository();

    @Test
    @DisplayName("DEL-12: an enumeration accumulates across ticks and resumes from its cursor")
    void anEnumerationAccumulatesAcrossTicksAndResumesFromItsCursor() {
        UUID flowId = newFlow();
        ReconciliationPass pass = passes.begin(
                dsl(), flowId, TASK, SideLabel.B, SCOPE, ScopeDescriptor.everything(), NOON);

        passes.recordEnumerated(dsl(), pass.id(), List.of("EXT-1", "EXT-2"));
        passes.advance(dsl(), pass.id(), Optional.of(new PageCursor("page-2")), false);

        ReconciliationPass resumed = passes.find(dsl(), flowId, TASK, SideLabel.B, SCOPE).orElseThrow();
        assertThat(resumed.id()).isEqualTo(pass.id());
        assertThat(resumed.nextCursor()).contains(new PageCursor("page-2"));
        assertThat(resumed.enumerationComplete())
                .as("a pass cut short by its budget has concluded nothing (DEL-12.1)")
                .isFalse();

        passes.recordEnumerated(dsl(), pass.id(), List.of("EXT-3"));
        passes.advance(dsl(), pass.id(), Optional.empty(), true);

        assertThat(passes.find(dsl(), flowId, TASK, SideLabel.B, SCOPE).orElseThrow()
                .enumerationComplete()).isTrue();
        assertThat(passes.enumeratedCount(dsl(), pass.id()))
                .as("what the earlier ticks read is not read again")
                .isEqualTo(3);
    }

    @Test
    @DisplayName("DEL-12: the same identifier arriving twice is one row, not a duplicate-key failure")
    void anIdentifierSeenTwiceDoesNotBreakTheEnumeration() {
        // The overlap of a re-read page is the ordinary case: a tick that
        // resumes from a cursor may be served a boundary record again, and a
        // pass that fell over on it would never finish an enumeration at all.
        UUID flowId = newFlow();
        ReconciliationPass pass = passes.begin(
                dsl(), flowId, TASK, SideLabel.B, SCOPE, ScopeDescriptor.everything(), NOON);

        passes.recordEnumerated(dsl(), pass.id(), List.of("EXT-1", "EXT-2"));
        passes.recordEnumerated(dsl(), pass.id(), List.of("EXT-2", "EXT-3"));

        assertThat(passes.enumeratedCount(dsl(), pass.id())).isEqualTo(3);
    }

    @Test
    @DisplayName("DEL-12.3: a changed declared scope forgets the accumulated enumeration and the cursor")
    void aChangedScopeForgetsEverythingThePassHadCollected() {
        UUID flowId = newFlow();
        ReconciliationPass pass = passes.begin(
                dsl(), flowId, TASK, SideLabel.B, SCOPE, ScopeDescriptor.everything(), NOON);
        passes.recordEnumerated(dsl(), pass.id(), List.of("EXT-1"));

        passes.forget(dsl(), pass.id());

        assertThat(passes.find(dsl(), flowId, TASK, SideLabel.B, SCOPE)).isEmpty();
        assertThat(passes.enumeratedCount(dsl(), pass.id()))
                .as("an enumeration belongs to the filtering that produced it; carried into another"
                        + " one it is a listing of records that were never in it")
                .isZero();
    }

    @Test
    @DisplayName("DEL-12: a pair whose identifier the enumeration did not return is a candidate")
    void thePairsTheEnumerationDidNotReturnAreTheCandidates() {
        UUID flowId = newFlow();
        UUID enumerated = pairNaming(flowId, "EXT-1").id();
        UUID missing = pairNaming(flowId, "EXT-2").id();
        ReconciliationPass pass = passes.begin(
                dsl(), flowId, TASK, SideLabel.B, SCOPE, ScopeDescriptor.everything(), NOON);
        passes.recordEnumerated(dsl(), pass.id(), List.of("EXT-1"));

        List<ReconciliationCandidate> candidates = passes.candidates(dsl(), pass, 10);

        assertThat(candidates).extracting(ReconciliationCandidate::pairId).containsExactly(missing);
        assertThat(candidates).extracting(ReconciliationCandidate::externalId).containsExactly("EXT-2");
        assertThat(enumerated).isNotIn(
                candidates.stream().map(ReconciliationCandidate::pairId).toList());
    }

    @Test
    @DisplayName("DEL-3.4: a suppressed pair is never a candidate, and neither is a tombstone")
    void aSuppressedPairAndATombstoneAreOutsideTheDiff() {
        UUID flowId = newFlow();
        // Through the state machine rather than by writing the column: the two
        // states carry more than `state`, and a row forced into one of them by
        // hand is a row production never produces.
        PairLifecycle lifecycle = new PairLifecycle(
                Clock.fixed(NOON, ZoneOffset.UTC), DeferredOperations.unavailable());
        lifecycle.skip(dsl(), pairPending(flowId, "EXT-3").id(), 1L);
        lifecycle.markDeleted(dsl(), pairNaming(flowId, "EXT-4").id());
        ReconciliationPass pass = passes.begin(
                dsl(), flowId, TASK, SideLabel.B, SCOPE, ScopeDescriptor.everything(), NOON);
        passes.advance(dsl(), pass.id(), Optional.empty(), true);

        assertThat(passes.candidates(dsl(), pass, 10))
                .as("a suppressed pair has no counterpart to carry anything to (DEL-3.4), and a"
                        + " tombstone has already been through this")
                .isEmpty();
    }

    @Test
    @DisplayName("DEL-12, DEL-7.5: the moment of a successful reconciliation outlives the pass")
    void theMomentOfASuccessfulReconciliationOutlivesThePass() {
        UUID flowId = newFlow();
        assertThat(passes.lastReconciled(dsl(), flowId, TASK, SideLabel.B, SCOPE))
                .as("no stored moment means no reconciliation has happened yet, never that one"
                        + " happened long ago (DEL-7.5)")
                .isEmpty();
        ReconciliationPass pass = passes.begin(
                dsl(), flowId, TASK, SideLabel.B, SCOPE, ScopeDescriptor.everything(), NOON);

        passes.recordReconciled(dsl(), flowId, TASK, SideLabel.B, SCOPE, NOON);
        passes.forget(dsl(), pass.id());

        assertThat(passes.lastReconciled(dsl(), flowId, TASK, SideLabel.B, SCOPE)).contains(NOON);
    }

    private static DSLContext dsl() {
        return DSL.using(dataSource(), SQLDialect.POSTGRES);
    }

    private static UUID newFlow() {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl()).create(flowId);
        return flowId;
    }

    private EntityPair pairPending(UUID flowId, String externalId) {
        return pairs.createPending(
                dsl(), new EntityPairIdentity(flowId, TASK, null, externalId), NOON);
    }

    private EntityPair pairNaming(UUID flowId, String externalId) {
        EntityPair pair = pairPending(flowId, externalId);
        return pairs.updateState(dsl(), pair.id(), PairState.PENDING, PairState.SYNCED,
                null, null, NOON).orElseThrow();
    }
}
