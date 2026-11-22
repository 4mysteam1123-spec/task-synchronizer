package org.tasksyncronizer.core.changeapplication;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.TextNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.canon.CanonCodec;
import org.tasksyncronizer.core.canon.EntityPairSnapshot;
import org.tasksyncronizer.core.canon.SnapshotLinks;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The comparison over a whole record: one field at a time, against the pair's
 * persisted snapshot, with link fields kept out by name (APL-1).
 */
class SnapshotComparisonTest {

    private static final UUID PAIR = UUID.randomUUID();

    private static EntityPairSnapshot snapshot(Map<String, String> values) {
        Map<String, JsonNode> fields = new LinkedHashMap<>();
        Map<String, String> hashes = new LinkedHashMap<>();
        values.forEach((field, value) -> {
            fields.put(field, TextNode.valueOf(value));
            hashes.put(field, CanonCodec.hashFieldValue(TextNode.valueOf(value)));
        });
        return new EntityPairSnapshot(PAIR, fields, hashes, SnapshotLinks.notWritten(), 1);
    }

    /** A side that reads exactly the fields it carries — the ordinary case. */
    private static SideState side(SideLabel label, Map<String, String> values) {
        return side(label, values.keySet(), values);
    }

    private static SideState side(SideLabel label, Set<String> reads, Map<String, String> values) {
        Map<String, JsonNode> fields = new LinkedHashMap<>();
        values.forEach((field, value) -> fields.put(field, TextNode.valueOf(value)));
        return SideState.of(label, reads, fields);
    }

    @Test
    @DisplayName("APL-1.1: one field moved, and the record's unchanged fields do not enter the comparison")
    void onlyTheFieldThatMovedIsReported() {
        Map<String, ThreeWayOutcome> moved = SnapshotComparison.of(
                snapshot(Map.of("status", "Active", "summary", "Fix it")),
                side(SideLabel.A, Map.of("status", "Closed", "summary", "Fix it")),
                side(SideLabel.B, Map.of("status", "Active", "summary", "Fix it")),
                Set.of());

        assertThat(moved).containsOnlyKeys("status");
        assertThat(moved.get("status")).isEqualTo(new ThreeWayOutcome.ChangedOnOneSide(SideLabel.A));
    }

    @Test
    @DisplayName("APL-4.1: a contested field and an uncontested one are reported apart, not merged")
    void contestedAndUncontestedAreIndependent() {
        Map<String, ThreeWayOutcome> moved = SnapshotComparison.of(
                snapshot(Map.of("status", "Active", "summary", "Fix it")),
                side(SideLabel.A, Map.of("status", "Closed", "summary", "Fix it well")),
                side(SideLabel.B, Map.of("status", "Resolved", "summary", "Fix it")),
                Set.of());

        assertThat(moved).containsOnlyKeys("status", "summary");
        assertThat(moved.get("status")).isEqualTo(new ThreeWayOutcome.Diverged());
        assertThat(moved.get("summary")).isEqualTo(new ThreeWayOutcome.ChangedOnOneSide(SideLabel.A));
    }

    @Test
    @DisplayName("APL-1.3: a link field is kept out of the comparison by name, not by not being in a patch")
    void linkFieldsNeverEnterTheComparison() {
        Map<String, ThreeWayOutcome> moved = SnapshotComparison.of(
                snapshot(Map.of("status", "Active")),
                side(SideLabel.A, Map.of("status", "Active", "parent", "TASK-1")),
                side(SideLabel.B, Map.of("status", "Active", "parent", "TASK-2")),
                Set.of("parent"));

        assertThat(moved).isEmpty();
    }

    @Test
    @DisplayName("APL-1.2: a record absent on one side makes every one of its fields absent")
    void anAbsentRecordIsAbsentInEveryField() {
        Map<String, ThreeWayOutcome> moved = SnapshotComparison.of(
                snapshot(Map.of("status", "Active", "summary", "Fix it")),
                side(SideLabel.A, Map.of("status", "Active", "summary", "Fix it")),
                SideState.deleted(SideLabel.B, Set.of("status", "summary")),
                Set.of());

        assertThat(moved).containsOnlyKeys("status", "summary");
        assertThat(moved.values())
                .allMatch(outcome -> outcome.equals(new ThreeWayOutcome.ChangedOnOneSide(SideLabel.B)));
    }

    @Test
    @DisplayName("A field only one side declares is compared against an absent snapshot value")
    void aFieldTheSnapshotNeverCarriedIsStillCompared() {
        Map<String, ThreeWayOutcome> moved = SnapshotComparison.of(
                snapshot(Map.of("status", "Active")),
                side(SideLabel.A, Map.of("status", "Active", "product", "Kernel")),
                side(SideLabel.B, Map.of("status", "Active")),
                Set.of());

        assertThat(moved).containsOnlyKeys("product");
        assertThat(moved.get("product")).isEqualTo(new ThreeWayOutcome.ChangedOnOneSide(SideLabel.A));
    }

    @Test
    @DisplayName("APL-1.4: a field one side does not map is unknown there, not deleted there")
    void aFieldASideDoesNotMapIsNotADeletionOnThatSide() {
        Map<String, ThreeWayOutcome> moved = SnapshotComparison.of(
                snapshot(Map.of("status", "Active", "changedDate", "2026-09-09")),
                side(SideLabel.A, Set.of("status"), Map.of("status", "Active")),
                side(SideLabel.B, Set.of("status", "changedDate"),
                        Map.of("status", "Active", "changedDate", "2026-09-09")),
                Set.of());

        assertThat(moved)
                .as("the own side was never asked about `changedDate`, so it has not dropped it")
                .isEmpty();
    }

    @Test
    @DisplayName("APL-1.4: and the other side's first edit of such a field is not a divergence")
    void anEditOfAFieldOnlyOneSideMapsIsNotADivergence() {
        Map<String, ThreeWayOutcome> moved = SnapshotComparison.of(
                snapshot(Map.of("changedDate", "2026-09-09")),
                side(SideLabel.A, Set.of("status"), Map.of()),
                side(SideLabel.B, Set.of("changedDate"), Map.of("changedDate", "2026-09-10")),
                Set.of());

        assertThat(moved.get("changedDate"))
                .as("read as an absence on A, this is the two sides moving apart on every"
                        + " record the external system stamps — and the pair is parked for it")
                .isEqualTo(new ThreeWayOutcome.ChangedOnOneSide(SideLabel.B));
    }

    @Test
    @DisplayName("A side that maps a field and no longer carries it has still dropped it")
    void aMappedFieldThatWentAwayIsStillADeletion() {
        Map<String, ThreeWayOutcome> moved = SnapshotComparison.of(
                snapshot(Map.of("product", "Kernel")),
                side(SideLabel.A, Set.of("product"), Map.of()),
                side(SideLabel.B, Set.of("product"), Map.of("product", "Kernel")),
                Set.of());

        assertThat(moved.get("product"))
                .isEqualTo(new ThreeWayOutcome.ChangedOnOneSide(SideLabel.A));
    }

    @Test
    @DisplayName("APL-2.1: a record neither side touched owes nothing at all")
    void anUntouchedRecordOwesNothing() {
        Map<String, ThreeWayOutcome> moved = SnapshotComparison.of(
                snapshot(Map.of("status", "Active", "summary", "Fix it")),
                side(SideLabel.A, Map.of("status", "Active", "summary", "Fix it")),
                side(SideLabel.B, Map.of("status", "Active", "summary", "Fix it")),
                Set.of());

        assertThat(moved).isEmpty();
    }
}
