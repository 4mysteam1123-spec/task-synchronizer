package org.tasksyncronizer.api.pairinspection;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.tasksyncronizer.api.ApiErrors;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.flowadmin.FlowState;
import org.tasksyncronizer.core.flowadmin.FlowStateRepository;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.IncidentDetail;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;
import org.tasksyncronizer.core.orchestration.FlowRepository;
import org.tasksyncronizer.core.pair.EntityPairIdentity;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairState;
import org.tasksyncronizer.core.pairinspection.LiveRecordReads;
import org.tasksyncronizer.core.pairinspection.PairCards;
import org.tasksyncronizer.core.pairinspection.PairSearch;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * Что исследование пары отдаёт по HTTP (INSP-1 — INSP-13) — над настоящей
 * службой и настоящей перенесённой схемой, той же формы, что и
 * {@code ConsoleControllerTest}, и по той же причине: проверяется то, что
 * получит браузер, а не то, что произвёл бы {@code ObjectMapper} с настройками
 * на выбор.
 */
class PairInspectionControllerTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String PAIRS = "/api/console/pairs";
    private static final String TASK = "task";
    private static final Instant NOON = Instant.parse("2026-09-07T12:00:00Z");

    private static final String DOCUMENT = """
            {"sides": {"A": {"connector": "sferaTasks", "own": true},
                       "B": {"connector": "msTfs"}},
             "selections": {"task": {}},
             "recordUrls": {"A": {"template": "https://sfera.example.com/tasks/{id}"}}}""";

    private DSLContext dsl;
    private SyncIncidentRepository incidents;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        incidents = new SyncIncidentRepository();
        Connector own = InMemoryConnector.builder().build().seedAll(List.of(
                new ExternalEntity("OWN-1", NOON, false, json("{\"name\": \"веха\"}"))));
        mvc = MockMvcBuilders.standaloneSetup(new PairInspectionController(
                        new PairSearch(dsl, incidents),
                        new PairCards(dsl, incidents),
                        new LiveRecordReads(dsl, Connectors.of(Map.of("sferaTasks", own)))))
                .setControllerAdvice(new ApiErrors())
                .build();
    }

    @Test
    @DisplayName("INSP-1/INSP-2: поиск по идентификатору отвечает парами, числом и охватом")
    void theSearchAnswersPairsItsTotalAndWhereItLooked() throws Exception {
        String identifier = "WI-" + UUID.randomUUID();
        UUID flowId = newFlow();
        UUID pairId = newPair(flowId, identifier);

        JsonNode body = body(mvc.perform(get(PAIRS).param("identifier", identifier)));

        assertThat(body.path("total").asInt()).isEqualTo(1);
        assertThat(body.path("pairs").get(0).path("pairId").asText()).isEqualTo(pairId.toString());
        assertThat(body.path("pairs").get(0).path("matchedSides").get(0).asText()).isEqualTo("A");
        assertThat(body.path("searchedIn").toString()).contains("PAIRS_OF_EVERY_FLOW")
                .contains("OPEN_INCIDENTS");
        assertThat(body.path("limitations").toString())
                .contains("FLOW_LEVEL_INCIDENTS_CARRY_NO_IDENTIFIER");
        assertThat(body.path("readAt").isNull()).isFalse();
    }

    @Test
    @DisplayName("INSP-4.1: открытый инцидент по идентификатору отдаётся вместе с деталью")
    void anOpenIncidentComesBackWithItsCause() throws Exception {
        String identifier = "WI-" + UUID.randomUUID();
        UUID flowId = newFlow();
        UUID pairId = newPair(flowId, "OTHER-1");
        incidents.raise(dsl, RaisedIncident.onPair(flowId, TASK, pairId, SideLabel.A, identifier,
                null, IncidentDetail.of(IncidentClassifier.MATCH_AMBIGUOUS,
                        Map.of("identifier", identifier))), NOON);

        JsonNode body = body(mvc.perform(get(PAIRS).param("identifier", identifier)));

        assertThat(body.path("incidents").get(0).path("classifier").asText())
                .isEqualTo("MATCH_AMBIGUOUS");
        assertThat(body.path("incidents").get(0).path("detail").toString())
                .as("деталь причины сериализуется, а не превращается в пустой объект")
                .contains(identifier);
    }

    @Test
    @DisplayName("UI-15/INSP-5: карточка адресуется идентификатором пары и приходит одним ответом")
    void theCardIsAddressedByPairIdAndArrivesWhole() throws Exception {
        UUID flowId = newConfiguredFlow();
        UUID pairId = newPair(flowId, "OWN-1");

        JsonNode body = body(mvc.perform(get(PAIRS + "/" + pairId)));

        assertThat(body.path("state").asText()).isEqualTo("PENDING");
        assertThat(body.path("sideA").path("url").asText())
                .isEqualTo("https://sfera.example.com/tasks/OWN-1");
        assertThat(body.path("pendingReadings").toString()).contains("PAIR_SEEDED_IN_ADVANCE");
        assertThat(body.path("addressesDeclared").asBoolean()).isTrue();
        assertThat(body.path("readAt").isNull()).isFalse();
    }

    @Test
    @DisplayName("Пары нет — 404 с названной причиной, а не пустая карточка")
    void anUnknownPairIsFourOhFour() throws Exception {
        MvcResult result = mvc.perform(get(PAIRS + "/" + UUID.randomUUID())).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(404);
        assertThat(MAPPER.readTree(result.getResponse().getContentAsString()).path("reason").asText())
                .isEqualTo("UNKNOWN_PAIR");
    }

    @Test
    @DisplayName("INSP-8: живое чтение называет исход каждой стороны своим кодом")
    void theLiveReadNamesEachSidesOutcomeByCode() throws Exception {
        UUID flowId = newConfiguredFlow();
        UUID pairId = newPair(flowId, "OWN-1");

        JsonNode body = body(mvc.perform(get(PAIRS + "/" + pairId + "/live")));

        assertThat(body.path("sideA").path("outcome").asText()).isEqualTo("ANSWERED");
        assertThat(body.path("sideA").path("payload").path("name").asText()).isEqualTo("веха");
        assertThat(body.path("sideB").path("outcome").asText())
                .as("двойника нет — это не отказ системы и не пустой ответ (INSP-8.2)")
                .isEqualTo("COUNTERPART_NOT_CREATED");
        assertThat(body.path("readAt").isNull())
                .as("у живой половины своя отметка времени (INSP-10)")
                .isFalse();
    }

    @Test
    @DisplayName("OCC-5.3: живое чтение несёт блок сравнения, и не ответившая сторона названа в нём")
    void theLiveReadCarriesTheComparisonBlock() throws Exception {
        UUID flowId = newConfiguredFlow();
        UUID pairId = newPair(flowId, "OWN-1");
        MockMvc comparing = MockMvcBuilders.standaloneSetup(new PairInspectionController(
                        new PairSearch(dsl, incidents), new PairCards(dsl, incidents),
                        new LiveRecordReads(dsl, Connectors.of(Map.of("sferaTasks",
                                InMemoryConnector.builder().build().seedAll(List.of(new ExternalEntity(
                                        "OWN-1", NOON, false, json("{\"name\": \"веха\"}")))))),
                                java.time.Clock.systemUTC(),
                                new org.tasksyncronizer.core.conflictconsole.PairComparisons(dsl,
                                        new org.tasksyncronizer.core.links.LinkResolver(
                                                new EntityPairRepository()),
                                        org.tasksyncronizer.core.conflictconsole.ComparisonRegistries.empty(),
                                        org.tasksyncronizer.core.mapping.CrossFlowValueSource.noSubscriptions()))))
                .setControllerAdvice(new ApiErrors())
                .build();

        JsonNode comparison = body(comparing.perform(get(PAIRS + "/" + pairId + "/live")))
                .path("comparison");

        assertThat(comparison.path("status").asText()).isEqualTo("NOT_COMPARED");
        assertThat(comparison.path("reason").asText()).isEqualTo("SIDE_NOT_READ");
        assertThat(comparison.path("unanswered").path("B").asText())
                .as("сравнение с отсутствующей стороной не выдаётся за расхождение")
                .isEqualTo("COUNTERPART_NOT_CREATED");
    }

    @Test
    @DisplayName("INSP-12.1: закрытые инциденты пары раскрываются отдельным запросом")
    void closedIncidentsExpandOnDemand() throws Exception {
        UUID flowId = newConfiguredFlow();
        UUID pairId = newPair(flowId, "OWN-1");
        incidents.raise(dsl, RaisedIncident.onPair(flowId, TASK, pairId, SideLabel.A, "OWN-1",
                null, IncidentDetail.of(IncidentClassifier.FIELD_MISSING,
                        Map.of("nativeField", "title"))), NOON);
        incidents.closeFor(dsl, flowId, List.of(pairId), NOON.plusSeconds(1), NOON);

        assertThat(body(mvc.perform(get(PAIRS + "/" + pairId))).path("closedIncidents").asInt())
                .isEqualTo(1);
        assertThat(body(mvc.perform(get(PAIRS + "/" + pairId + "/incidents/closed")))
                .get(0).path("classifier").asText()).isEqualTo("FIELD_MISSING");
    }

    @Test
    @DisplayName("INSP-6.1: «будет переоценена» доезжает до браузера, а не остаётся в процессе")
    void theReevaluationVerdictCrossesTheSerializationSeam() throws Exception {
        UUID flowId = newConfiguredFlow();
        UUID pairId = suppressedUnderTheOlderVersion(flowId);
        new FlowStateRepository().transitionTo(dsl, flowId, FlowState.ACTIVE);

        JsonNode skip = body(mvc.perform(get(PAIRS + "/" + pairId))).path("skipReevaluation");

        assertThat(skip.path("suppressedUnder").asLong()).isEqualTo(1L);
        assertThat(skip.path("runningUnder").asLong()).isEqualTo(2L);
        assertThat(skip.path("willBeReevaluated").asBoolean())
                .as("производное у record'а не выкладывается само: неприехавшее читается"
                        + " оболочкой как «правило не менялось» — обратное посчитанному, и молча")
                .isTrue();
        assertThat(skip.path("waitsForTheFlowToStart").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("INSP-6.2: «у остановленного потока тактов нет» доезжает до браузера")
    void theStoppedFlowHalfCrossesItToo() throws Exception {
        UUID flowId = newConfiguredFlow();
        UUID pairId = suppressedUnderTheOlderVersion(flowId);

        JsonNode skip = body(mvc.perform(get(PAIRS + "/" + pairId))).path("skipReevaluation");

        assertThat(skip.path("waitsForTheFlowToStart").asBoolean())
                .as("без этой половины оператор ждёт переоценки, которой не будет ни через"
                        + " такт, ни когда-либо: тактов у остановленного потока нет")
                .isTrue();
        assertThat(skip.path("willBeReevaluated").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("INSP-2: пустой идентификатор не называет за собой охвата — искать было нечего")
    void anEmptyIdentifierClaimsNoScope() throws Exception {
        JsonNode body = body(mvc.perform(get(PAIRS).param("identifier", "   ")));

        assertThat(body.path("total").asInt()).isZero();
        assertThat(body.path("searchedIn").isArray()).isTrue();
        assertThat(body.path("searchedIn").size()).isZero();
        assertThat(body.path("limitations").size()).isZero();
    }

    @Test
    @DisplayName("INSP-13.1: в контракте поверхности нет ни одного действия над парой")
    void theSurfaceOffersNoActionOverAPair() {
        List<String> mutating = java.util.Arrays.stream(
                        PairInspectionController.class.getDeclaredMethods())
                .filter(method -> method.isAnnotationPresent(
                                org.springframework.web.bind.annotation.PostMapping.class)
                        || method.isAnnotationPresent(
                                org.springframework.web.bind.annotation.PutMapping.class)
                        || method.isAnnotationPresent(
                                org.springframework.web.bind.annotation.PatchMapping.class)
                        || method.isAnnotationPresent(
                                org.springframework.web.bind.annotation.DeleteMapping.class))
                .map(java.lang.reflect.Method::getName)
                .toList();

        assertThat(mutating)
                .as("экран, показывающий пару целиком, — самое соблазнительное место для кнопки"
                        + " «разорвать», и потому самое важное, где её не должно быть (F13)")
                .isEmpty();
    }

    private UUID newFlow() {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl).create(flowId);
        return flowId;
    }

    private UUID newConfiguredFlow() {
        UUID flowId = newFlow();
        new FlowConfigRepository().save(dsl, flowId, json(DOCUMENT), 0L);
        return flowId;
    }

    /** Пара, подавленная под версией 1, когда поток работает под версией 2. */
    private UUID suppressedUnderTheOlderVersion(UUID flowId) {
        UUID pairId = newPair(flowId, "OWN-1");
        new EntityPairRepository().updateState(dsl, pairId, PairState.PENDING,
                PairState.SKIPPED, null, 1L, NOON);
        new FlowConfigRepository().save(dsl, flowId, json(DOCUMENT), 1L);
        return pairId;
    }

    private UUID newPair(UUID flowId, String externalId) {
        return new EntityPairRepository()
                .createPending(dsl, new EntityPairIdentity(flowId, TASK, externalId, null),
                        Instant.now())
                .id();
    }

    private static JsonNode body(org.springframework.test.web.servlet.ResultActions performed)
            throws Exception {
        MvcResult result = performed.andReturn();
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        return MAPPER.readTree(result.getResponse().getContentAsString());
    }

    private static JsonNode json(String document) {
        try {
            return MAPPER.readTree(document);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
