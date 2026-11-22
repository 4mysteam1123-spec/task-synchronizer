package org.tasksyncronizer.core.pairinspection;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowadmin.FlowState;
import org.tasksyncronizer.core.flowadmin.FlowStateRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.IncidentDetail;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;
import org.tasksyncronizer.core.pair.PairState;

import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Поиск пары по системе и идентификатору для других сервисов (PUB-3 — PUB-6):
 * только на стороне, которую обслуживает названный коннектор, и с ответом, в
 * котором нет ничего, кроме потока, состояний и номеров записи в системах.
 */
class PublicPairLookupTest extends AbstractPairInspectionPostgresTest {

    private static final String SFERA = "sferaTasks";
    private static final String TFS = "msTfs";
    private static final Instant NOON = Instant.parse("2026-09-16T12:00:00Z");

    private final PublicPairLookup lookup = new PublicPairLookup(dsl());
    private final FlowStateRepository states = new FlowStateRepository();

    @Test
    @DisplayName("PUB-4.1: пара найдена — поток, его состояние, состояние пары и номера по системам")
    void aFoundPairCarriesItsFlowStatesAndTheRecordsIdentifiers() {
        String own = "SFERA-" + UUID.randomUUID();
        String external = "4211-" + UUID.randomUUID();
        UUID flowId = sferaToTfs();
        UUID pairId = newPair(flowId, own, external);
        canonize(pairId);
        setPairState(pairId, "SYNCED", null);
        states.transitionTo(dsl(), flowId, FlowState.ACTIVE);

        assertThat(lookup.find(SFERA, own)).singleElement().satisfies(match -> {
            assertThat(match.flowId()).isEqualTo(flowId);
            assertThat(match.flowState()).isEqualTo(FlowState.ACTIVE);
            assertThat(match.pairState()).isEqualTo(PairState.SYNCED);
            assertThat(match.stateEnteredAt()).isEqualTo(NOON);
            assertThat(match.ids()).containsExactly(
                    new SystemId(SFERA, own), new SystemId(TFS, external));
        });
    }

    @Test
    @DisplayName("PUB-3.1: номер, совпавший с номером другой системы, пару не находит")
    void aNumberOfTheOtherSystemDoesNotFindThePair() {
        String identifier = "42-" + UUID.randomUUID();
        newPair(sferaToTfs(), "SFERA-" + UUID.randomUUID(), identifier);

        assertThat(lookup.find(SFERA, identifier)).isEmpty();
        assertThat(lookup.find(TFS, identifier)).hasSize(1);
    }

    @Test
    @DisplayName("PUB-3.4: коннектор, которого не называет ни один поток, — пустой ответ")
    void aConnectorNoFlowUsesFindsNothing() {
        String identifier = "WI-" + UUID.randomUUID();
        newPair(sferaToTfs(), identifier, null);

        assertThat(lookup.find("jira", identifier)).isEmpty();
    }

    @Test
    @DisplayName("PUB-4.2: двойник ещё не создан — вторая система в ответе с пустым номером")
    void aPendingPairWithNoCounterpartKeepsTheOtherSystemWithAnEmptyIdentifier() {
        String own = "SFERA-" + UUID.randomUUID();
        newPair(sferaToTfs(), own, null);

        assertThat(lookup.find(SFERA, own)).singleElement().satisfies(match -> {
            assertThat(match.pairState()).isEqualTo(PairState.PENDING);
            assertThat(match.ids())
                    .as("пропавший элемент читался бы как «эта система в потоке не участвует»")
                    .containsExactly(new SystemId(SFERA, own), new SystemId(TFS, null));
        });
    }

    @Test
    @DisplayName("PUB-4.3: пара остановленного потока несёт STOPPED рядом со своим SYNCED")
    void aPairOfAStoppedFlowCarriesTheFlowsState() {
        String own = "SFERA-" + UUID.randomUUID();
        UUID pairId = newPair(sferaToTfs(), own, "TFS-" + UUID.randomUUID());
        setPairState(pairId, "SYNCED", null);

        assertThat(lookup.find(SFERA, own)).singleElement().satisfies(match -> {
            assertThat(match.pairState()).isEqualTo(PairState.SYNCED);
            assertThat(match.flowState()).isEqualTo(FlowState.STOPPED);
        });
    }

    @Test
    @DisplayName("PUB-4.4: запись спарена в двух потоках — два элемента по порядку потоков")
    void aRecordPairedInTwoFlowsGivesTwoElementsInFlowOrder() {
        String own = "SFERA-" + UUID.randomUUID();
        UUID first = sferaToTfs();
        UUID second = sferaToTfs();
        newPair(second, own, null);
        newPair(first, own, null);

        // Порядок uuid в Postgres — побайтовый беззнаковый, то есть порядок их
        // шестнадцатеричной записи; UUID.compareTo сравнивает знаковые long-и.
        UUID[] ordered = {first, second};
        Arrays.sort(ordered, java.util.Comparator.comparing(UUID::toString));
        assertThat(lookup.find(SFERA, own)).extracting(PublicPairMatch::flowId)
                .containsExactly(ordered);
    }

