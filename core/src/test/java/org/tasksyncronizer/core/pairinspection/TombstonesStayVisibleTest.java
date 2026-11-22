package org.tasksyncronizer.core.pairinspection;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;
import org.tasksyncronizer.core.pair.DeferredOperations;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.pair.PairState;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task 2.9 and test 8.12's first half: a tombstone is a first-class, queryable
 * record for as long as it stands (DEL-2.1, D23).
 *
 * <p>It is checked rather than assumed because nothing in the platform derives
 * it, and the cheap mistake is one word in a predicate: a surface that filtered
 * {@code DELETED} out — for tidiness, or because "a deleted pair is not a pair"
 * — would make the one account of what became of a record invisible at the exact
 * moment somebody goes looking for it. The operator-console philosophy of §6.6
 * is that the pair <em>is</em> the record of the incident; a tombstone is that
 * sentence carried to its end.
 */
class TombstonesStayVisibleTest extends AbstractPairInspectionPostgresTest {

    private static final Instant NOON = Instant.parse("2026-09-14T12:00:00Z");

    private final EntityPairRepository pairs = new EntityPairRepository();
    private final PairLifecycle lifecycle =
            new PairLifecycle(Clock.fixed(NOON, ZoneOffset.UTC), DeferredOperations.unavailable());
    private final SyncIncidentRepository incidents = new SyncIncidentRepository();
    private final PairSearch search = new PairSearch(dsl(), incidents);

    @Test
    @DisplayName("DEL-2.1: a tombstone is still found by the identifier of either of its records")
    void aTombstoneIsStillFoundByIdentifier() {
        String external = "EXT-" + UUID.randomUUID();
        UUID pairId = tombstone("OWN-" + UUID.randomUUID(), external);

        PairSearchResult found = search.byIdentifier(external);

        assertThat(found.pairs()).extracting(PairMatch::pairId).contains(pairId);
        assertThat(found.pairs())
                .filteredOn(match -> match.pairId().equals(pairId))
                .singleElement()
                .satisfies(match -> assertThat(match.state())
                        .as("and it carries its state, which is the whole of what it has to say")
                        .isEqualTo(PairState.DELETED));
    }

    @Test
    @DisplayName("DEL-2.1: the card of a tombstone is assembled like any other pair's")
    void theCardOfATombstoneIsAssembledLikeAnyOthers() {
        UUID flowId = newFlow("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {}}}""");
        UUID pairId = newPair(flowId, "OWN-9", "EXT-9");
        canonize(pairId);
        lifecycle.transition(dsl(), pairId, PairState.SYNCED);
        lifecycle.markDeleted(dsl(), pairId);

        assertThat(new PairCards(dsl(), incidents).of(pairId))
                .hasValueSatisfying(card -> {
                    assertThat(card.state()).isEqualTo(PairState.DELETED);
                    assertThat(card.snapshot())
                            .as("what the pair last agreed is the only account of the record that"
                                    + " is left anywhere, and it is what the tombstone is for")
                            .isNotNull();
                });
    }

    @Test
    @DisplayName("OPS-13: the flow's own view counts its tombstones rather than losing them")
    void theFlowHealthViewCountsTombstones() {
        UUID flowId = newFlow("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {}}}""");
        tombstone(flowId, "OWN-7", "EXT-7");

        assertThat(dsl().resultQuery(
                        "select pairs_deleted from v_flow_health where flow_id = ?", flowId)
                .fetchOne(0, Integer.class))
                .isEqualTo(1);
    }

    private UUID tombstone(String own, String external) {
        return tombstone(newFlow(), own, external);
    }

    private UUID tombstone(UUID flowId, String own, String external) {
        UUID pairId = newPair(flowId, own, external);
        canonize(pairId);
        lifecycle.transition(dsl(), pairId, PairState.SYNCED);
        lifecycle.markDeleted(dsl(), pairId);
        assertThat(pairs.find(dsl(), pairId))
                .hasValueSatisfying(pair -> assertThat(pair.state()).isEqualTo(PairState.DELETED));
        return pairId;
    }
}
