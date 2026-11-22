package org.tasksyncronizer.core.pairinspection;

import com.fasterxml.jackson.databind.node.TextNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowadmin.FlowState;
import org.tasksyncronizer.core.flowadmin.FlowStateRepository;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.links.LinkAttachmentRepository;
import org.tasksyncronizer.core.links.LinkOrigin;
import org.tasksyncronizer.core.links.PendingLinks;
import org.tasksyncronizer.core.links.PendingOperations;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.IncidentDetail;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;
import org.tasksyncronizer.core.pair.DeferredOperation;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairState;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Карточка пары, собранная из хранимого — одним ответом и без единого
 * обращения к внешним системам (INSP-5 — INSP-7, INSP-11, INSP-12).
 */
class PairCardTest extends AbstractPairInspectionPostgresTest {

    private static final Instant NOON = Instant.parse("2026-09-07T12:00:00Z");

    private static final String DOCUMENT = """
            {"sides": {"A": {"connector": "sferaTasks", "own": true},
                       "B": {"connector": "msTfs"}},
             "selections": {"task": {}},
             "recordUrls": {"A": {"template": "https://sfera.example.com/tasks/{id}"},
                            "B": {"template": "https://tfs.example.com/wi/{id}"}}}""";

    private static final String NO_ADDRESSES = """
            {"sides": {"A": {"connector": "sferaTasks", "own": true},
                       "B": {"connector": "msTfs"}},
             "selections": {"task": {}}}""";

    private final SyncIncidentRepository incidents = new SyncIncidentRepository();
    private final PairCards cards = new PairCards(dsl(), incidents);

    @Test
    @DisplayName("INSP-5.1: карточка называет каждую незакрытую зависимость и с какого момента")
    void theCardCarriesEveryUnresolvedWaitWithItsMoment() {
        UUID flowId = newFlow(DOCUMENT);
        UUID pairId = newPair(flowId, "OWN-1", "WI-1");
        canonize(pairId, Map.of("title", TextNode.valueOf("веха")));
        PendingOperations operations = new PendingOperations();
        operations.record(dsl(), pairId, "link:B:WI-77", NOON);
        // И снятое ожидание — третий исход (LINK-26, V29), который перенос
        // изменения связи заводит штатно, а не в углу: показанное среди
        // действующих, оно читалось бы как «ещё подождёт».
        operations.record(dsl(), pairId, "link:B:WI-99", NOON);
        operations.withdrawLinkWaitsExcept(
                dsl(), pairId, SideLabel.B, List.of("WI-77"), NOON.plusSeconds(60));
        new EntityPairRepository().updateState(dsl(), pairId, PairState.PENDING,
                PairState.DEFERRED, PairState.PENDING, null, NOON);

        PairCard card = cards.of(pairId).orElseThrow();

        assertThat(card.state()).isEqualTo(PairState.DEFERRED);
        assertThat(card.waits()).extracting(DeferredOperation::dependency)
                .containsExactly("link:B:WI-77");
        assertThat(card.waits()).allSatisfy(wait ->
                assertThat(wait.recordedAt()).isEqualTo(NOON));
        assertThat(card.snapshot().fields()).containsKey("title");
        assertThat(card.snapshot().everCanonized()).isTrue();
    }

    @Test
    @DisplayName("INSP-5.2: карточка собирается целиком, когда внешняя система недоступна")
    void theStoredHalfIsAssembledWithoutTouchingAnyExternalSystem() {
        UUID flowId = newFlow(DOCUMENT);
        UUID pairId = newPair(flowId, "OWN-2", "WI-2");

        // Ни одного коннектора этому чтению не подаётся — не потому, что здесь
        // подставлен недоступный, а потому что аргумента для него нет вовсе:
        // именно это и есть INSP-5.2, а не поведение при отказе.
        PairCard card = cards.of(pairId).orElseThrow();

        assertThat(card.flowId()).isEqualTo(flowId);
        assertThat(card.sideA().externalId()).isEqualTo("OWN-2");
        assertThat(card.sideB().externalId()).isEqualTo("WI-2");
        assertThat(card.selection()).isEqualTo(TASK);
    }

    @Test
    @DisplayName("INSP-6.1: подавлена под старой версией, поток работает — будет переоценена")
    void aSuppressedPairUnderAnOlderVersionWillBeReevaluated() {
        UUID flowId = newFlow(DOCUMENT);
        UUID pairId = newPair(flowId, "OWN-3", null);
        new EntityPairRepository().updateState(dsl(), pairId, PairState.PENDING,
                PairState.SKIPPED, null, 1L, NOON);
        new FlowConfigRepository().save(dsl(), flowId, json(NO_ADDRESSES), 1L);
        new FlowStateRepository().transitionTo(dsl(), flowId, FlowState.ACTIVE);

        PairCard card = cards.of(pairId).orElseThrow();

        assertThat(card.skipReevaluation()).isNotNull();
        assertThat(card.skipReevaluation().suppressedUnder()).isEqualTo(1L);
        assertThat(card.skipReevaluation().runningUnder()).isEqualTo(2L);
        assertThat(card.skipReevaluation().willBeReevaluated()).isTrue();
        assertThat(card.skipReevaluation().waitsForTheFlowToStart()).isFalse();
    }