    @Test
    @DisplayName("PUB-4.5: ничего не найдено — пустой список")
    void nothingFoundIsAnEmptyList() {
        assertThat(lookup.find(SFERA, "NOTHING-" + UUID.randomUUID())).isEmpty();
    }

    @Test
    @DisplayName("PUB-4.6: один коннектор на обеих сторонах — одна пара, два номера под одним именем")
    void oneConnectorOnBothSidesGivesOneElementWithTwoIdentifiers() {
        String identifier = "T-" + UUID.randomUUID();
        String other = "T-" + UUID.randomUUID();
        UUID flowId = newFlow("""
                {"sides": {"A": {"connector": "sferaTasks", "own": true},
                           "B": {"connector": "sferaTasks"}},
                 "selections": {"task": {}}}""");
        newPair(flowId, other, identifier);

        assertThat(lookup.find(SFERA, identifier)).singleElement().satisfies(match ->
                assertThat(match.ids()).containsExactly(
                        new SystemId(SFERA, other), new SystemId(SFERA, identifier)));
    }

    @Test
    @DisplayName("PUB-4.6: номер на обеих сторонах такого потока — всё равно одна пара")
    void anIdentifierOnBothSidesOfSuchAFlowIsStillOnePair() {
        String identifier = "T-" + UUID.randomUUID();
        UUID flowId = newFlow("""
                {"sides": {"A": {"connector": "sferaTasks", "own": true},
                           "B": {"connector": "sferaTasks"}},
                 "selections": {"task": {}}}""");
        newPair(flowId, identifier, identifier);

        assertThat(lookup.find(SFERA, identifier)).hasSize(1);
    }

    @Test
    @DisplayName("PUB-5.1: DEFERRED отдаётся как есть, а не сведённым статусом")
    void aDeferredPairIsGivenAsItIs() {
        String own = "SFERA-" + UUID.randomUUID();
        UUID pairId = newPair(sferaToTfs(), own, null);
        setPairState(pairId, "DEFERRED", "PENDING");

        assertThat(lookup.find(SFERA, own)).singleElement()
                .satisfies(match -> assertThat(match.pairState()).isEqualTo(PairState.DEFERRED));
    }

    @Test
    @DisplayName("PUB-5.2: надгробие отдаётся со своим DELETED, пока строка существует")
    void aTombstoneIsGivenAsDeleted() {
        String external = "TFS-" + UUID.randomUUID();
        UUID pairId = newPair(sferaToTfs(), "SFERA-" + UUID.randomUUID(), external);
        setPairState(pairId, "DELETED", null);

        assertThat(lookup.find(TFS, external)).singleElement()
                .satisfies(match -> assertThat(match.pairState()).isEqualTo(PairState.DELETED));
    }

    @Test
    @DisplayName("PUB-6.1: пары нет, а инцидент по записи открыт — ответ пуст")
    void anOpenIncidentNamingTheRecordIsNotPartOfTheAnswer() {
        String identifier = "SFERA-" + UUID.randomUUID();
        UUID flowId = sferaToTfs();
        UUID pairId = newPair(flowId, "OTHER-" + UUID.randomUUID(), null);
        new SyncIncidentRepository().raise(dsl(), RaisedIncident.onPair(flowId, TASK, pairId,
                SideLabel.A, identifier, null, IncidentDetail.of(IncidentClassifier.MATCH_AMBIGUOUS,
                        Map.of("identifier", identifier))), NOON);

        assertThat(lookup.find(SFERA, identifier)).isEmpty();
    }

    @Test
    @DisplayName("PUB-3: идентификатор сравнивается после отбрасывания пробелов по краям")
    void theIdentifierIsStrippedBeforeComparing() {
        String own = "SFERA-" + UUID.randomUUID();
        newPair(sferaToTfs(), own, null);

        assertThat(lookup.find(SFERA, "  " + own + "\t")).hasSize(1);
    }

    private static UUID sferaToTfs() {
        return newFlow("""
                {"sides": {"A": {"connector": "sferaTasks", "own": true},
                           "B": {"connector": "msTfs"}},
                 "selections": {"task": {}}}""");
    }

    private static void setPairState(UUID pairId, String state, String deferredFrom) {
        dsl().execute("update entity_pair set state = ?, deferred_from = ?, state_entered_at = ?::timestamptz"
                + " where id = ?", state, deferredFrom, NOON.toString(),
                pairId);
    }
}
