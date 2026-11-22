package org.tasksyncronizer.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.tasksyncronizer.core.flowadmin.FlowStateRepository;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.operatorconsole.ConsoleService;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.IncidentDetail;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
import org.tasksyncronizer.core.operatorconsole.ResolutionRepository;
import org.tasksyncronizer.core.operatorconsole.StoredOperatorJournal;
import org.tasksyncronizer.core.operatorconsole.SyncIncident;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;
import org.tasksyncronizer.core.orchestration.FlowRepository;
import org.tasksyncronizer.core.pair.EntityPairIdentity;
import org.tasksyncronizer.core.pair.EntityPairRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Что консоль отдаёт по HTTP (OPS-1, OPS-17) — над настоящей службой и
 * настоящей перенесённой схемой, той же формы, что и {@link
 * FlowAdminControllerTest}.
 *
 * <p><b>Заведён потому, что HTTP-слой консоли не был покрыт ничем.</b> Главная
 * его точка отдавала 500 на любом потоке, у которого есть хоть один инцидент:
 * {@code IncidentDetail} — не record, поля приватные, аксессоры без префикса
 * {@code get}, и Jackson не находил в нём ни одного свойства
 * ({@code FAIL_ON_EMPTY_BEANS} включён и в Spring Boot, и здесь). Ни один тест
 * ядра сериализацию не проходил, а фикстура оболочки писала тело руками — то
 * есть проверяла форму, которую настоящий сериализатор не производил.
 *
 * <p>Поэтому здесь именно {@code MockMvc} с конвертером по умолчанию, а не
 * вызов {@code ObjectMapper} с настройками на выбор: проверяется то, что
 * получит браузер.
 */
class ConsoleControllerTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String CONSOLE = "/api/console";
    private static final String TASK = "task";

    private DSLContext dsl;
    private SyncIncidentRepository incidents;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        incidents = new SyncIncidentRepository();
        ConsoleService console = new ConsoleService(
                dsl,
                incidents,
                new ResolutionRepository(),
                new StoredOperatorJournal(Clock.systemUTC()),
                new FlowStateRepository(),
                "operator",
                Clock.systemUTC());
        mvc = MockMvcBuilders.standaloneSetup(new ConsoleController(console))
                .setControllerAdvice(new ApiErrors())
                .build();
    }

    @Test
    @DisplayName("OPS-2: открытые инциденты отдаются целиком, вместе с деталью причины")
    void openIncidentsAreAnswered() throws Exception {
        UUID flowId = newFlow();
        UUID pairId = newPair(flowId, "OWN-1");
        incidents.raise(dsl, RaisedIncident.onPair(
                        flowId, TASK, pairId, SideLabel.A, "OWN-1", null,
                        IncidentDetail.of(IncidentClassifier.FIELD_MISSING,
                                Map.of("nativeField", "System.Titl", "canonField", "title"))),
                Instant.parse("2026-09-05T12:00:00Z"));

        MvcResult answered = mvc.perform(get(CONSOLE + "/flows/" + flowId + "/incidents")).andReturn();

        assertThat(answered.getResponse().getStatus())
                .as("деталь причины сериализуема, иначе главная точка консоли — 500")
                .isEqualTo(200);
        JsonNode incident = json(answered).get(0);
        assertThat(incident.get("classifier").asText()).isEqualTo("FIELD_MISSING");
        JsonNode detail = incident.get("detail");
        assertThat(detail.get("fields").get("nativeField").asText()).isEqualTo("System.Titl");
        assertThat(detail.get("fields").get("canonField").asText()).isEqualTo("title");
        assertThat(detail.get("fingerprint").asText()).isNotBlank();
    }

    @Test
    @DisplayName("Инцидент уровня потока читается той же точкой и несёт уровень в отсутствии пары")
    void aFlowLevelIncidentIsAnsweredToo() throws Exception {
        UUID flowId = newFlow();
        incidents.raise(dsl, RaisedIncident.onFlow(flowId, IncidentDetail.of(
                        IncidentClassifier.PERMISSION_DENIED, Map.of("statusCode", "403"))),
                Instant.parse("2026-09-05T12:00:00Z"));

        MvcResult answered = mvc.perform(get(CONSOLE + "/flows/" + flowId + "/incidents")).andReturn();

        assertThat(answered.getResponse().getStatus()).isEqualTo(200);
        JsonNode incident = json(answered).get(0);
        assertThat(incident.get("pairId").isNull()).isTrue();
        assertThat(incident.get("detail").get("fields").get("statusCode").asText()).isEqualTo("403");
    }

    @Test
    @DisplayName("Решение по несуществующему инциденту — 404, а не 500")
    void aDecisionOnAnUnknownIncidentIsNotFound() throws Exception {
        MvcResult refused = mvc.perform(post(CONSOLE + "/incidents/" + UUID.randomUUID() + "/decisions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"RETRY_CAUSE\"}"))
                .andReturn();

        assertThat(refused.getResponse().getStatus()).isEqualTo(404);
        assertThat(json(refused).get("reason").asText()).isEqualTo("UNKNOWN_INCIDENT");
    }

    @Test
    @DisplayName("Форма решения, которой нет в закрытом множестве, — 400, а не 500")
    void anUnknownResolutionActionIsABadRequest() throws Exception {
        UUID flowId = newFlow();
        UUID pairId = newPair(flowId, "OWN-2");
        UUID incidentId = raised(flowId, pairId);

        MvcResult refused = mvc.perform(post(CONSOLE + "/incidents/" + incidentId + "/decisions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"RETRY_EVERYTHING\"}"))
                .andReturn();

        assertThat(refused.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(refused).get("reason").asText()).isEqualTo("UNKNOWN_RESOLUTION_ACTION");
        assertThat(json(refused).get("message").asText()).contains("RETRY_CAUSE", "SKIP_REVISION");
    }

    @Test
    @DisplayName("OPS-26.1: повтор причины, которую повтор не исправляет, — 409 с причиной, а не 202")
    void aRetryThatCannotFixTheCauseIsAConflict() throws Exception {
        UUID flowId = newFlow();
        UUID pairId = newPair(flowId, "OWN-4");
        incidents.raise(dsl, RaisedIncident.onPair(
                        flowId, TASK, pairId, SideLabel.B, "EXT-4", null,
                        IncidentDetail.of(IncidentClassifier.CREATE_UNCONFIRMED, Map.of())),
                Instant.parse("2026-09-05T12:00:00Z"));
        UUID incidentId = incidents.open(dsl, flowId).stream().map(SyncIncident::id).findFirst().orElseThrow();

        MvcResult refused = mvc.perform(post(CONSOLE + "/incidents/" + incidentId + "/decisions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"RETRY_CAUSE\"}"))
                .andReturn();

        assertThat(refused.getResponse().getStatus()).isEqualTo(409);
        assertThat(json(refused).get("reason").asText()).isEqualTo("RETRY_NOT_APPLICABLE");
        assertThat(json(refused).get("message").asText()).contains("CREATE_UNCONFIRMED");
    }

    @Test
    @DisplayName("OPS-26: чтение инцидента несёт, принимает ли его причина повтор")
    void anIncidentSaysWhetherARetryCanFixIt() throws Exception {
        UUID flowId = newFlow();
        incidents.raise(dsl, RaisedIncident.onPair(
                        flowId, TASK, newPair(flowId, "OWN-5"), SideLabel.B, "EXT-5", null,
                        IncidentDetail.of(IncidentClassifier.CREATE_UNCONFIRMED, Map.of())),
                Instant.parse("2026-09-05T12:00:00Z"));
        incidents.raise(dsl, RaisedIncident.onPair(
                        flowId, TASK, newPair(flowId, "OWN-6"), SideLabel.B, "EXT-6", null,
                        IncidentDetail.of(IncidentClassifier.CREATE_REFUSED,
                                Map.of("errorType", "CreateRefusedException"))),
                Instant.parse("2026-09-05T12:00:00Z"));

        JsonNode read = json(mvc.perform(get(CONSOLE + "/flows/" + flowId + "/incidents")).andReturn());

        Map<String, Boolean> retryable = new java.util.HashMap<>();
        read.forEach(row -> retryable.put(row.path("classifier").asText(), row.path("retryable").asBoolean(true)));
        assertThat(retryable)
                .as("the shell offers the button by this flag and not by a list of its own")
                .containsEntry("CREATE_UNCONFIRMED", false)
                .containsEntry("CREATE_REFUSED", true);
    }

    @Test
    @DisplayName("Принятое решение отвечает 202 и говорит, что остановленный поток его не применит")
    void anAcceptedDecisionSaysItIsNotAppliedYet() throws Exception {
        UUID flowId = newFlow();
        UUID pairId = newPair(flowId, "OWN-3");
        UUID incidentId = raised(flowId, pairId);

        MvcResult accepted = mvc.perform(post(CONSOLE + "/incidents/" + incidentId + "/decisions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"RETRY_CAUSE\"}"))
                .andReturn();

        assertThat(accepted.getResponse().getStatus()).isEqualTo(202);
        assertThat(json(accepted).get("flowIsRunning").asBoolean()).isFalse();
        assertThat(json(accepted).get("status").asText()).contains("will not be applied");
    }

    /**
     * {@code ?limit=-1} рендерится в {@code limit -1}, на который Postgres
     * отвечает отказом, — то есть 500 там, где вызывающий всего лишь ошибся.
     */
    @Test
    @DisplayName("Отрицательный limit журнала не доходит до SQL")
    void aNegativeJournalLimitIsNotAnInternalError() throws Exception {
        UUID flowId = newFlow();

        MvcResult answered =
                mvc.perform(get(CONSOLE + "/flows/" + flowId + "/journal?limit=-1")).andReturn();

        assertThat(answered.getResponse().getStatus()).isEqualTo(200);
    }

    /** А огромный — не гидратирует весь журнал потока в память на пуловом соединении. */
    @Test
    @DisplayName("Непомерный limit журнала зажимается")
    void anEnormousJournalLimitIsClamped() throws Exception {
        UUID flowId = newFlow();

        MvcResult answered = mvc
                .perform(get(CONSOLE + "/flows/" + flowId + "/journal?limit=100000000")).andReturn();

        assertThat(answered.getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("OPS-19: пары одного состояния отдаются перечнем, из которого ведёт переход")
    void thePairsOfOneStateAreListed() throws Exception {
        UUID flowId = newFlow();
        UUID pairId = newPair(flowId, "OWN-1");

        MvcResult answered = mvc
                .perform(get(CONSOLE + "/flows/" + flowId + "/pairs?state=PENDING")).andReturn();

        assertThat(answered.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(answered).get(0).path("pairId").asText()).isEqualTo(pairId.toString());
        assertThat(json(answered).get(0).path("externalIdA").asText()).isEqualTo("OWN-1");
    }

    @Test
    @DisplayName("Состояние, которого нет в D12, — ошибка вызывающего, а не дефект службы")
    void anUnknownStateIsTheCallersMistake() throws Exception {
        UUID flowId = newFlow();

        MvcResult answered = mvc
                .perform(get(CONSOLE + "/flows/" + flowId + "/pairs?state=ADOPTED")).andReturn();

        assertThat(answered.getResponse().getStatus()).isEqualTo(400);
    }

    @Test
    @DisplayName("APL-7.1: откат watermark принимается по потоку и отвечает «принято», а не «готово»")
    void aWatermarkRewindIsAcceptedForAFlow() throws Exception {
        UUID flowId = newFlow();

        MvcResult answered = mvc.perform(post(CONSOLE + "/flows/" + flowId + "/watermark-rewind")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"bound": "2026-09-01T00:00:00Z",
                                 "reason": "re-reading the window CD-19 left behind"}"""))
                .andReturn();

        assertThat(answered.getResponse().getStatus()).isEqualTo(202);
        assertThat(json(answered).path("status").asText()).contains("accepted");
        assertThat(new ResolutionRepository().pending(dsl, flowId, 10))
                .singleElement()
                .satisfies(pending -> {
                    assertThat(pending.bound()).isEqualTo(Instant.parse("2026-09-01T00:00:00Z"));
                    assertThat(pending.incidentId())
                            .as("it is about the flow, so it names no incident (APL-7)")
                            .isNull();
                });
    }

    @Test
    @DisplayName("APL-7.2: откат без границы — ошибка вызывающего, а не откат по умолчанию")
    void aWatermarkRewindWithoutABoundIsRefused() throws Exception {
        UUID flowId = newFlow();

        MvcResult answered = mvc.perform(post(CONSOLE + "/flows/" + flowId + "/watermark-rewind")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"reason": "no bound named"}"""))
                .andReturn();

        assertThat(answered.getResponse().getStatus()).isEqualTo(400);
        assertThat(new ResolutionRepository().pending(dsl, flowId, 10)).isEmpty();
    }

    @Test
    @DisplayName("OPS-17.1: откат по несуществующему потоку — 404, а не нарушение внешнего ключа")
    void aWatermarkRewindForAnUnknownFlowIsRefusedAsNotFound() throws Exception {
        MvcResult answered = mvc.perform(post(CONSOLE + "/flows/" + UUID.randomUUID() + "/watermark-rewind")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"bound": "2026-09-01T00:00:00Z",
                                 "reason": "a mistyped identifier"}"""))
                .andReturn();

        assertThat(answered.getResponse().getStatus())
                .as("`resolution.flow_id` references `flow`, so an unresolved identifier would"
                        + " otherwise come back as a 500 naming a Postgres constraint — for a"
                        + " mistake the operator can see and correct")
                .isEqualTo(404);
    }

    private UUID raised(UUID flowId, UUID pairId) {
        incidents.raise(dsl, RaisedIncident.onPair(
                        flowId, TASK, pairId, SideLabel.A, "OWN-1", null,
                        IncidentDetail.of(IncidentClassifier.FIELD_MISSING, Map.of("nativeField", "x"))),
                Instant.parse("2026-09-05T12:00:00Z"));
        return incidents.open(dsl, flowId).stream().map(SyncIncident::id).findFirst().orElseThrow();
    }

    @Test
    @DisplayName("OPS-20: здоровье всего развёртывания — одним чтением, по строке на поток")
    void healthIsOneReadOverTheWholeDeployment() throws Exception {
        UUID named = newFlow();
        new org.tasksyncronizer.core.flowconfig.FlowConfigRepository()
                .save(dsl, named, MAPPER.readTree(DOCUMENT), 0);
        dsl.execute("update flow set name = ? where id = ?", "Продукты", named);
        UUID unnamed = newFlow();
        new org.tasksyncronizer.core.flowconfig.FlowConfigRepository()
                .save(dsl, unnamed, MAPPER.readTree(DOCUMENT_WITHOUT_THRESHOLD), 0);
        UUID pairId = newPair(unnamed, "OWN-1");
        incidents.raise(dsl, RaisedIncident.onPair(
                        unnamed, TASK, pairId, SideLabel.A, "OWN-1", null,
                        IncidentDetail.of(IncidentClassifier.FIELD_MISSING,
                                Map.of("nativeField", "titel"))),
                Instant.parse("2026-09-05T12:00:00Z"));

        MvcResult answered = mvc.perform(get(CONSOLE + "/health")).andReturn();

        assertThat(answered.getResponse().getStatus()).isEqualTo(200);
        JsonNode rows = json(answered);
        JsonNode namedRow = rowOf(rows, named);
        JsonNode unnamedRow = rowOf(rows, unnamed);
        assertThat(namedRow.path("name").asText()).isEqualTo("Продукты");
        assertThat(namedRow.path("thresholdPairsPerCause").asInt()).isEqualTo(2);
        assertThat(unnamedRow.path("name").isNull())
                .as("OPS-20.4: имя не задано, и показывающая сторона выводит ярлык из составных")
                .isTrue();
        assertThat(unnamedRow.path("sideConnectors").toString()).isEqualTo("[\"own-system\",\"jira\"]");
        assertThat(unnamedRow.path("selectionKeys").toString()).isEqualTo("[\"task\"]");
        assertThat(unnamedRow.path("thresholdPairsPerCause").isNull())
                .as("OPS-20.2: не объявленный порог отличим от любого числового значения")
                .isTrue();
        assertThat(unnamedRow.path("incidentsOpen").asLong()).isEqualTo(1L);
        assertThat(unnamedRow.path("pairsByState").path("PENDING").asLong()).isEqualTo(1L);
        assertThat(unnamedRow.path("pairsByState").has("DELETED"))
                .as("все семь состояний D12 названы ключом: пропущенный читается как"
                        + " «такого состояния не бывает»")
                .isTrue();
    }

    @Test
    @DisplayName("OPS-23: сводка по причинам — порог, итог классификатора и строки причин с разобранной деталью")
    void theCauseSummaryIsAnswered() throws Exception {
        UUID flowId = newFlow();
        new org.tasksyncronizer.core.flowconfig.FlowConfigRepository()
                .save(dsl, flowId, MAPPER.readTree(DOCUMENT), 0);
        UUID first = newPair(flowId, "OWN-1");
        UUID second = newPair(flowId, "OWN-2");
        diverged(flowId, first, "priority");
        diverged(flowId, second, "priority");
        diverged(flowId, second, "status");
        incidents.raise(dsl, RaisedIncident.onFlow(flowId, IncidentDetail.of(
                        IncidentClassifier.PERMISSION_DENIED, Map.of("statusCode", "403"))),
                Instant.parse("2026-09-05T12:00:00Z"));

        MvcResult answered = mvc.perform(get(CONSOLE + "/flows/" + flowId + "/causes")).andReturn();

        assertThat(answered.getResponse().getStatus()).isEqualTo(200);
        JsonNode summary = json(answered);
        assertThat(summary.path("flowId").asText()).isEqualTo(flowId.toString());
        assertThat(summary.path("threshold").asInt()).isEqualTo(2);
        JsonNode classifiers = summary.path("classifiers");
        assertThat(classifiers).hasSize(2);

        JsonNode denied = classifiers.get(0);
        assertThat(denied.path("classifier").asText())
                .as("the flow-level classifier comes first, whatever its pairs (OPS-23.8)")
                .isEqualTo("PERMISSION_DENIED");
        assertThat(denied.path("flowLevelIncidents").asLong()).isEqualTo(1L);
        assertThat(denied.path("rows").get(0).path("level").asText()).isEqualTo("FLOW");
        assertThat(denied.path("rows").get(0).path("pairs").asLong()).isZero();

        JsonNode divergedTotal = classifiers.get(1);
        assertThat(divergedTotal.path("classifier").asText()).isEqualTo("BOTH_SIDES_DIVERGED");
        assertThat(divergedTotal.path("pairs").asLong())
                .as("counted by the database, not the sum of its rows (OPS-23.2)")
                .isEqualTo(2L);
        assertThat(divergedTotal.path("causes").asLong()).isEqualTo(2L);
        JsonNode priority = divergedTotal.path("rows").get(0);
        assertThat(priority.path("level").asText()).isEqualTo("PAIR");
        assertThat(priority.path("pairs").asLong()).isEqualTo(2L);
        assertThat(priority.path("occurrences").asLong()).isEqualTo(2L);
        assertThat(priority.path("detail").path("fields").path("canonField").asText()).isEqualTo("priority");
        assertThat(priority.path("lastSeenAt").isMissingNode()).isFalse();

        String fingerprint = priority.path("detail").path("fingerprint").asText();
        assertThat(fingerprint).isNotBlank();
        JsonNode listed = json(mvc.perform(get(CONSOLE + "/flows/" + flowId + "/incidents")).andReturn());
        assertThat(listed.findValues("detail").stream()
                .filter(detail -> detail.path("fingerprint").asText().equals(fingerprint))
                .count())
                .as("the list carries the same fingerprint in the same place (OPS-23, design Р3)")
                .isEqualTo(2L);
    }

    @Test
    @DisplayName("OPS-23.10–12: строка причины несёт «ждут перечитывания» и «сработали снова»; null отличим от нуля")
    void aCauseRowCarriesWhatBecameOfTheDecision() throws Exception {
        UUID flowId = newFlow();
        new org.tasksyncronizer.core.flowconfig.FlowConfigRepository()
                .save(dsl, flowId, MAPPER.readTree(DOCUMENT), 0);
        UUID owed = newPair(flowId, "OWN-1");
        diverged(flowId, owed, "priority");
        diverged(flowId, newPair(flowId, "OWN-2"), "status");
        dsl.update(org.tasksyncronizer.core.jooq.tables.EntityPair.ENTITY_PAIR)
                .set(org.tasksyncronizer.core.jooq.tables.EntityPair.ENTITY_PAIR.REREAD_OWED_A,
                        java.time.OffsetDateTime.parse("2026-09-05T12:01:00Z"))
                .where(org.tasksyncronizer.core.jooq.tables.EntityPair.ENTITY_PAIR.ID.eq(owed))
                .execute();
        SyncIncident priority = incidents.openForPair(dsl, owed).get(0);
        ResolutionRepository resolutions = new ResolutionRepository();
        UUID decision = resolutions.accept(dsl,
                org.tasksyncronizer.core.operatorconsole.Resolution.retryCause(priority.id(), flowId, "operator"),
                Instant.parse("2026-09-05T12:00:30Z"));
        resolutions.markApplied(dsl, decision, Instant.parse("2026-09-05T12:01:00Z"));

        JsonNode rows = json(mvc.perform(get(CONSOLE + "/flows/" + flowId + "/causes")).andReturn())
                .path("classifiers").get(0).path("rows");

        JsonNode retried = rowWith(rows, "priority");
        assertThat(retried.path("pairsRereadOwed").asLong()).isEqualTo(1L);
        assertThat(retried.path("pairsRefiredAfterDecision").isNumber()).isTrue();
        assertThat(retried.path("pairsRefiredAfterDecision").asLong()).isZero();
        JsonNode untouched = rowWith(rows, "status");
        assertThat(untouched.path("pairsRereadOwed").asLong()).isZero();
        assertThat(untouched.has("pairsRefiredAfterDecision")).isTrue();
        assertThat(untouched.path("pairsRefiredAfterDecision").isNull())
                .as("«no decision» is not «a decision, and nothing fired again» (OPS-23.12)")
                .isTrue();
    }

    private static JsonNode rowWith(JsonNode rows, String canonField) {
        for (JsonNode row : rows) {
            if (row.path("detail").path("fields").path("canonField").asText().equals(canonField)) {
                return row;
            }
        }
        throw new AssertionError("no cause row for " + canonField);
    }

    @Test
    @DisplayName("OPS-23.5: порог не объявлен — null, отличимый от числа; открытого нет — пустая сводка")
    void anUndeclaredThresholdIsNullAndNothingOpenIsAnEmptySummary() throws Exception {
        UUID flowId = newFlow();
        new org.tasksyncronizer.core.flowconfig.FlowConfigRepository()
                .save(dsl, flowId, MAPPER.readTree(DOCUMENT_WITHOUT_THRESHOLD), 0);

        MvcResult answered = mvc.perform(get(CONSOLE + "/flows/" + flowId + "/causes")).andReturn();

        assertThat(answered.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(answered).has("threshold")).isTrue();
        assertThat(json(answered).path("threshold").isNull()).isTrue();
        assertThat(json(answered).path("classifiers")).isEmpty();
    }

    @Test
    @DisplayName("OPS-23.7: сводка несуществующего потока — 404, отличимый от пустой сводки")
    void theCauseSummaryOfAnUnknownFlowIsNotFound() throws Exception {
        MvcResult answered = mvc.perform(get(CONSOLE + "/flows/" + UUID.randomUUID() + "/causes")).andReturn();

        assertThat(answered.getResponse().getStatus()).isEqualTo(404);
        assertThat(json(answered).path("reason").asText()).isEqualTo("UNKNOWN_FLOW");
    }

    private void diverged(UUID flowId, UUID pairId, String canonField) {
        incidents.raise(dsl, RaisedIncident.onPair(
                        flowId, TASK, pairId, SideLabel.A, "OWN", null,
                        IncidentDetail.of(IncidentClassifier.BOTH_SIDES_DIVERGED,
                                Map.of("canonField", canonField))),
                Instant.parse("2026-09-05T12:00:00Z"));
    }

    private static JsonNode rowOf(JsonNode rows, UUID flowId) {
        for (JsonNode row : rows) {
            if (row.path("flowId").asText().equals(flowId.toString())) {
                return row;
            }
        }
        throw new AssertionError("no health row for " + flowId);
    }

    private static final String DOCUMENT = """
            {"sides": {"A": {"connector": "own-system", "own": true},
                       "B": {"connector": "jira"}},
             "selections": {"task": {}},
             "incidentThreshold": {"pairsPerCause": 2}}""";

    private static final String DOCUMENT_WITHOUT_THRESHOLD = """
            {"sides": {"A": {"connector": "own-system", "own": true},
                       "B": {"connector": "jira"}},
             "selections": {"task": {}}}""";

    private UUID newFlow() {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl).create(flowId);
        return flowId;
    }

    private UUID newPair(UUID flowId, String externalId) {
        return new EntityPairRepository()
                .createPending(dsl, new EntityPairIdentity(flowId, TASK, externalId, null),
                        Instant.now())
                .id();
    }

    private static JsonNode json(MvcResult result) throws Exception {
        return MAPPER.readTree(result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
    }
}
