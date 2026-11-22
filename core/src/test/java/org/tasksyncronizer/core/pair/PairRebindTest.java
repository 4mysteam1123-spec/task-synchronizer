package org.tasksyncronizer.core.pair;

import com.fasterxml.jackson.databind.node.TextNode;
import org.jooq.JSONB;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.canon.CanonEntity;
import org.tasksyncronizer.core.canon.EntityPairSnapshot;
import org.tasksyncronizer.core.canon.EntityPairSnapshotRepository;
import org.tasksyncronizer.core.canon.SnapshotLinks;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.tasksyncronizer.core.jooq.Tables.ATTACHMENT_REF;
import static org.tasksyncronizer.core.jooq.Tables.COMMENT_REF;
import static org.tasksyncronizer.core.jooq.Tables.LINK_ATTACHMENT;
import static org.tasksyncronizer.core.jooq.Tables.REVISION_REPLAY_PROGRESS;

/**
 * Section 3 of {@code entity-restore}: the rebinding that makes a pair creatable
 * again (PAIR-27, PAIR-25.10, RST-4, RST-6, RST-7, D152).
 *
 * <p>One unit of work, and every test here is about one of its parts or about
 * the whole being one: torn, it leaves a pair the next tick reads as "the
 * counterpart exists" with its number already gone, or a permit on a pair that
 * still carries the old baseline.
 */
class PairRebindTest extends AbstractPairPostgresTest {

    private static final Instant NOW = Instant.parse("2026-09-30T10:00:00Z");

    private final MutableClock clock = new MutableClock(NOW);
    private final InMemoryDeferredOperations operations = new InMemoryDeferredOperations();
    private final PairLifecycle lifecycle = new PairLifecycle(clock, operations);
    private final EntityPairRepository pairs = new EntityPairRepository();
    private final FormerExternalIdRepository formerIds = new FormerExternalIdRepository();

    @Test
    @DisplayName("PAIR-27.1, RST-4.1: a synchronized pair becomes a reservation of its surviving side")
    void aSyncedPairIsRebound() {
        UUID flowId = newFlow();
        EntityPair pair = synced(flowId, "OWN-1", "EXT-1");

        EntityPair rebound = lifecycle.rebindForRestore(dsl(), pair.id(), SideLabel.A, RestoreReason.MASTER_RESTORE);

        assertThat(rebound.state()).isEqualTo(PairState.PENDING);
        assertThat(rebound.identity().idOn(SideLabel.A)).isNull();
        assertThat(rebound.identity().idOn(SideLabel.B)).isEqualTo("EXT-1");
        assertThat(pairs.hasSnapshot(dsl(), pair.id()))
                .as("a pair with a snapshot goes back to SYNCED on a retry (PAIR-24), so a refused"
                        + " re-creation would read as synchronized with no counterpart")
                .isFalse();
        assertThat(new EntityPairSnapshotRepository(dsl()).findById(pair.id()).orElseThrow().links().written())
                .as("the links part is reset with the values: the record it describes is new")
                .isFalse();
        assertThat(pairs.createPermittedAt(dsl(), pair.id()))
                .as("PAIR-25.10: the counterpart the pair named is confirmed gone and nothing new was"
                        + " created, so a create may be issued")
                .contains(NOW);
        assertThat(formerIds.ofPair(dsl(), pair.id())).singleElement().satisfies(row -> {
            assertThat(row.side()).isEqualTo(SideLabel.A);
            assertThat(row.externalId()).isEqualTo("OWN-1");
            assertThat(row.reason()).isEqualTo(RestoreReason.MASTER_RESTORE);
            assertThat(row.at()).isEqualTo(NOW);
            assertThat(row.flowId()).isEqualTo(flowId);
            assertThat(row.selection()).isEqualTo("task");
        });
    }

    @Test
    @DisplayName("PAIR-27.2: the general entry point refuses PENDING and names the rebinding")
    void theGeneralEntryPointRefusesPending() {
        EntityPair pair = synced(newFlow(), "OWN-1", "EXT-1");

        assertThatThrownBy(() -> lifecycle.transition(dsl(), pair.id(), PairState.PENDING))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("rebindForRestore");
        assertThat(pairs.find(dsl(), pair.id()).orElseThrow().state()).isEqualTo(PairState.SYNCED);
    }

