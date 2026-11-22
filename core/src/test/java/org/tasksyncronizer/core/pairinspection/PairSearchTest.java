package org.tasksyncronizer.core.pairinspection;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.IncidentDetail;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Поиск пары по идентификатору записи — по всему развёртыванию, а не в пределах
 * названного потока (INSP-1 — INSP-4).
 */
class PairSearchTest extends AbstractPairInspectionPostgresTest {

    private static final Instant NOON = Instant.parse("2026-09-07T12:00:00Z");

    private final SyncIncidentRepository incidents = new SyncIncidentRepository();
    private final PairSearch search = new PairSearch(dsl(), incidents);

    @Test
    @DisplayName("INSP-1.1: идентификатор находит пары всех потоков, поток называть не надо")
    void findsPairsOfEveryFlowWithoutBeingToldWhichFlow() {
        String identifier = "WI-" + UUID.randomUUID();
        UUID first = newFlow();
        UUID second = newFlow();
        UUID here = newPair(first, identifier, null);
        UUID there = newPair(second, identifier, null);

        PairSearchResult result = search.byIdentifier(identifier);

        assertThat(result.pairs()).extracting(PairMatch::pairId)
                .containsExactlyInAnyOrder(here, there);
        assertThat(result.pairs()).extracting(PairMatch::flowId)
                .containsExactlyInAnyOrder(first, second);
    }

    @Test
    @DisplayName("INSP-2.1: несколько попаданий — обычный ответ, а не неоднозначность")
    void severalHitsAreAnOrdinaryAnswerAndNameTheirTotal() {
        String identifier = "WI-" + UUID.randomUUID();
        UUID first = newFlow();
        UUID second = newFlow();
        newPair(first, identifier, null);
        newPair(second, null, identifier);

        PairSearchResult result = search.byIdentifier(identifier);

        assertThat(result.total()).isEqualTo(2);
        assertThat(result.pairs()).hasSize(2);
        assertThat(result.pairs()).extracting(PairMatch::selection).containsOnly(TASK);
        assertThat(result.toString())
                .as("MATCH_AMBIGUOUS — это отказ внутри одного потока; перевести обычный"
                        + " результат в инцидентную лексику значит приучить оператора"
                        + " пролистывать раздел, где однажды окажется настоящий")
                .doesNotContain("AMBIGUOUS");
    }

    @Test
    @DisplayName("INSP-2.2: идентификатор совпал с обеих сторон одной пары — одна строка")
    void onePairMatchedOnBothSidesIsOneRowNamingBoth() {
        String identifier = "42-" + UUID.randomUUID();
        UUID flowId = newFlow();
        UUID pairId = newPair(flowId, identifier, identifier);

        PairSearchResult result = search.byIdentifier(identifier);

        assertThat(result.pairs()).singleElement()
                .satisfies(match -> {
                    assertThat(match.pairId()).isEqualTo(pairId);
                    assertThat(match.matchedSides()).containsExactly(SideLabel.A, SideLabel.B);
                });
    }

    @Test
    @DisplayName("INSP-2: порядок предсказуемый — поток, затем сторона")
    void theOrderIsFlowThenSide() {
        String identifier = "WI-" + UUID.randomUUID();
        UUID flowId = newFlow();
        UUID onB = newPair(flowId, null, identifier);
        UUID onA = newPair(flowId, identifier, null);

        PairSearchResult result = search.byIdentifier(identifier);

        assertThat(result.pairs()).extracting(PairMatch::pairId).containsExactly(onA, onB);
    }

    @Test
    @DisplayName("INSP-4.1: пары нет, а открытый инцидент есть")
    void anOpenIncidentIsFoundWhenNoPairIs() {
        String identifier = "WI-" + UUID.randomUUID();
        UUID flowId = newFlow();
        UUID pairId = newPair(flowId, "OTHER-1", null);
        incidents.raise(dsl(), RaisedIncident.onPair(flowId, TASK, pairId, SideLabel.A,
                identifier, null, IncidentDetail.of(IncidentClassifier.MATCH_AMBIGUOUS,
                        Map.of("identifier", identifier))), NOON);

        PairSearchResult result = search.byIdentifier(identifier);

        assertThat(result.pairs()).isEmpty();
        assertThat(result.incidents()).singleElement()
                .satisfies(incident -> assertThat(incident.classifier())
                        .isEqualTo(IncidentClassifier.MATCH_AMBIGUOUS));
    }

    @Test
    @DisplayName("INSP-4.2: инцидент уровня потока по идентификатору не находится, и это сказано")
    void aFlowLevelIncidentIsNotFoundByIdentifierAndTheLimitationIsNamed() {
        String identifier = "WI-" + UUID.randomUUID();
        UUID flowId = newFlow();
        incidents.raise(dsl(), RaisedIncident.onFlow(flowId, IncidentDetail.of(
                IncidentClassifier.PERMISSION_DENIED, Map.of("statusCode", "403"))), NOON);

        PairSearchResult result = search.byIdentifier(identifier);

        assertThat(result.incidents()).isEmpty();
        assertThat(result.limitations())
                .contains(SearchLimitation.FLOW_LEVEL_INCIDENTS_CARRY_NO_IDENTIFIER);
    }

    @Test
    @DisplayName("INSP-3.1: ничего не найдено — ответ называет, где искали")
    void nothingFoundStillNamesWhereItLooked() {
        PairSearchResult result = search.byIdentifier("NOTHING-" + UUID.randomUUID());

        assertThat(result.pairs()).isEmpty();
        assertThat(result.incidents()).isEmpty();
        assertThat(result.searchedIn()).containsExactlyInAnyOrderElementsOf(
                List.of(SearchedIn.PAIRS_OF_EVERY_FLOW, SearchedIn.OPEN_INCIDENTS,
                        // INSP-17: and the numbers records had before a restore
                        SearchedIn.FORMER_NUMBERS));
    }

    @Test
    @DisplayName("INSP-4: закрытые инциденты в поиск не входят")
    void closedIncidentsAreOutOfTheSearch() {
        String identifier = "WI-" + UUID.randomUUID();
        UUID flowId = newFlow();
        UUID pairId = newPair(flowId, "OTHER-2", null);
        incidents.raise(dsl(), RaisedIncident.onPair(flowId, TASK, pairId, SideLabel.A,
                identifier, null, IncidentDetail.of(IncidentClassifier.FIELD_MISSING,
                        Map.of("nativeField", "title"))), NOON);
        incidents.closeFor(dsl(), flowId, List.of(pairId), NOON.plusSeconds(1), NOON);

        PairSearchResult result = search.byIdentifier(identifier);

        assertThat(result.incidents()).isEmpty();
        assertThat(result.limitations()).contains(SearchLimitation.CLOSED_INCIDENTS_ARE_NOT_SEARCHED);
    }

    @Test
    @DisplayName("Пустой идентификатор ничего не ищет и охвата за собой не называет")
    void anEmptyIdentifierSearchesNothingAndClaimsNoScope() {
        PairSearchResult result = search.byIdentifier("   ");

        assertThat(result.pairs()).isEmpty();
        assertThat(result.incidents()).isEmpty();
        assertThat(result.searchedIn())
                .as("названный охват при несделанном чтении — то самое утверждение обо всём"
                        + " развёртывании, ради честности которого INSP-2 и требует называть,"
                        + " где искали")
                .isEmpty();
        assertThat(result.limitations())
                .as("«чего этот путь не находит» — свойство сделанного поиска, а поиска не было")
                .isEmpty();
    }
}
