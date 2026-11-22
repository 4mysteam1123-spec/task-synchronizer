package org.tasksyncronizer.core.comments;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairState;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What the comment job picks up, and what it leaves alone (CMT-7, CMT-8).
 *
 * <p>One query per flow, never a walk over its pairs — the same shape LINK-7
 * requires of the attachment job, and for the same reason.
 */
class CommentScanSelectionTest extends AbstractCommentPostgresTest {

    private static final Instant NOON = Instant.parse("2026-09-16T12:00:00Z");

    private final CommentScanRepository scans = new CommentScanRepository();
    private final CommentRefRepository carrier = new CommentRefRepository();

    @Test
    @DisplayName("CMT-7.2: a pair-side nobody has looked at is work, with no mark at all")
    void aPairSideNeverLookedAtIsAlwaysWork() {
        UUID flow = newFlow();
        UUID pair = pairedRecord(flow, "PPTS-1", "4242");

        assertThat(due(flow, Set.of()))
                .as("this is how turning the transfer on over existing pairs carries their history,"
                        + " and how a counterpart created by the backfill and never edited since"
                        + " gets the original's comments")
                .extracting(CommentWork::pairId, CommentWork::side)
                .containsExactlyInAnyOrder(
                        org.assertj.core.api.Assertions.tuple(pair, SideLabel.A),
                        org.assertj.core.api.Assertions.tuple(pair, SideLabel.B));
    }

    @Test
    @DisplayName("CMT-8: a pair-side read through, with nothing outstanding, is not read again")
    void aPairSideThatWasReadThroughIsLeftAlone() {
        UUID flow = newFlow();
        UUID pair = pairedRecord(flow, "PPTS-1", "4242");

        scans.scanned(dsl(), flow, pair, SideLabel.A, NOON);
        scans.scanned(dsl(), flow, pair, SideLabel.B, NOON);

        assertThat(due(flow, Set.of())).isEmpty();
    }

    @Test
    @DisplayName("CMT-7.1: a mark from the poll tick puts it back into work")
    void aMarkPutsAPairSideBackIntoWork() {
        UUID flow = newFlow();
        UUID pair = pairedRecord(flow, "PPTS-1", "4242");
        scans.scanned(dsl(), flow, pair, SideLabel.A, NOON);
        scans.scanned(dsl(), flow, pair, SideLabel.B, NOON);

        scans.mark(dsl(), flow, pair, SideLabel.A, NOON.plusSeconds(60));

        assertThat(due(flow, Set.of()))
                .extracting(CommentWork::side).containsExactly(SideLabel.A);
    }

    @Test
    @DisplayName("CMT-8: an original that has not travelled keeps its pair-side in work")
    void anUntransferredOriginalIsWorkOnItsOwn() {
        UUID flow = newFlow();
        UUID pair = pairedRecord(flow, "PPTS-1", "4242");
        scans.scanned(dsl(), flow, pair, SideLabel.A, NOON);
        scans.scanned(dsl(), flow, pair, SideLabel.B, NOON);
        carrier.record(dsl(), flow, pair, SideLabel.A, "20", NOON);

        assertThat(due(flow, Set.of()))
                .as("a tick cut short by its budget leaves the rest to the next one, and this is"
                        + " what brings it back — computed by a query over the carrier rather than"
                        + " by a second mark, which would be a second answer to one question")
                .extracting(CommentWork::side).containsExactly(SideLabel.A);
    }

    @Test
    @DisplayName("CMT-8: a pair an open incident holds is not re-read over the same outstanding work")
    void aBlockedPairIsNotReReadEveryTick() {
        UUID flow = newFlow();
        UUID pair = pairedRecord(flow, "PPTS-1", "4242");
        scans.scanned(dsl(), flow, pair, SideLabel.A, NOON);
        scans.scanned(dsl(), flow, pair, SideLabel.B, NOON);
        carrier.record(dsl(), flow, pair, SideLabel.A, "20", NOON);

        assertThat(due(flow, Set.of(pair)))
                .as("without this the blocked pair-side would be read on every tick for as long as"
                        + " the incident is open, and the read is an external call")
                .isEmpty();
    }