    @Test
    @DisplayName("PAIR-27.3, RST-4.3: a deferred pair's own waits are closed and its return state cleared")
    void aDeferredPairIsRebound() {
        EntityPair pair = synced(newFlow(), "OWN-1", "EXT-1");
        lifecycle.defer(dsl(), pair.id(), "a link target");

        EntityPair rebound = lifecycle.rebindForRestore(dsl(), pair.id(), SideLabel.A, RestoreReason.MASTER_RESTORE);

        assertThat(rebound.state()).isEqualTo(PairState.PENDING);
        assertThat(rebound.deferredFrom()).isNull();
        assertThat(operations.unresolvedFor(dsl(), pair.id())).isEmpty();
    }

    @Test
    @DisplayName("PAIR-18.1: a tombstone whose record came back on one side is rebound")
    void aTombstoneIsRebound() {
        EntityPair pair = synced(newFlow(), "OWN-1", "EXT-1");
        lifecycle.markDeleted(dsl(), pair.id());

        EntityPair rebound = lifecycle.rebindForRestore(dsl(), pair.id(), SideLabel.B, RestoreReason.RECORD_RETURNED);

        assertThat(rebound.state()).isEqualTo(PairState.PENDING);
        assertThat(rebound.identity().idOn(SideLabel.B)).isNull();
        assertThat(formerIds.ofPair(dsl(), pair.id()))
                .extracting(FormerExternalId::reason).containsExactly(RestoreReason.RECORD_RETURNED);
    }

    @Test
    @DisplayName("PAIR-27: a pair stuck on an operator, parked, suppressed or not yet created is refused")
    void onlyTheThreeStatesAreRebound() {
        EntityPair parked = synced(newFlow(), "OWN-1", "EXT-1");
        lifecycle.transition(dsl(), parked.id(), PairState.NEEDS_ATTENTION);
        EntityPair reserved = lifecycle.createPending(dsl(), new EntityPairIdentity(newFlow(), "task", "OWN-2", null));

        assertThatThrownBy(() -> lifecycle.rebindForRestore(
                dsl(), parked.id(), SideLabel.A, RestoreReason.MASTER_RESTORE))
                .isInstanceOf(IllegalPairTransitionException.class);
        assertThatThrownBy(() -> lifecycle.rebindForRestore(
                dsl(), reserved.id(), SideLabel.A, RestoreReason.MASTER_RESTORE))
                .isInstanceOf(IllegalPairTransitionException.class);
        assertThat(formerIds.ofPair(dsl(), parked.id())).isEmpty();
    }

