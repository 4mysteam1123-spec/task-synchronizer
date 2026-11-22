package org.tasksyncronizer.core.canon;

import com.fasterxml.jackson.databind.node.TextNode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EntityPairSnapshotRepositoryTest extends AbstractSnapshotPostgresTest {

    @Test
    void savedSnapshotIsReadBackUnchanged() {
        EntityPairSnapshotRepository repository = new EntityPairSnapshotRepository(dsl);
        UUID id = newPair();
        EntityPairSnapshot snapshot = new EntityPairSnapshot(
                id,
                Map.of("summary", TextNode.valueOf("Fix the bug")),
                Map.of("summary", CanonCodec.hashFieldValue(TextNode.valueOf("Fix the bug"))),
                SnapshotLinks.notWritten(), 1);

        repository.save(snapshot);
        Optional<EntityPairSnapshot> found = repository.findById(id);

        assertThat(found).contains(snapshot);
    }

    @Test
    void savingTwiceForSameIdUpdatesRatherThanDuplicates() {
        EntityPairSnapshotRepository repository = new EntityPairSnapshotRepository(dsl);
        UUID id = newPair();
        repository.save(new EntityPairSnapshot(id,
                Map.of("summary", TextNode.valueOf("Original")),
                Map.of("summary", CanonCodec.hashFieldValue(TextNode.valueOf("Original"))),
                SnapshotLinks.notWritten(), 1));

        EntityPairSnapshot updated = new EntityPairSnapshot(id,
                Map.of("summary", TextNode.valueOf("Updated")),
                Map.of("summary", CanonCodec.hashFieldValue(TextNode.valueOf("Updated"))),
                SnapshotLinks.notWritten(), 1);
        repository.save(updated);

        assertThat(repository.findById(id)).contains(updated);
    }

    @Test
    void unknownIdIsNotFound() {
        EntityPairSnapshotRepository repository = new EntityPairSnapshotRepository(dsl);

        assertThat(repository.findById(UUID.randomUUID())).isEmpty();
    }

    @Test
    void savingASnapshotForAPairThatDoesNotExistIsRefused() {
        // The pair's identity and state columns are NOT NULL and belong to
        // entity-pair-lifecycle, so a snapshot cannot conjure the row it
        // annotates: that would be a pair no flow owns and no state machine
        // governs (F13, D12).
        EntityPairSnapshotRepository repository = new EntityPairSnapshotRepository(dsl);
        UUID unknown = UUID.randomUUID();

        assertThatThrownBy(() -> repository.save(new EntityPairSnapshot(unknown,
                Map.of("summary", TextNode.valueOf("Orphan")),
                Map.of("summary", CanonCodec.hashFieldValue(TextNode.valueOf("Orphan"))),
                SnapshotLinks.notWritten(), 1)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(unknown.toString());
    }

    @Test
    void aPairNothingHasWrittenLinksForReadsBackAsNotWritten() {
        // NULL means "the links of this pair have not been written yet", which
        // is what every pair created before the links part carries. Read as
        // "this record has no links", the first tick would strip on the other
        // side everything the load's link phase wrote (CANON-10.1).
        EntityPairSnapshotRepository repository = new EntityPairSnapshotRepository(dsl);
        UUID id = newPair();

        Optional<EntityPairSnapshot> found = repository.findById(id);

        assertThat(found).isPresent();
        assertThat(found.get().links().written()).isFalse();
    }

    @Test
    void anEmptyLinkSetIsStoredAndIsNotTheSameAsNoLinkSet() {
        // A record whose source named no target at all has its links written,
        // and they are none — so the first link added to it later reads as a
        // change rather than as a missing baseline (CANON-10.2).
        EntityPairSnapshotRepository repository = new EntityPairSnapshotRepository(dsl);
        UUID id = newPair();

        repository.save(new EntityPairSnapshot(id, Map.of(), Map.of(), SnapshotLinks.of(Map.of()), 1));

        EntityPairSnapshot found = repository.findById(id).orElseThrow();
        assertThat(found.links().written()).isTrue();
        assertThat(found.links().targets()).isEmpty();
        assertThat(found.links()).isNotEqualTo(SnapshotLinks.notWritten());
    }

    @Test
    void linkTargetsAreStoredAsPairIdsAndReadBackAsSets() {
        EntityPairSnapshotRepository repository = new EntityPairSnapshotRepository(dsl);
        UUID id = newPair();
        UUID parent = newPair();
        UUID blocker = newPair();

        repository.save(new EntityPairSnapshot(id, Map.of(), Map.of(),
                SnapshotLinks.of(Map.of("parent", List.of(parent), "blocks", List.of(blocker, parent))),
                1));

        EntityPairSnapshot found = repository.findById(id).orElseThrow();
        assertThat(found.links().targetsOf("parent")).containsExactly(parent);
        assertThat(found.links().targetsOf("blocks")).containsExactlyInAnyOrder(blocker, parent);
    }

    @Test
    void theSameTargetsInAnotherOrderAreTheSameLinkSet() {
        // Compared by set and never by the order a system returned them in:
        // most systems guarantee none, and a comparison by order produces a
        // change on every tick (LINK-20.2).
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();

        assertThat(SnapshotLinks.of(Map.of("blocks", List.of(first, second))))
                .isEqualTo(SnapshotLinks.of(Map.of("blocks", List.of(second, first))));
    }

    @Test
    void aFieldNamingNoTargetIsTheSameAsAFieldThatIsNotThere() {
        // The load leaves a link field with no targets out of the patch
        // entirely, so "the field is absent" and "the field names nothing" are
        // one fact and must not compare as two.
        assertThat(SnapshotLinks.of(Map.of("parent", List.of())))
                .isEqualTo(SnapshotLinks.of(Map.of()));
    }
}
