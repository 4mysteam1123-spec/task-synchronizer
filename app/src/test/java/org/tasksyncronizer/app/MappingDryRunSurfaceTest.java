package org.tasksyncronizer.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.InMemoryConnector;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Пробный прогон через поверхность (FAPI-16, DRY-3, DRY-12, DRY-13).
 *
 * <p>На собранном приложении, а не над контроллером: путь поднимается флагом
 * управления потоками, закрыт его единственной учётной записью и обязан
 * работать по <b>неcохранённому</b> документу для потока в любом состоянии —
 * ни одного из этих свойств не видно над контроллером в одиночку.
 *
 * <p>Внешняя сторона — фикстура {@link InMemoryConnector}, зарегистрированная
 * бином под тем именем, которым её называет сторона документа: это и есть
 * весь способ, которым {@code Connectors} находит коннектор.
 */
@Testcontainers
class MappingDryRunSurfaceTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String EXTERNAL_CONNECTOR = "stubTracker";
    private static final String OPERATOR = "operator";
    private static final String OPERATOR_PASSWORD = "test-only-password";

    private static ExternalSideConnector externalSide;

    private final HttpClient http = HttpClient.newHttpClient();

    private SferaTasksApiStub sferaTasks;
    private WireMockServer wireMock;
    private ConfigurableApplicationContext context;

    /**
     * Документ с условной записью маппинга, правилом пропуска и полем, чьё
     * значение переводится соответствиями: ровно то, что прогон обязан
     * объяснить и чего валидация документа не видит по построению.
     *
     * <p>Соответствия объявлены инлайн и ключуются кодом канонического поля:
     * именование таблиц снято, `$mapEnum()` одноаргументна, а направление
     * выводится из секции, в которой стоит выражение (D45 в новой редакции,
     * MAP-3). Та же секция в `write` читается обратным ходом — в документе об
     * этом не написано ничего, и это ровно то, что прогон показывает.
     */
    private static final String DOCUMENT = """
            {"sides": {"A": {"connector": "sferaTasks", "own": true, "polled": false},
                       "B": {"connector": "stubTracker"}},
             "selections": {"task": {
                "mappings": {
                  "A": {"enumMap": {"workflow_status": {"open": "OPEN", "done": "CLOSED"}},
                        "canonFields": {"title": {"kind": "scalar"},
                                        "workflow_status": {"kind": "enum",
                                            "onUnmapped": {"policy": "incident",
                                                           "code": "VALUE_NOT_MAPPED"}}},
                        "read": {},
                        "write": {"title": "name",
                                  "workflow_status": [{"nativeField": "status",
                                      "expression": "$mapEnum($)"}]}},
                  "B": {"enumMap": {"workflow_status": {"open": "OPEN", "done": "CLOSED"}},
                        "canonFields": {"title": {"kind": "scalar"},
                                        "workflow_status": {"kind": "enum",
                                            "onUnmapped": {"policy": "incident",
                                                           "code": "VALUE_NOT_MAPPED"}}},
                        "read": {"title": [{"when": "state = 'done'", "nativeField": "archivedName"},
                                           {"nativeField": "summary"}],
                                 "workflow_status": [{"nativeField": "state",
                                     "expression": "$mapEnum(state)"}]},
                        "write": {}}},
                "skipRules": [{"condition": "state = 'done'", "appliesTo": "toOwn"}]}}}
            """;

    @BeforeEach
    void startEverything() {
        sferaTasks = new SferaTasksApiStub();
        wireMock = SferaTasksApiStub.startServing(sferaTasks);
        externalSide = new ExternalSideConnector(InMemoryConnector.builder().build());
        seed("EXT-1", "an open task", "open");
        seed("EXT-2", "a finished task", "done");
        start();
    }

    @AfterEach
    void stopEverything() {
        if (context != null) {
            context.close();
        }
        wireMock.stop();
        TestDatabase.wipe(POSTGRES);
    }

    @Test
    @DisplayName("FAPI-16.1 / DRY-3.1: прогон идёт по документу из тела, который никогда не сохранялся")
    void aDocumentThatWasNeverSavedIsWhatTheRunComputesAgainst() {
        UUID flowId = createFlow();

        HttpResponse<String> response = dryRun(flowId, DOCUMENT, "EXT-1");

        assertThat(response.statusCode()).as("отказ был бы: %s", response.body()).isEqualTo(200);
        JsonNode report = json(response.body());
        assertThat(report.get("direction").asText())
                .as("сторона B — внешняя, и запись с неё едет в собственную систему")
                .isEqualTo("TO_OWN");
        assertThat(valueOf(report.get("canon"), "title")).isEqualTo("an open task");
        assertThat(valueOf(report.get("create"), "workflow_status"))
                .as("через таблицу собственной стороны, в обратную сторону")
                .isEqualTo("open");

        assertThat(configurationOf(flowId).statusCode())
                .as("документ потока не появился: прогон ничего не сохранил (FAPI-16.1)")
                .isEqualTo(404);
    }

    @Test
    @DisplayName("DRY-4.1: ответ называет сработавшую условную запись и её место в документе")
    void theConditionalEntryThatFiredIsNamedWithItsPlaceInTheSubmittedDocument() {
        UUID flowId = createFlow();

        JsonNode report = json(dryRun(flowId, DOCUMENT, "EXT-2").body());

        assertThat(pointerOf(report.get("canon"), "title"))
                .as("MAP-19 берёт первую подошедшую запись, и по тексту документа не видно, какая"
                        + " сработала на этой записи данных")
                .isEqualTo("/selections/task/mappings/B/read/title/0");
        assertThat(report.get("skipRules")).hasSize(1);
        assertThat(report.get("skipRules").get(0).get("verdict").asText()).isEqualTo("MATCHED");
        assertThat(report.get("skipRules").get(0).get("pointer").asText())
                .isEqualTo("/selections/task/skipRules/0");
        assertThat(report.get("wouldBeWritten").asBoolean())
                .as("DRY-6: правило подавило запись")
                .isFalse();
        assertThat(valueOf(report.get("create"), "title"))
                .as("патч всё равно посчитан и показан: остановка на вердикте показала бы тишину"
                        + " там, где тишина и есть симптом")
                .isEqualTo("a finished task");
    }

    @Test
    @DisplayName("FAPI-16.2: невалидный документ отвергается тем же путём, и вычисление не выполняется")
    void aDocumentTheSavePathWouldRejectIsRejectedHereWithTheSameViolations() {
        UUID flowId = createFlow();
        String withAnUnregisteredSection = DOCUMENT.replace(
                "\"selections\": {\"task\": {", "\"selections\": {\"task\": {\"invented\": {},");

        HttpResponse<String> response = dryRun(flowId, withAnUnregisteredSection, "EXT-1");

        assertThat(response.statusCode()).isEqualTo(422);
        assertThat(json(response.body()).get("violations"))
                .as("те же нарушения, что вернула бы проверка без сохранения — потому что их вернул"
                        + " тот же путь, а не потому, что здесь написана вторая такая же ветка")
                .isNotEmpty();
    }

    @Test
    @DisplayName("DRY-12.2 / D134: каталог полей не объявлен — и об этом сказано, а не умолчано")
    void anUndeclaredFieldCatalogIsSaidToBeUndeclaredRatherThanPassedOffAsFine() {
        UUID flowId = createFlow();

        JsonNode report = json(dryRun(flowId, DOCUMENT, "EXT-1").body());

        JsonNode marks = fieldOf(report.get("create"), "title").get("marks");
        assertThat(marks).hasSize(1);
        assertThat(marks.get(0).get("nativeField").asText()).isEqualTo("name");
        assertThat(marks.get(0).get("state").asText())
                .as("«такого поля нет» и «я не знаю перечня» ведут аналитика в разные стороны")
                .isEqualTo("CATALOG_NOT_DECLARED");
    }

    @Test
    @DisplayName("DRY-13.1: запись возвращается как есть, включая поле с «подозрительным» именем")
    void theRecordComesBackExactlyAsTheSystemAnsweredIt() {
        UUID flowId = createFlow();
        ObjectNode payload = MAPPER.createObjectNode();
        payload.put("summary", "a task");
        payload.put("state", "open");
        payload.put("apiToken", "s3cr3t");
        externalSide.seed("EXT-3", Instant.parse("2026-01-01T00:00:00Z"), payload);

        JsonNode report = json(dryRun(flowId, DOCUMENT, "EXT-3").body());

        assertThat(report.get("record").get("apiToken").asText())
                .as("эвристика адресована хранению, где тело отказа живёт долго (D91); прогон,"
                        + " скрывший поле, показал бы патч, не совпадающий с настоящим")
                .isEqualTo("s3cr3t");
    }

    @Test
    @DisplayName("DRY-11.2: записи нет — сказано именно это, и патч не выдуман")
    void anAbsentRecordIsSaidToBeAbsentRatherThanCanonizedAsAnEmptyOne() {
        UUID flowId = createFlow();

        HttpResponse<String> response = dryRun(flowId, DOCUMENT, "EXT-404");

        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(json(response.body()).get("reason").asText()).isEqualTo("RECORD_NOT_FOUND");
    }

    @Test
    @DisplayName("DRY-8.1: источник без истории отвечает лентой, которой нет, а не пятисоткой")
    void aSourceThatKeepsNoHistoryIsSaidToKeepNoneRatherThanFailingTheRequest() {
        UUID flowId = createFlow();

        HttpResponse<String> response = revisions(flowId, DOCUMENT, "EXT-1");

        assertThat(response.statusCode()).as("ответ был: %s", response.body()).isEqualTo(200);
        assertThat(json(response.body()).get("availability").asText())
                .as("«эта система истории не хранит» и «у этой записи её нет» разведены в ядре"
                        + " ровно затем, чтобы вести аналитика в разные стороны; пятисотка сливает"
                        + " их с дефектом сервиса")
                .isEqualTo("SOURCE_KEEPS_NO_HISTORY");
    }

    @Test
    @DisplayName("DRY-9: у вставленного тела нет истории, и это отказ на входе, а не сбой")
    void aPastedRecordIsRefusedOnTheRevisionPathsByName() {
        UUID flowId = createFlow();
        ObjectNode body = MAPPER.createObjectNode();
        body.set("document", json(DOCUMENT));
        body.put("selection", "task");
        body.put("side", "B");
        body.set("record", json("{\"summary\": \"a task\", \"state\": \"open\"}"));

        for (String path : List.of("/configuration/dry-run/revisions",
                "/configuration/dry-run/revisions/plan")) {
            HttpResponse<String> response = send(HttpRequest.newBuilder(
                    uri("/api/admin/flows/" + flowId + path))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString())));

            assertThat(response.statusCode())
                    .as("%s ответил: %s", path, response.body())
                    .isEqualTo(400);
            assertThat(json(response.body()).get("reason").asText())
                    .isEqualTo("MALFORMED_REQUEST");
            assertThat(json(response.body()).get("message").asText())
                    .as("история принадлежит записи, которую хранит система, — сказано это, а не"
                            + " «внутренняя ошибка»")
                    .contains("recordId");
        }
    }

    @Test
    @DisplayName("FAPI-16.3: путь прогона есть в машиночитаемом описании контракта")
    void theDryRunPathIsInTheMachineReadableContract() {
        JsonNode paths = json(send(HttpRequest.newBuilder(uri("/v3/api-docs")).GET()).body())
                .get("paths");

        assertThat(paths.fieldNames()).toIterable()
                .as("описание порождается из самой реализации, поэтому разойтись с поведением ему"
                        + " не на чем")
                .contains("/api/admin/flows/{flowId}/configuration/dry-run",
                        "/api/admin/flows/{flowId}/configuration/dry-run/revisions",
                        "/api/admin/flows/{flowId}/configuration/dry-run/revisions/plan");
    }

    @Test
    @DisplayName("FAPI-11.1: путь прогона закрыт той же единственной учётной записью")
    void theRunIsRefusedWithoutCredentials() {
        UUID flowId = createFlow();

        HttpResponse<String> response = unauthenticated(
                "/api/admin/flows/" + flowId + "/configuration/dry-run");

        assertThat(response.statusCode())
                .as("круга видящих записи внешней системы прогон не расширяет (D128)")
                .isEqualTo(401);
    }

    // ------------------------------------------------------------------ HTTP

    private HttpResponse<String> dryRun(UUID flowId, String document, String recordId) {
        ObjectNode body = MAPPER.createObjectNode();
        body.set("document", json(document));
        body.put("selection", "task");
        body.put("side", "B");
        body.put("recordId", recordId);
        return send(HttpRequest.newBuilder(
                uri("/api/admin/flows/" + flowId + "/configuration/dry-run"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())));
    }

    private HttpResponse<String> revisions(UUID flowId, String document, String recordId) {
        ObjectNode body = MAPPER.createObjectNode();
        body.set("document", json(document));
        body.put("selection", "task");
        body.put("side", "B");
        body.put("recordId", recordId);
        return send(HttpRequest.newBuilder(
                uri("/api/admin/flows/" + flowId + "/configuration/dry-run/revisions"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())));
    }

    private UUID createFlow() {
        HttpResponse<String> response = send(HttpRequest.newBuilder(uri("/api/admin/flows"))
                .POST(HttpRequest.BodyPublishers.noBody()));
        assertThat(response.statusCode()).isEqualTo(201);
        return UUID.fromString(json(response.body()).get("flowId").asText());
    }

    private HttpResponse<String> configurationOf(UUID flowId) {
        return send(HttpRequest.newBuilder(uri("/api/admin/flows/" + flowId + "/configuration")).GET());
    }

    private HttpResponse<String> unauthenticated(String path) {
        try {
            return http.send(HttpRequest.newBuilder(uri(path))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{}")).build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private HttpResponse<String> send(HttpRequest.Builder request) {
        String credentials = Base64.getEncoder().encodeToString(
                (OPERATOR + ":" + OPERATOR_PASSWORD).getBytes(StandardCharsets.UTF_8));
        try {
            return http.send(request.header("Authorization", "Basic " + credentials).build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private URI uri(String path) {
        return URI.create("http://localhost:"
                + context.getEnvironment().getRequiredProperty("local.server.port") + path);
    }

    // ------------------------------------------------------------- фикстура

    private void seed(String id, String summary, String state) {
        ObjectNode payload = MAPPER.createObjectNode();
        payload.put("summary", summary);
        payload.put("archivedName", summary);
        payload.put("state", state);
        externalSide.seed(id, Instant.parse("2026-01-01T00:00:00Z"), payload);
    }

    private void start() {
        context = new SpringApplicationBuilder(Application.class)
                .sources(ExternalSideBean.class)
                .properties(
                        "spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                        "spring.datasource.username=" + POSTGRES.getUsername(),
                        "spring.datasource.password=" + POSTGRES.getPassword(),
                        "SFERA_TASKS_BASE_URL=" + wireMock.baseUrl(),
                        "SFERA_TASKS_TOKEN=test-only-bearer-token",
                        "tasksyncronizer.admin-api.enabled=true",
                        "tasksyncronizer.admin-api.username=" + OPERATOR,
                        "tasksyncronizer.admin-api.password-hash={bcrypt}"
                                + new BCryptPasswordEncoder().encode(OPERATOR_PASSWORD),
                        "server.port=0")
                .run();
    }

    private static String valueOf(JsonNode fields, String canonField) {
        return fieldOf(fields, canonField).get("value").asText();
    }

    private static String pointerOf(JsonNode fields, String canonField) {
        return fieldOf(fields, canonField).get("pointer").asText();
    }

    private static JsonNode fieldOf(JsonNode fields, String canonField) {
        for (JsonNode field : fields) {
            if (field.get("canonField").asText().equals(canonField)) {
                return field;
            }
        }
        throw new AssertionError("no field '" + canonField + "' in " + fields);
    }

    private static JsonNode json(String text) {
        try {
            return MAPPER.readTree(text);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // Умышленно не @Configuration: вложенная @Configuration в пакете приложения
    // была бы кандидатом на сканирование и тихо добавляла бы коннектор каждому
    // другому тесту, поднимающему этот контекст.
    static class ExternalSideBean {

        @Bean(name = EXTERNAL_CONNECTOR)
        Connector stubTracker() {
            return externalSide;
        }
    }
}
