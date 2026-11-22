package org.tasksyncronizer.core.canon;

import com.fasterxml.jackson.databind.node.TextNode;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class RebaserTest extends AbstractSnapshotPostgresTest {

    @Test
    void planWithNoPriorSnapshotReportsEveryFieldAsChanged() {
        CanonEntity currentState = entity(Map.of("summary", TextNode.valueOf("Fix the bug")));

        RebasePlan plan = planned(Rebaser.plan(UUID.randomUUID(), Optional.empty(), currentState, SnapshotLinks.of(Map.of()), RebaseHold.none()));

        assertThat(plan.changedFields()).containsExactly("summary");
    }

    @Test
    void planReportsOnlyFieldsWhoseHashChangedSinceThePreviousSnapshot() {
        UUID pairId = UUID.randomUUID();
        EntityPairSnapshot previous = EntityPairSnapshot.of(pairId, entity(Map.of(
                "summary", TextNode.valueOf("Original summary"),
                "priority", TextNode.valueOf("high"))));
        CanonEntity currentState = entity(Map.of(
                "summary", TextNode.valueOf("Updated summary"),
                "priority", TextNode.valueOf("high")));

        RebasePlan plan = planned(Rebaser.plan(pairId, Optional.of(previous), currentState, SnapshotLinks.of(Map.of()), RebaseHold.none()));

        assertThat(plan.changedFields()).containsExactly("summary");
    }

    @Test
    void planReportsFieldsThatVanishedFromCurrentState() {
        UUID pairId = UUID.randomUUID();
        EntityPairSnapshot previous = EntityPairSnapshot.of(pairId, entity(Map.of(
                "summary", TextNode.valueOf("Summary"),
                "priority", TextNode.valueOf("high"))));
        CanonEntity currentState = entity(Map.of("summary", TextNode.valueOf("Summary")));

        RebasePlan plan = planned(Rebaser.plan(pairId, Optional.of(previous), currentState, SnapshotLinks.of(Map.of()), RebaseHold.none()));

        assertThat(plan.changedFields()).containsExactly("priority");
    }

    @Test
    void planDoesNotPersistAnything() {
        UUID pairId = UUID.randomUUID();
        EntityPairSnapshotRepository repository = new EntityPairSnapshotRepository(dsl);

        Rebaser.plan(pairId, Optional.empty(), entity(Map.of("summary", TextNode.valueOf("Fix the bug"))),
                SnapshotLinks.of(Map.of()), RebaseHold.none());

        assertThat(repository.findById(pairId)).isEmpty();
    }

    @Test
    void applyPersistsExactlyTheProposedSnapshot() {
        // A real pair: rebasing writes the snapshot of a pair that exists,
        // and the snapshot repository no longer creates one.
        UUID pairId = newPair();
        EntityPairSnapshotRepository repository = new EntityPairSnapshotRepository(dsl);
        RebasePlan plan = planned(Rebaser.plan(pairId, Optional.empty(), entity(Map.of("summary", TextNode.valueOf("Fix the bug"))),
                SnapshotLinks.of(Map.of()), RebaseHold.none()));

        EntityPairSnapshot applied = Rebaser.apply(plan, repository);

        assertThat(applied).isEqualTo(plan.proposedSnapshot());
        assertThat(repository.findById(pairId)).contains(plan.proposedSnapshot());
    }

    @Test
    void rebasingRecomputesTheLinksPartAndReportsItWithoutCarryingIt() {
        // CANON-10.3: the links are recomputed with everything else, and a
        // difference found while realigning is reported rather than turned into
        // a transfer — the same rule D48 already states for field values.
        UUID pairId = UUID.randomUUID();
        UUID wasParent = UUID.randomUUID();
        UUID isParent = UUID.randomUUID();
        EntityPairSnapshot previous = EntityPairSnapshot
                .of(pairId, entity(Map.of("summary", TextNode.valueOf("Summary"))))
                .withLinks(SnapshotLinks.of(Map.of("parent", java.util.List.of(wasParent))));

        RebasePlan plan = planned(Rebaser.plan(pairId, Optional.of(previous),
                entity(Map.of("summary", TextNode.valueOf("Summary"))),
                SnapshotLinks.of(Map.of("parent", java.util.List.of(isParent))), RebaseHold.none()));

        assertThat(plan.proposedSnapshot().links().targetsOf("parent")).containsExactly(isParent);
        assertThat(plan.changedLinkFields()).containsExactly("parent");
        assertThat(plan.changedFields())
                .as("a link field is not a value field, and folding the two would have a rebase"
                        + " report a value change where none happened")
                .isEmpty();
    }

    @Test
    void rebasingAPairWhoseLinksWereNeverWrittenReportsNoLinkChange() {
        UUID pairId = UUID.randomUUID();
        EntityPairSnapshot previous = EntityPairSnapshot.of(
                pairId, entity(Map.of("summary", TextNode.valueOf("Summary"))));

        RebasePlan plan = planned(Rebaser.plan(pairId, Optional.of(previous),
                entity(Map.of("summary", TextNode.valueOf("Summary"))),
                SnapshotLinks.notWritten(), RebaseHold.none()));

        assertThat(plan.proposedSnapshot().links().written()).isFalse();
        assertThat(plan.changedLinkFields()).isEmpty();
    }

    @Test
    void aPairHeldByAnUnplayedRemainderIsSkippedAndNothingIsPersisted() {
        // D116. The pair is not realigned and no plan exists for it at all, so
        // there is nothing an `apply` could be handed by mistake.
        UUID pairId = newPair();
        EntityPairSnapshotRepository repository = new EntityPairSnapshotRepository(dsl);

        RebaseDecision decision = Rebaser.plan(pairId, Optional.empty(),
                entity(Map.of("summary", TextNode.valueOf("Fix the bug"))),
                SnapshotLinks.of(Map.of()), RebaseHold.of(java.util.Set.of(pairId)));

        assertThat(decision).isEqualTo(new RebaseDecision.Skipped(pairId));
        assertThat(repository.findById(pairId))
                .as("its snapshot stays exactly where the replay left it (D112)")
                .hasValueSatisfying(snapshot -> assertThat(snapshot.canonVersion()).isZero());
    }

    /**
     * The plan of a decision that is one — every case here is about what
     * rebasing computes, and nothing holds these pairs.
     */
    private static RebasePlan planned(RebaseDecision decision) {
        return ((RebaseDecision.Rebase) decision).plan();
    }

    private static CanonEntity entity(Map<String, com.fasterxml.jackson.databind.JsonNode> fields) {
        return new CanonEntity("EXT-1", "issue", Instant.parse("2026-08-17T10:00:00Z"), false, Map.of(), fields, 1);
    }
}