    @Test
    @DisplayName("RST-4: a side that names no record has nothing to rebind")
    void aSideNamingNothingIsRefused() {
        UUID flowId = newFlow();
        EntityPair pair = lifecycle.createPending(dsl(), new EntityPairIdentity(flowId, "task", "OWN-1", null));
        canonize(pair.id());
        lifecycle.transition(dsl(), pair.id(), PairState.SYNCED);

        assertThatThrownBy(() -> lifecycle.rebindForRestore(
                dsl(), pair.id(), SideLabel.B, RestoreReason.MASTER_RESTORE))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("RST-4.1: what the pair carried about the lost side and its history is reset")
    void thePairsOwnMarksAreReset() {
        EntityPair pair = synced(newFlow(), "OWN-1", "EXT-1");
        pairs.recordObservedChange(dsl(), pair.id(), SideLabel.B, NOW.minusSeconds(60));
        lifecycle.oweReread(dsl(), pair.identity().flowId(), List.of(pair.id()), null);
        replayProgress(pair, "EXT-1");
        replayProgress(pair, "OWN-1");

        lifecycle.rebindForRestore(dsl(), pair.id(), SideLabel.A, RestoreReason.MASTER_RESTORE);

        assertThat(pairs.observedChangeOn(dsl(), pair.id(), SideLabel.B)).isEmpty();
        assertThat(pairs.rereadsOwed(dsl(), pair.id())).isEmpty();
        assertThat(dsl().fetchCount(REVISION_REPLAY_PROGRESS,
                REVISION_REPLAY_PROGRESS.FLOW_ID.eq(pair.identity().flowId())))
                .as("the anchor is set afresh from the newest revision (RR-2), and the history is not"
                        + " replayed onto the new record (IL-23)")
                .isZero();
    }

    @Test
    @DisplayName("RST-4.1, RST-8: the carriers of the lost side go, the surviving side's stay")
    void theLostSidesCarriersAreRemoved() {
        UUID flowId = newFlow();
        EntityPair pair = synced(flowId, "OWN-1", "EXT-1");
        attachmentRef(pair, SideLabel.A, "att-a");
        attachmentRef(pair, SideLabel.B, "att-b");
        UUID lostOriginal = commentRef(pair, SideLabel.A, "c-a", null);
        UUID survivorCopyOfTheLost = commentRef(pair, SideLabel.B, "c-b-copy", lostOriginal);
        UUID survivorOriginal = commentRef(pair, SideLabel.B, "c-b", null);
        openLinkRow(pair);

        lifecycle.rebindForRestore(dsl(), pair.id(), SideLabel.A, RestoreReason.MASTER_RESTORE);

        assertThat(dsl().select(ATTACHMENT_REF.SIDE).from(ATTACHMENT_REF)
                .where(ATTACHMENT_REF.PAIR_ID.eq(pair.id())).fetch(ATTACHMENT_REF.SIDE))
                .as("the anti-join then reads the new record as holding nothing, and carries back what"
                        + " stands on the surviving side (LINK-28)")
                .containsExactly("B");
        assertThat(dsl().select(COMMENT_REF.ID).from(COMMENT_REF)
                .where(COMMENT_REF.PAIR_ID.eq(pair.id())).fetch(COMMENT_REF.ID))
                .as("the copy on the surviving side of a lost original goes with it by the cascade,"
                        + " and is taken in again as an original (RST-8.2)")
                .containsExactly(survivorOriginal)
                .doesNotContain(survivorCopyOfTheLost);
        assertThat(dsl().fetchCount(LINK_ATTACHMENT,
                LINK_ATTACHMENT.PAIR_ID.eq(pair.id()).and(LINK_ATTACHMENT.ATTACHED_AT.isNull())))
                .as("the pair's outgoing links are decided afresh by the creation's link phase")
                .isZero();
    }

    @Test
    @DisplayName("RST-6.1: a pair restored twice keeps both former numbers")
    void aSecondRestoreAppends() {
        EntityPair pair = synced(newFlow(), "OWN-1", "EXT-1");
        lifecycle.rebindForRestore(dsl(), pair.id(), SideLabel.A, RestoreReason.MASTER_RESTORE);
        pairs.recordCounterpart(dsl(), pair.id(), SideLabel.A, "OWN-2");
        canonize(pair.id());
        lifecycle.transition(dsl(), pair.id(), PairState.SYNCED);
        clock.advance(java.time.Duration.ofDays(2));

        lifecycle.rebindForRestore(dsl(), pair.id(), SideLabel.A, RestoreReason.MASTER_RESTORE);

        assertThat(formerIds.ofPair(dsl(), pair.id()))
                .extracting(FormerExternalId::externalId)
                .containsExactly("OWN-1", "OWN-2");
    }

    @Test
    @DisplayName("RST-6.2: the journal outlives the pair")
    void theJournalOutlivesTheTombstone() {
        EntityPair pair = synced(newFlow(), "OWN-1", "EXT-1");
        lifecycle.rebindForRestore(dsl(), pair.id(), SideLabel.A, RestoreReason.MASTER_RESTORE);
        pairs.recordCounterpart(dsl(), pair.id(), SideLabel.A, "OWN-2");
        canonize(pair.id());
        lifecycle.transition(dsl(), pair.id(), PairState.SYNCED);
        lifecycle.markDeleted(dsl(), pair.id());

        pairs.deleteTombstone(dsl(), pair.id());

        assertThat(formerIds.ofPair(dsl(), pair.id())).hasSize(1);
    }

    @Test
    @DisplayName("RST-4.2: a rebinding interrupted inside its unit of work leaves the pair as it was")
    void aTornRebindingLeavesNothing() {
        DeferredOperations failing = new DeferredOperations() {
            @Override
            public DeferredOperation record(
                    org.jooq.DSLContext dsl, UUID pairId, String dependency, Instant recordedAt) {
                return operations.record(dsl, pairId, dependency, recordedAt);
            }

            @Override
            public void markResolved(org.jooq.DSLContext dsl, UUID operationId, Instant resolvedAt) {
                operations.markResolved(dsl, operationId, resolvedAt);
            }

            @Override
            public List<DeferredOperation> unresolvedFor(org.jooq.DSLContext dsl, UUID pairId) {
                return operations.unresolvedFor(dsl, pairId);
            }

            @Override
            public Map<UUID, Instant> oldestUnresolvedByPair(org.jooq.DSLContext dsl, UUID flowId) {
                return operations.oldestUnresolvedByPair(dsl, flowId);
            }

            @Override
            public Map<UUID, Instant> oldestUnresolvedFor(
                    org.jooq.DSLContext dsl, java.util.Collection<UUID> pairIds) {
                return operations.oldestUnresolvedFor(dsl, pairIds);
            }

            @Override
            public void closeAsAbandoned(org.jooq.DSLContext dsl, UUID pairId, Instant abandonedAt) {
                throw new IllegalStateException("the process died here");
            }
        };
        PairLifecycle dying = new PairLifecycle(clock, failing);
        EntityPair pair = synced(newFlow(), "OWN-1", "EXT-1");

        assertThatThrownBy(() -> dying.rebindForRestore(
                dsl(), pair.id(), SideLabel.A, RestoreReason.MASTER_RESTORE))
                .hasMessageContaining("the process died here");

        EntityPair after = pairs.find(dsl(), pair.id()).orElseThrow();
        assertThat(after.state()).isEqualTo(PairState.SYNCED);
        assertThat(after.identity().idOn(SideLabel.A)).isEqualTo("OWN-1");
        assertThat(pairs.hasSnapshot(dsl(), pair.id())).isTrue();
        assertThat(pairs.createPermittedAt(dsl(), pair.id())).isEmpty();
        assertThat(formerIds.ofPair(dsl(), pair.id())).isEmpty();
    }

    @Test
    @DisplayName("RST-7.1: a pair linking to the restored one loses it from its baseline and owes a re-read")
    void aReferencingPairLosesTheTargetFromItsBaseline() {
        UUID flowId = newFlow();
        EntityPair restored = synced(flowId, "OWN-1", "EXT-1");
        EntityPair other = synced(flowId, "OWN-3", "EXT-3");
        EntityPair referencing = synced(flowId, "OWN-2", "EXT-2");
        withLinks(referencing, Map.of(
                "parent", Set.of(restored.id()),
                "related", Set.of(restored.id(), other.id())));
        EntityPair unrelated = synced(flowId, "OWN-4", "EXT-4");
        withLinks(unrelated, Map.of("related", Set.of(other.id())));

        lifecycle.rebindForRestore(dsl(), restored.id(), SideLabel.A, RestoreReason.MASTER_RESTORE);

        SnapshotLinks after = new EntityPairSnapshotRepository(dsl()).findById(referencing.id())
                .orElseThrow().links();
        assertThat(after.written()).isTrue();
        assertThat(after.targetsOf("parent")).isEmpty();
        assertThat(after.targetsOf("related")).containsExactly(other.id());
        assertThat(pairs.rereadsOwed(dsl(), referencing.id()))
                .as("the surviving side holds the link, and the ordinary comparison carries it once the"
                        + " target has a number (LINK-21) — or not, if it was taken off there too")
                .containsOnlyKeys(SideLabel.B);
        assertThat(pairs.rereadsOwed(dsl(), unrelated.id())).isEmpty();
        assertThat(new EntityPairSnapshotRepository(dsl()).findById(unrelated.id()).orElseThrow()
                .links().targetsOf("related")).containsExactly(other.id());
    }

    @Test
    @DisplayName("RST-4.3: the waits of other pairs naming the rebound one are not closed")
    void otherPairsWaitsStay() {
        UUID flowId = newFlow();
        EntityPair restored = synced(flowId, "OWN-1", "EXT-1");
        EntityPair waiting = synced(flowId, "OWN-2", "EXT-2");
        lifecycle.defer(dsl(), waiting.id(), "a link to OWN-1");

        lifecycle.rebindForRestore(dsl(), restored.id(), SideLabel.A, RestoreReason.MASTER_RESTORE);

        assertThat(operations.unresolvedFor(dsl(), waiting.id())).hasSize(1);
    }

    // --- fixtures ---------------------------------------------------------

    private EntityPair synced(UUID flowId, String own, String external) {
        EntityPair pair = lifecycle.createPending(dsl(), new EntityPairIdentity(flowId, "task", own, null));
        pairs.recordCounterpart(dsl(), pair.id(), SideLabel.B, external);
        canonize(pair.id());
        return lifecycle.transition(dsl(), pair.id(), PairState.SYNCED);
    }

    private static void withLinks(EntityPair pair, Map<String, Set<UUID>> links) {
        EntityPairSnapshotRepository snapshots = new EntityPairSnapshotRepository(dsl());
        EntityPairSnapshot current = snapshots.findById(pair.id()).orElseThrow();
        snapshots.save(EntityPairSnapshot.of(pair.id(), new CanonEntity(
                        "any", "task", Instant.parse("2026-09-05T12:00:00Z"), false,
                        Map.of(), Map.of("title", TextNode.valueOf("an issue")), 1))
                .withLinks(SnapshotLinks.of(links)));
        assertThat(current).isNotNull();
    }

    private static void replayProgress(EntityPair pair, String externalId) {
        dsl().insertInto(REVISION_REPLAY_PROGRESS)
                .set(REVISION_REPLAY_PROGRESS.FLOW_ID, pair.identity().flowId())
                .set(REVISION_REPLAY_PROGRESS.SELECTION, "task")
                .set(REVISION_REPLAY_PROGRESS.EXTERNAL_ID, externalId)
                .set(REVISION_REPLAY_PROGRESS.LAST_APPLIED_REVISION, "7")
                .set(REVISION_REPLAY_PROGRESS.CREATION_COMPLETE, true)
                .execute();
    }

    private static void attachmentRef(EntityPair pair, SideLabel side, String externalId) {
        dsl().insertInto(ATTACHMENT_REF)
                .set(ATTACHMENT_REF.ID, UUID.randomUUID())
                .set(ATTACHMENT_REF.FLOW_ID, pair.identity().flowId())
                .set(ATTACHMENT_REF.PAIR_ID, pair.id())
                .set(ATTACHMENT_REF.SIDE, side.name())
                .set(ATTACHMENT_REF.EXTERNAL_ID, externalId)
                .set(ATTACHMENT_REF.FILE_NAME, "a.txt")
                .set(ATTACHMENT_REF.CONTENT_TYPE, "text/plain")
                .set(ATTACHMENT_REF.FIRST_SEEN_AT, NOW.atOffset(ZoneOffset.UTC))
                .execute();
    }

    private static UUID commentRef(EntityPair pair, SideLabel side, String externalId, UUID originId) {
        UUID id = UUID.randomUUID();
        dsl().insertInto(COMMENT_REF)
                .set(COMMENT_REF.ID, id)
                .set(COMMENT_REF.FLOW_ID, pair.identity().flowId())
                .set(COMMENT_REF.PAIR_ID, pair.id())
                .set(COMMENT_REF.SIDE, side.name())
                .set(COMMENT_REF.EXTERNAL_ID, externalId)
                .set(COMMENT_REF.ORIGIN_ID, originId)
                .set(COMMENT_REF.FIRST_SEEN_AT, NOW.atOffset(ZoneOffset.UTC))
                .execute();
        return id;
    }

    private static void openLinkRow(EntityPair pair) {
        dsl().insertInto(LINK_ATTACHMENT)
                .set(LINK_ATTACHMENT.ID, UUID.randomUUID())
                .set(LINK_ATTACHMENT.PAIR_ID, pair.id())
                .set(LINK_ATTACHMENT.FLOW_ID, pair.identity().flowId())
                .set(LINK_ATTACHMENT.SELECTION, "task")
                .set(LINK_ATTACHMENT.SOURCE_SIDE, "B")
                .set(LINK_ATTACHMENT.LINKS, JSONB.valueOf("{\"parent\": [\"EXT-9\"]}"))
                .set(LINK_ATTACHMENT.ORIGIN, "APPLICATION")
                .execute();
    }
}
