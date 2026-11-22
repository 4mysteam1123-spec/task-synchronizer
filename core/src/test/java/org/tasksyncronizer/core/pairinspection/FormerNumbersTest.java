package org.tasksyncronizer.core.pairinspection;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.links.PendingOperations;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.pair.PairState;
import org.tasksyncronizer.core.pair.RestoreReason;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A restored record's former numbers, where an operator looks for them (INSP-17,
 * UI-27): the search finds the pair by a number the record no longer has and
 * says so, the card lists every former number, and the public group — which
 * answers about the mapping in force — finds nothing by one.
 */
class FormerNumbersTest extends AbstractPairInspectionPostgresTest {

    private static final Instant NOON = Instant.parse("2026-09-30T12:00:00Z");

    private final org.tasksyncronizer.core.pair.MutableClock clock =
            new org.tasksyncronizer.core.pair.MutableClock(NOON);
    private final PairLifecycle lifecycle = new PairLifecycle(clock, new PendingOperations());
    private final EntityPairRepository pairs = new EntityPairRepository();
    private final PairSearch search = new PairSearch(dsl(), new SyncIncidentRepository());
    private final PairCards cards = new PairCards(dsl(), new SyncIncidentRepository());
    private final PublicPairLookup lookup = new PublicPairLookup(dsl());

    @Test
    @DisplayName("INSP-17.1: the old number finds the pair, and the match says it was a former number")
    void theOldNumberFindsThePair() {
        String formerNumber = "SFERA-OLD-" + UUID.randomUUID();
        UUID pairId = restoredOnce(sferaToTfs(), formerNumber, "SFERA-NEW-" + UUID.randomUUID());

        PairSearchResult result = search.byIdentifier(formerNumber);

        assertThat(result.pairs()).singleElement().satisfies(match -> {
            assertThat(match.pairId()).isEqualTo(pairId);
            assertThat(match.matchedSides()).as("the pair does not name it now").isEmpty();
            assertThat(match.formerlyMatchedSides()).containsExactly(SideLabel.A);
        });
        assertThat(result.searchedIn()).contains(SearchedIn.FORMER_NUMBERS);
    }

    @Test
    @DisplayName("INSP-17.1: the current number still finds the pair as a current match")
    void theCurrentNumberIsACurrentMatch() {
        String current = "SFERA-NEW-" + UUID.randomUUID();
        restoredOnce(sferaToTfs(), "SFERA-OLD-" + UUID.randomUUID(), current);

        assertThat(search.byIdentifier(current).pairs()).singleElement().satisfies(match -> {
            assertThat(match.matchedSides()).containsExactly(SideLabel.A);
            assertThat(match.formerlyMatchedSides()).isEmpty();
        });
    }

    @Test
    @DisplayName("UI-27.1, INSP-17: the card lists every former number with its moment and reason")
    void theCardListsEveryFormerNumber() {
        UUID flowId = sferaToTfs();
        UUID pairId = restoredOnce(flowId, "SFERA-1", "SFERA-2");
        // A day later, as a second restore of one pair would be: deletions are
        // seen once a reconciliation (D75), and the journal orders by moment.
        clock.advance(java.time.Duration.ofDays(1));
        lifecycle.rebindForRestore(dsl(), pairId, SideLabel.A, RestoreReason.RECORD_RETURNED);
        pairs.recordCounterpart(dsl(), pairId, SideLabel.A, "SFERA-3");

        PairCard card = cards.of(pairId).orElseThrow();

        assertThat(card.formerNumbers()).extracting(FormerNumber::externalId)
                .containsExactly("SFERA-1", "SFERA-2");
        assertThat(card.formerNumbers()).extracting(FormerNumber::reason)
                .containsExactly(RestoreReason.MASTER_RESTORE, RestoreReason.RECORD_RETURNED);
        assertThat(card.formerNumbers()).extracting(FormerNumber::at)
                .containsExactly(NOON, NOON.plus(java.time.Duration.ofDays(1)));
        assertThat(card.formerNumbers()).allSatisfy(number -> assertThat(number.side()).isEqualTo(SideLabel.A));
    }

    @Test
    @DisplayName("INSP-17.2: the public group answers about the mapping in force, and an old number is unknown to it")
    void thePublicGroupDoesNotFindAnOldNumber() {
        String formerNumber = "SFERA-OLD-" + UUID.randomUUID();
        restoredOnce(sferaToTfs(), formerNumber, "SFERA-NEW-" + UUID.randomUUID());

        assertThat(lookup.find("sferaTasks", formerNumber)).isEmpty();
    }

    /** A synchronized pair whose side A was restored under a new number. */
    private UUID restoredOnce(UUID flowId, String formerNumber, String newNumber) {
        UUID pairId = newPair(flowId, formerNumber, "TFS-" + UUID.randomUUID());
        canonize(pairId);
        lifecycle.transition(dsl(), pairId, PairState.SYNCED);
        lifecycle.rebindForRestore(dsl(), pairId, SideLabel.A, RestoreReason.MASTER_RESTORE);
        pairs.recordCounterpart(dsl(), pairId, SideLabel.A, newNumber);
        canonize(pairId);
        lifecycle.transition(dsl(), pairId, PairState.SYNCED);
        return pairId;
    }

    private static UUID sferaToTfs() {
        return newFlow("""
                {"sides": {"A": {"connector": "sferaTasks", "own": true},
                           "B": {"connector": "msTfs"}},
                 "selections": {"task": {}}}""");
    }
}