    @Test
    @DisplayName("CMT-8: a mark still reaches a blocked pair, because a new comment has to be taken in")
    void aBlockedPairIsStillLookedAtWhenTheTickDeliveredIt() {
        UUID flow = newFlow();
        UUID pair = pairedRecord(flow, "PPTS-1", "4242");
        scans.scanned(dsl(), flow, pair, SideLabel.A, NOON);
        scans.scanned(dsl(), flow, pair, SideLabel.B, NOON);
        carrier.record(dsl(), flow, pair, SideLabel.A, "20", NOON);

        scans.mark(dsl(), flow, pair, SideLabel.A, NOON.plusSeconds(60));

        assertThat(due(flow, Set.of(pair)))
                .as("blocking is about carrying, not about knowing: a comment written while an"
                        + " incident is open is still recorded, and travels once it is settled")
                .extracting(CommentWork::side).containsExactly(SideLabel.A);
    }

    @Test
    @DisplayName("CMT-8.6: «there is no such record» takes the pair-side out until a poll brings it back")
    void anAbsentRecordIsNotAskedAboutEveryTick() {
        UUID flow = newFlow();
        UUID pair = pairedRecord(flow, "PPTS-1", "4242");
        scans.scanned(dsl(), flow, pair, SideLabel.A, NOON);
        scans.scanned(dsl(), flow, pair, SideLabel.B, NOON);
        carrier.record(dsl(), flow, pair, SideLabel.A, "20", NOON);

        scans.targetMissing(dsl(), flow, pair, SideLabel.A, NOON.plusSeconds(10));

        assertThat(due(flow, Set.of()))
                .as("the refusal is a signal and not a verdict: no incident, no conclusion about a"
                        + " deletion, and no repeat every tick — what became of the record is"
                        + " `deletions`' question")
                .isEmpty();

        scans.mark(dsl(), flow, pair, SideLabel.A, NOON.plusSeconds(600));

        assertThat(due(flow, Set.of()))
                .extracting(CommentWork::side).containsExactly(SideLabel.A);
    }

    @Test
    @DisplayName("CMT-8.4: a tombstone is never read, and neither is a pair naming one side")
    void aTombstoneAndAHalfPairAreNotWork() {
        UUID flow = newFlow();
        UUID tombstone = pairedRecord(flow, "PPTS-1", "4242");
        new EntityPairRepository().updateState(
                dsl(), tombstone, PairState.PENDING, PairState.DELETED, null, null, NOON);
        UUID halfPair = new EntityPairRepository().createPending(dsl(),
                new org.tasksyncronizer.core.pair.EntityPairIdentity(flow, "task", "PPTS-2", null),
                NOON).id();

        assertThat(due(flow, Set.of()))
                .as("a tombstone is the one state where both identifiers are present and one side no"
                        + " longer serves the record, so a selection by identifiers alone would meet"
                        + " a refusal on every tick (the form LINK-9.5 takes)")
                .extracting(CommentWork::pairId)
                .doesNotContain(tombstone, halfPair);
    }

    @Test
    @DisplayName("CMT-8: work carries the identifiers the job addresses both systems by")
    void workCarriesWhatTheJobNeedsToAskWith() {
        UUID flow = newFlow();
        UUID pair = pairedRecord(flow, "PPTS-1", "4242");

        assertThat(due(flow, Set.of()))
                .filteredOn(work -> work.side() == SideLabel.A)
                .singleElement()
                .satisfies(work -> {
                    assertThat(work.idOnSide()).isEqualTo("PPTS-1");
                    assertThat(work.idOnOther()).isEqualTo("4242");
                    assertThat(work.selection()).isEqualTo("task");
                });
    }
    @Test
    @DisplayName("CMT-10: a side whose read an undecided refusal holds is not work on any arm")
    void aRefusedReadIsNotRepeatedByAnyArm() {
        UUID flow = newFlow();
        UUID pair = pairedRecord(flow, "PPTS-1", "4242");
        scans.mark(dsl(), flow, pair, SideLabel.A, NOON);
        carrier.record(dsl(), flow, pair, SideLabel.A, "20", NOON);

        assertThat(scans.due(dsl(), flow, new CommentScanRepository.Filter(
                        Set.of(), Map.of(SideLabel.A, Set.of(pair)), carryingEverywhere()), 10, null))
                .as("never looked at, marked and owing an original, A is still not read: the refusal is"
                        + " about the read itself, and each of those arms would repeat it every tick")
                .extracting(CommentWork::side).containsExactly(SideLabel.B);
    }