    @Test
    @DisplayName("INSP-6.2: у остановленного потока тактов нет — переоценки не будет")
    void aStoppedFlowReevaluatesNothingUntilItIsStarted() {
        UUID flowId = newFlow(DOCUMENT);
        UUID pairId = newPair(flowId, "OWN-4", null);
        new EntityPairRepository().updateState(dsl(), pairId, PairState.PENDING,
                PairState.SKIPPED, null, 1L, NOON);
        new FlowConfigRepository().save(dsl(), flowId, json(NO_ADDRESSES), 1L);

        PairCard card = cards.of(pairId).orElseThrow();

        assertThat(card.flowIsRunning()).isFalse();
        assertThat(card.skipReevaluation().willBeReevaluated()).isFalse();
        assertThat(card.skipReevaluation().waitsForTheFlowToStart()).isTrue();
    }

    @Test
    @DisplayName("INSP-16.1: долг стоит, поток запущен — сторона и момент, ближайшие такты перечитают")
    void anOwedRereadIsNamedWithItsSideAndMoment() {
        UUID flowId = newFlow(DOCUMENT);
        UUID pairId = newPair(flowId, "OWN-10", "WI-10");
        new EntityPairRepository().updateState(dsl(), pairId, PairState.PENDING,
                PairState.SYNCED, null, null, NOON);
        new EntityPairRepository().recordRereadOwed(dsl(), flowId, java.util.List.of(pairId),
                org.tasksyncronizer.core.flowconfig.SideLabel.B, NOON.plusSeconds(240));
        new FlowStateRepository().transitionTo(dsl(), flowId, FlowState.ACTIVE);

        PairCard card = cards.of(pairId).orElseThrow();

        assertThat(card.rereadsOwed()).singleElement().satisfies(owed -> {
            assertThat(owed.side()).isEqualTo(org.tasksyncronizer.core.flowconfig.SideLabel.B);
            assertThat(owed.since()).isEqualTo(NOON.plusSeconds(240));
            assertThat(owed.willBeReread()).isTrue();
            assertThat(owed.waitsForTheFlowToStart()).isFalse();
        });
    }

    @Test
    @DisplayName("INSP-16.2: у остановленного потока тактов нет — перечитывания не будет")
    void aStoppedFlowRereadsNothingUntilItIsStarted() {
        UUID flowId = newFlow(DOCUMENT);
        UUID pairId = newPair(flowId, "OWN-11", "WI-11");
        new EntityPairRepository().updateState(dsl(), pairId, PairState.PENDING,
                PairState.SYNCED, null, null, NOON);
        new EntityPairRepository().recordRereadOwed(dsl(), flowId, java.util.List.of(pairId),
                org.tasksyncronizer.core.flowconfig.SideLabel.A, NOON);

        PairCard card = cards.of(pairId).orElseThrow();

        assertThat(card.rereadsOwed()).singleElement().satisfies(owed -> {
            assertThat(owed.willBeReread()).isFalse();
            assertThat(owed.waitsForTheFlowToStart()).isTrue();
        });
    }

    @Test
    @DisplayName("INSP-16: пара без долга о перечитывании молчит — колонка хранит ответ, а не догадку")
    void aPairThatOwesNothingSaysNothing() {
        UUID flowId = newFlow(DOCUMENT);
        UUID pairId = newPair(flowId, "OWN-12", "WI-12");

        assertThat(cards.of(pairId).orElseThrow().rereadsOwed()).isEmpty();
    }

    @Test
    @DisplayName("INSP-7.1: PENDING предъявляется двумя прочтениями сразу")
    void pendingIsPresentedAsBothReadingsAtOnce() {
        UUID flowId = newFlow(DOCUMENT);
        UUID pairId = newPair(flowId, "OWN-5", null);

        PairCard card = cards.of(pairId).orElseThrow();

        assertThat(card.state()).isEqualTo(PairState.PENDING);
        assertThat(card.pendingReadings()).containsExactlyInAnyOrder(
                PendingReading.CREATION_INTERRUPTED_BEFORE_THE_COUNTERPART_WAS_CONFIRMED,
                PendingReading.PAIR_SEEDED_IN_ADVANCE);
    }

    @Test
    @DisplayName("Пара не в PENDING прочтений не предъявляет")
    void aPairOutsidePendingCarriesNoReadings() {
        UUID flowId = newFlow(DOCUMENT);
        UUID pairId = newPair(flowId, "OWN-6", "WI-6");
        new EntityPairRepository().updateState(dsl(), pairId, PairState.PENDING,
                PairState.SYNCED, null, null, NOON);

        assertThat(cards.of(pairId).orElseThrow().pendingReadings()).isEmpty();
        assertThat(cards.of(pairId).orElseThrow().skipReevaluation()).isNull();
    }

