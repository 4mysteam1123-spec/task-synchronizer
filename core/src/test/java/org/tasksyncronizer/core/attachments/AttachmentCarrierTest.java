package org.tasksyncronizer.core.attachments;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.pair.DeferredOperations;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.pair.PairState;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The carrier itself (LINK-28): a row per reference of one side, a
 * correspondence that is computed rather than stored, and a journal that
 * nothing takes a row out of.
 */
class AttachmentCarrierTest extends AbstractAttachmentPostgresTest {

    private static final Instant NOW = Instant.parse("2026-09-15T10:00:00Z");

    /**
     * Both directions of the one selection open — what the job hands the query
     * for a flow that polls both sides and writes to both (LINK-19). The query
     * is about the anti-join here; which directions are open is the predicate's
     * question, asked by the job.
     */
    private static final java.util.Map<SideLabel, java.util.Set<String>> BOTH_DIRECTIONS =
            java.util.Map.of(SideLabel.A, java.util.Set.of("task"), SideLabel.B, java.util.Set.of("task"));

    private final AttachmentRefRepository carrier = new AttachmentRefRepository();

    @Test
    @DisplayName("LINK-28.3: a reference is known before its hash is, and that is what selects it")
    void aReferenceIsRecordedWithoutAHashAndIsWorkForHashing() {
        UUID flow = newFlow();
        UUID pair = pairedRecord(flow, "PPTS-1", "4242");

        carrier.record(dsl(), flow, pair, SideLabel.A, reference("storage-1", 25), NOW);

        assertThat(carrier.awaitingHash(dsl(), flow, 10))
                .singleElement()
                .satisfies(row -> {
                    assertThat(row.hashed()).isFalse();
                    assertThat(row.externalId()).isEqualTo("storage-1");
                    assertThat(row.side()).isEqualTo(SideLabel.A);
                });
        assertThat(carrier.awaitingTransfer(dsl(), flow, 10, BOTH_DIRECTIONS))
                .as("nothing can be carried before its content has been identified")
                .isEmpty();
    }

    @Test
    @DisplayName("LINK-28.1: one file on two records is two rows, and carrying one is not carrying the other")
    void theSameFileOnTwoRecordsIsTwoRows() {
        UUID flow = newFlow();
        UUID first = pairedRecord(flow, "PPTS-1", "4242");
        UUID second = pairedRecord(flow, "PPTS-2", "4243");
        carrier.record(dsl(), flow, first, SideLabel.A, reference("storage-1", 25), NOW);
        carrier.record(dsl(), flow, second, SideLabel.A, reference("storage-2", 25), NOW);
        hash(first, SideLabel.A, "storage-1", "abc");
        hash(second, SideLabel.A, "storage-2", "abc");

        // The counterpart of the *first* record now holds the content.
        carrier.record(dsl(), flow, first, SideLabel.B, reference("att-9", 25), NOW);
        hash(first, SideLabel.B, "att-9", "abc");

        assertThat(carrier.awaitingTransfer(dsl(), flow, 10, BOTH_DIRECTIONS))
                .as("the carrier's question is whether the counterpart of THIS record holds the"
                        + " content, so one identical file already carried for another record"
                        + " settles nothing here")
                .extracting(StoredAttachmentRef::pairId)
                .containsExactly(second);
    }

    @Test
    @DisplayName("LINK-28.2: one side may hold two references to one content, which travels once")
    void oneSideMayHoldTwoReferencesToOneContent() {
        UUID flow = newFlow();
        UUID pair = pairedRecord(flow, "PPTS-1", "4242");
        // Measured: sferaTasks issues a fresh storageId per upload, so the same
        // file attached twice is two references with one hash — which a row
        // keyed by (pair_id, sha256) could not express at all.
        carrier.record(dsl(), flow, pair, SideLabel.A, reference("storage-1", 25), NOW);
        carrier.record(dsl(), flow, pair, SideLabel.A, reference("storage-2", 25), NOW);
        hash(pair, SideLabel.A, "storage-1", "abc");
        hash(pair, SideLabel.A, "storage-2", "abc");

        List<StoredAttachmentRef> transferable = carrier.awaitingTransfer(dsl(), flow, 10, BOTH_DIRECTIONS);

        assertThat(transferable).hasSize(2);
        assertThat(transferable).extracting(StoredAttachmentRef::sha256).containsOnly("abc");
        // And once the content is on the other side, neither of them is work.
        carrier.record(dsl(), flow, pair, SideLabel.B, reference("att-9", 25), NOW);
        hash(pair, SideLabel.B, "att-9", "abc");
        assertThat(carrier.awaitingTransfer(dsl(), flow, 10, BOTH_DIRECTIONS))
                .as("what is carried is the content, so the counterpart gets it once")
                .isEmpty();
    }

    @Test
    @DisplayName("LINK-28.5: a detached attachment does not come back from the other side")
    void aWithdrawnAttachmentIsNotCarriedBack() {
        UUID flow = newFlow();
        UUID pair = pairedRecord(flow, "PPTS-1", "4242");
        carrier.record(dsl(), flow, pair, SideLabel.A, reference("storage-1", 25), NOW);
        hash(pair, SideLabel.A, "storage-1", "abc");
        // Carried to B.
        carrier.record(dsl(), flow, pair, SideLabel.B, reference("att-9", 25), NOW);
        hash(pair, SideLabel.B, "att-9", "abc");

        // A person detaches it on A, and a later tick reads the record again —
        // which, on the intake, means recording what is there now and nothing
        // else. The row of side A stays exactly where it is.
        assertThat(carrier.ofPair(dsl(), pair))
                .as("the row means 'this content WAS on this side'; taken away, the anti-join would"
                        + " see the content on B and not on A and carry the file back, every tick,"
                        + " however many times it is removed")
                .hasSize(2);
        assertThat(carrier.awaitingTransfer(dsl(), flow, 10, BOTH_DIRECTIONS)).isEmpty();
    }