    @Test
    @DisplayName("CMT-8.8: an original with nowhere to go does not keep its side in work")
    void anOriginalWithNowhereToGoIsNotWork() {
        UUID flow = newFlow();
        UUID pair = pairedRecord(flow, "PPTS-1", "4242");
        scans.scanned(dsl(), flow, pair, SideLabel.A, NOON);
        scans.scanned(dsl(), flow, pair, SideLabel.B, NOON);
        carrier.record(dsl(), flow, pair, SideLabel.A, "20", NOON);

        assertThat(scans.due(dsl(), flow, new CommentScanRepository.Filter(
                        Set.of(), Map.of(), Map.of(SideLabel.B, Set.of("task"))), 10, null))
                .as("the flow stopped writing to B: the look would take nothing down and read nothing,"
                        + " and the original would put A at the head of the work on every tick")
                .isEmpty();
    }

    @Test
    @DisplayName("CMT-8: where the work starts rotates past the pair the previous tick reached")
    void theWorkStartsPastWhereThePreviousTickStopped() {
        UUID flow = newFlow();
        List<UUID> inOrder = java.util.stream.Stream.of(
                        pairedRecord(flow, "PPTS-1", "4241"),
                        pairedRecord(flow, "PPTS-2", "4242"),
                        pairedRecord(flow, "PPTS-3", "4243"))
                .sorted(Comparator.comparing(UUID::toString))
                .toList();

        assertThat(scans.due(dsl(), flow, filter(Set.of()), 2, inOrder.get(1)))
                .as("a fixed order with a limit serves its head on every tick, and a head that never"
                        + " makes progress takes the tail's turn for ever")
                .extracting(CommentWork::pairId, CommentWork::side)
                .containsExactly(
                        org.assertj.core.api.Assertions.tuple(inOrder.get(2), SideLabel.A),
                        org.assertj.core.api.Assertions.tuple(inOrder.get(2), SideLabel.B));
        assertThat(scans.due(dsl(), flow, filter(Set.of()), 4, inOrder.get(1)))
                .as("and it wraps round to the start of the order")
                .extracting(CommentWork::pairId)
                .containsExactly(inOrder.get(2), inOrder.get(2), inOrder.get(0), inOrder.get(0));
    }

    @Test
    @DisplayName("CMT-8.6: the work says when the side it would write to is known to be absent")
    void workSaysTheCounterpartIsAbsent() {
        UUID flow = newFlow();
        UUID pair = pairedRecord(flow, "PPTS-1", "4242");
        scans.targetMissing(dsl(), flow, pair, SideLabel.B, NOON);

        assertThat(due(flow, Set.of()))
                .as("read in the query that selected the work, rather than asked again per look")
                .singleElement()
                .satisfies(work -> {
                    assertThat(work.side()).isEqualTo(SideLabel.A);
                    assertThat(work.counterpartKnownAbsent()).isTrue();
                });
    }

    private List<CommentWork> due(UUID flow, Set<UUID> held) {
        return scans.due(dsl(), flow, filter(held), 10, null);
    }

    /** A flow that writes to both sides and holds no read. */
    static CommentScanRepository.Filter filter(Set<UUID> held) {
        return new CommentScanRepository.Filter(held, Map.of(), carryingEverywhere());
    }

    private static Map<SideLabel, Set<String>> carryingEverywhere() {
        return Map.of(SideLabel.A, Set.of("task"), SideLabel.B, Set.of("task"));
    }
}