    @Test
    @DisplayName("INSP-11.1: адрес из текущего документа; замороженный — только когда отличается")
    void addressesComeFromTheCurrentDocumentAndTheIncidentsOnlyWhenItDiffers() {
        UUID flowId = newFlow(DOCUMENT);
        UUID pairId = newPair(flowId, "OWN-7", "WI-7");
        incidents.raise(dsl(), RaisedIncident.onPair(flowId, TASK, pairId, SideLabel.A,
                        "OWN-7", "WI-7", IncidentDetail.of(IncidentClassifier.FIELD_MISSING,
                                Map.of("nativeField", "title")))
                .at("https://sfera.example.com/OLD/OWN-7", "https://tfs.example.com/wi/WI-7"), NOON);

        PairCard card = cards.of(pairId).orElseThrow();

        assertThat(card.addressesDeclared()).isTrue();
        assertThat(card.sideA().url()).isEqualTo("https://sfera.example.com/tasks/OWN-7");
        assertThat(card.sideA().urlAtIncident()).isEqualTo("https://sfera.example.com/OLD/OWN-7");
        assertThat(card.sideB().url()).isEqualTo("https://tfs.example.com/wi/WI-7");
        assertThat(card.sideB().urlAtIncident())
                .as("совпавший адрес не показывается вторым: две одинаковые ссылки на одном"
                        + " экране — это вопрос без ответа")
                .isNull();
    }

    @Test
    @DisplayName("INSP-11.2: секция адресов не объявлена — сказано, а не пустое место")
    void anUndeclaredAddressSectionIsSaidInWords() {
        UUID flowId = newFlow(NO_ADDRESSES);
        UUID pairId = newPair(flowId, "OWN-8", "WI-8");

        PairCard card = cards.of(pairId).orElseThrow();

        assertThat(card.addressesDeclared()).isFalse();
        assertThat(card.sideA().url()).isNull();
        assertThat(card.sideB().url()).isNull();
    }

    @Test
    @DisplayName("INSP-12.1: открытые инциденты целиком, закрытые — числом")
    void openIncidentsWholeAndClosedAsACount() {
        UUID flowId = newFlow(DOCUMENT);
        UUID pairId = newPair(flowId, "OWN-9", null);
        incidents.raise(dsl(), RaisedIncident.onPair(flowId, TASK, pairId, SideLabel.A, "OWN-9",
                null, IncidentDetail.of(IncidentClassifier.USER_NOT_MAPPED,
                        Map.of("identifier", "ivan"))), NOON);
        incidents.closeFor(dsl(), flowId, List.of(pairId), NOON.plusSeconds(1), NOON);
        incidents.raise(dsl(), RaisedIncident.onPair(flowId, TASK, pairId, SideLabel.A, "OWN-9",
                null, IncidentDetail.of(IncidentClassifier.VALUE_NOT_MAPPED,
                        Map.of("value", "Веха"))), NOON);

        PairCard card = cards.of(pairId).orElseThrow();

        assertThat(card.openIncidents()).extracting(incident -> incident.classifier())
                .containsExactly(IncidentClassifier.VALUE_NOT_MAPPED);
        assertThat(card.closedIncidents()).isEqualTo(1);
        assertThat(cards.closedIncidentsOf(pairId)).extracting(incident -> incident.classifier())
                .containsExactly(IncidentClassifier.USER_NOT_MAPPED);
    }

    @Test
    @DisplayName("INSP-5: связи пары и то, что паре причитается, — раздельно и разными словами")
    void thePairsLinksAndWhatItIsOwedAreShownApart() {
        UUID flowId = newFlow(DOCUMENT);
        UUID pairId = newPair(flowId, "OWN-10", "WI-10");
        new LinkAttachmentRepository().record(dsl(), new PendingLinks(pairId, flowId, TASK,
                SideLabel.A, Map.of("parent", List.of("OWN-77"))), LinkOrigin.LOAD);

        PairCard card = cards.of(pairId).orElseThrow();

        assertThat(card.links()).singleElement().satisfies(owed -> {
            assertThat(owed.sourceSide()).isEqualTo(SideLabel.A);
            assertThat(owed.origin()).isEqualTo(LinkOrigin.LOAD);
            assertThat(owed.owed()).containsEntry("parent", List.of("OWN-77"));
        });
        assertThat(card.snapshot().links().written())
                .as("INSP-5.3: a pair whose links have never been written must not be shown as one"
                        + " that holds none — the same mistake the empty version columns were"
                        + " refused for")
                .isFalse();
    }

    @Test
    @DisplayName("Пары нет — карточки нет, и это не пустая карточка")
    void anUnknownPairIsAbsentRatherThanEmpty() {
        assertThat(cards.of(UUID.randomUUID())).isEqualTo(Optional.empty());
    }
}