    @Test
    @DisplayName("LINK-9.5: a tombstone's rows are no work, and go with the pair")
    void aTombstoneIsNoWorkAndItsRowsLeaveWithIt() {
        UUID flow = newFlow();
        UUID pair = pairedRecord(flow, "PPTS-1", "4242");
        carrier.record(dsl(), flow, pair, SideLabel.A, reference("storage-1", 25), NOW);
        hash(pair, SideLabel.A, "storage-1", "abc");
        EntityPairRepository pairs = new EntityPairRepository();
        PairLifecycle lifecycle = new PairLifecycle(
                java.time.Clock.systemUTC(), DeferredOperations.unavailable());
        lifecycle.transition(dsl(), pair, PairState.SYNCED);
        lifecycle.transition(dsl(), pair, PairState.DELETED);

        assertThat(carrier.awaitingTransfer(dsl(), flow, 10, BOTH_DIRECTIONS))
                .as("both identifiers are there, so a selection by identifiers alone would offer it"
                        + " and meet a refusal on every tick until the cleanup")
                .isEmpty();

        pairs.deleteTombstone(dsl(), pair);

        assertThat(carrier.ofPair(dsl(), pair)).isEmpty();
    }

    @Test
    @DisplayName("LINK-30.6: a row closed by the limit comes back when the limit admits it")
    void aRowClosedByTheLimitReopensByItself() {
        UUID flow = newFlow();
        UUID pair = pairedRecord(flow, "PPTS-1", "4242");
        carrier.record(dsl(), flow, pair, SideLabel.A, reference("storage-1", -1), NOW);
        hash(pair, SideLabel.A, "storage-1", "abc");
        UUID row = carrier.ofPair(dsl(), pair).get(0).id();
        carrier.close(dsl(), row, AttachmentClosure.TOO_LARGE, 300_000_000L, NOW);

        assertThat(carrier.awaitingTransfer(dsl(), flow, 10, BOTH_DIRECTIONS)).isEmpty();
        assertThat(carrier.reopenWithinLimit(dsl(), flow, 100_000_000L))
                .as("a limit still below the observed size changes nothing")
                .isZero();

        assertThat(carrier.reopenWithinLimit(dsl(), flow, 500_000_000L)).isEqualTo(1);
        assertThat(carrier.awaitingTransfer(dsl(), flow, 10, BOTH_DIRECTIONS))
                .as("the intake creates no rows afresh — the carrier is a journal — so without this"
                        + " a limit an operator raised would carry nothing and they would never"
                        + " find out why")
                .hasSize(1);
    }

    @Test
    @DisplayName("LINK-30.5: a reference withdrawn before hashing goes; one already hashed stays")
    void onlyAnUnhashedReferenceMayBeWithdrawn() {
        UUID flow = newFlow();
        UUID pair = pairedRecord(flow, "PPTS-1", "4242");
        carrier.record(dsl(), flow, pair, SideLabel.A, reference("storage-1", 25), NOW);
        carrier.record(dsl(), flow, pair, SideLabel.A, reference("storage-2", 25), NOW);
        hash(pair, SideLabel.A, "storage-2", "abc");
        List<StoredAttachmentRef> rows = carrier.ofPair(dsl(), pair);

        assertThat(carrier.withdrawUnhashed(dsl(), idOf(rows, "storage-1"))).isEqualTo(1);
        assertThat(carrier.withdrawUnhashed(dsl(), idOf(rows, "storage-2")))
                .as("a hashed row is evidence the content was there; withdrawn, the anti-join"
                        + " carries the file back to the side it was removed from")
                .isZero();
    }

    @Test
    @DisplayName("LINK-32: recording a reference twice leaves the first row, hash and all")
    void theIntakeIsInsertOnlyAndIdempotent() {
        UUID flow = newFlow();
        UUID pair = pairedRecord(flow, "PPTS-1", "4242");
        carrier.record(dsl(), flow, pair, SideLabel.A, reference("storage-1", 25), NOW);
        hash(pair, SideLabel.A, "storage-1", "abc");

        carrier.record(dsl(), flow, pair, SideLabel.A, reference("storage-1", 25), NOW);

        assertThat(carrier.ofPair(dsl(), pair))
                .singleElement()
                .satisfies(row -> assertThat(row.sha256())
                        .as("the hash cost a download; the reference names one blob for ever")
                        .isEqualTo("abc"));
    }

    private static AttachmentReference reference(String externalId, long sizeBytes) {
        return new AttachmentReference(externalId, externalId + ".txt", "text/plain", sizeBytes);
    }

    private void hash(UUID pair, SideLabel side, String externalId, String sha256) {
        StoredAttachmentRef row = carrier.ofPair(dsl(), pair).stream()
                .filter(candidate -> candidate.side() == side && candidate.externalId().equals(externalId))
                .findFirst()
                .orElseThrow();
        carrier.hashed(dsl(), row.id(), sha256, 25);
    }

    private static UUID idOf(List<StoredAttachmentRef> rows, String externalId) {
        return rows.stream()
                .filter(row -> row.externalId().equals(externalId))
                .findFirst()
                .orElseThrow()
                .id();
    }
}
