package org.tasksyncronizer.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import org.jooq.DSLContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.ExternalComment;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.tasksyncronizer.core.jooq.tables.CommentRef.COMMENT_REF;

/**
 * Task 3.10: comments, carried by a flow that was created, configured and
 * started over HTTP — and then nothing but waiting (CMT-1, CMT-2, CMT-9).
 *
 * <p>The external side is {@code core}'s {@link InMemoryConnector}, holding a
 * comment a person wrote; the own side is the real sferaTasks connector against
 * a stub that behaves as the measured instance does — an append with a fresh
 * identifier, and the author and date a request carries ignored. What is proven
 * here is that every link holds at once: the section, the schedule the
 * declaration buys, the job, the carrier, both connectors and the reservation.
 */
@Testcontainers
class CommentTransferEndToEndTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String EXTERNAL_CONNECTOR = "stubTracker";
    private static final Duration PATIENTLY = Duration.ofSeconds(60);

    /**
     * How long "nothing more happens" is watched for. Several ticks of every
     * job at the cadences this test sets, which is what makes a quiet period a
     * statement about the job rather than about a tick that has not come round.
     */
    private static final Duration SEVERAL_TICKS = Duration.ofSeconds(6);

    private static ExternalSideConnector externalSide;

    private static final String OPERATOR = "operator";
    private static final String OPERATOR_PASSWORD = "test-only-password";

    private final HttpClient http = HttpClient.newHttpClient();

    private SferaTasksApiStub sferaTasks;
    private WireMockServer wireMock;
    private ConfigurableApplicationContext context;

    @BeforeEach
    void startEverything() {
        sferaTasks = new SferaTasksApiStub();
        wireMock = SferaTasksApiStub.startServing(sferaTasks);
        externalSide = new ExternalSideConnector(InMemoryConnector.builder().build());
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
    @DisplayName("CMT-1, CMT-2.1: a comment arrives once, a repeat adds nothing, and the copy does not come back")
    void aCommentTravelsOnceAndTheCopyStaysWhereItWasWritten() {
        seedExternal("EXT-1", "a task with a comment");
        externalSide.withComment("EXT-1", "первый комментарий", "smith");
        start();

        startedFlow();
        await().atMost(PATIENTLY).until(() -> sferaTasks.commentTextsOf("PPTS-101").size() == 1);

        assertThat(sferaTasks.commentTextsOf("PPTS-101"))
                .as("the external side keeps HTML and sferaTasks plain text, so what arrives is the"
                        + " text with no tag, written by the flow's own translation (CMT-6.3)")
                .containsExactly("первый комментарий");

        // Several ticks of the comment job, and of the poll that marks both
        // records for a look: a repeat must add nothing (CMT-1.1), and the copy
        // now sitting in sferaTasks must not travel back (CMT-2.1).
        await().during(SEVERAL_TICKS).atMost(SEVERAL_TICKS.plusSeconds(10)).until(() ->
                sferaTasks.commentTextsOf("PPTS-101").size() == 1
                        && externalSide.commentsOn("EXT-1").size() == 1);

        assertThat(externalSide.commentsOn("EXT-1")).extracting(ExternalComment::text)
                .as("the copy is recognized by its carrier row, not by its text")
                .containsExactly("первый комментарий");
        assertThat(rowsOf(COMMENT_REF.ORIGIN_ID.isNotNull()))
                .as("one copy, naming its original")
                .isEqualTo(1);
    }

    @Test
    @DisplayName("CMT-9.1: a write whose answer never came is recognized by its text, not written twice")
    void aWriteInterruptedAfterTheSystemTookItLeavesNoDuplicate() {
        seedExternal("EXT-1", "a task with a comment");
        externalSide.withComment("EXT-1", "комментарий, чей ответ потерян", "smith");
        sferaTasks.dropTheAnswerToTheNextCommentWrite();
        start();

        startedFlow();
        await().atMost(PATIENTLY).until(() -> sferaTasks.commentTextsOf("PPTS-101").size() == 1);
        await().atMost(PATIENTLY)
                .alias("the reservation the lost answer left is settled by the next tick's check")
                .until(() -> rowsOf(COMMENT_REF.EXTERNAL_ID.isNull()) == 0
                        && rowsOf(COMMENT_REF.ORIGIN_ID.isNotNull()) == 1);

        await().during(SEVERAL_TICKS).atMost(SEVERAL_TICKS.plusSeconds(10)).until(() ->
                sferaTasks.commentTextsOf("PPTS-101").size() == 1);

        assertThat(sferaTasks.commentTextsOf("PPTS-101"))
                .as("writing again after a response that never came is exactly the duplicate the"
                        + " reservation exists to prevent")
                .containsExactly("комментарий, чей ответ потерян");
    }

    /** The flow, with the transfer of comments declared and no attribution header. */
    private static String flowDocument() {
        return """
                {"sides": {"A": {"connector": "sferaTasks", "own": true},
                           "B": {"connector": "stubTracker"}},
                 "comments": {"transferComments": true, "attribution": "none"},
                 "selections": {"task": {
                    "mappings": {
                      "A": {"canonFields": {
                              "title": {"kind": "scalar"},
                              "entity_kind": {"kind": "scalar"},
                              "space": {"kind": "scalar"},
                              "urgency": {"kind": "scalar"}
                            },
                            "read": {"title": "name", "entity_kind": "type", "space": "area",
                                     "urgency": "priority"},
                            "write": {"title": "name", "entity_kind": "type", "space": "area",
                                      "urgency": "priority"}},
                      "B": {"canonFields": {
                              "title": {"kind": "scalar"},
                              "entity_kind": {"kind": "scalar"},
                              "space": {"kind": "scalar"},
                              "urgency": {"kind": "scalar"}
                            },
                            "read": {"title": "summary",
                                     "entity_kind": [{"nativeField": "summary", "expression": "'task'"}],
                                     "space": [{"nativeField": "summary", "expression": "'PPTS'"}],
                                     "urgency": [{"nativeField": "summary", "expression": "'average'"}]},
                            "write": {"title": "summary"}}}}}}
                """;
    }

    private void seedExternal(String id, String summary) {
        ObjectNode payload = MAPPER.createObjectNode();
        payload.put("summary", summary);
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
                        // A fake token; nothing in this repository reads a real
                        // credential (D90, D91).
                        "SFERA_TASKS_TOKEN=test-only-bearer-token",
                        "tasksyncronizer.activation.initial-load-interval=PT1S",
                        "tasksyncronizer.activation.poll-merge-interval=PT1S",
                        "tasksyncronizer.activation.comment-interval=PT1S",
                        "tasksyncronizer.orchestration.polling-interval=200ms",
                        "tasksyncronizer.admin-api.enabled=true",
                        "tasksyncronizer.admin-api.username=" + OPERATOR,
                        "tasksyncronizer.admin-api.password-hash={bcrypt}"
                                + new BCryptPasswordEncoder().encode(OPERATOR_PASSWORD),
                        "server.port=0")
                .run();
    }

    /** Create, configure, start — the three requests a flow is brought up by from outside. */
    private UUID startedFlow() {
        HttpResponse<String> created = send(HttpRequest.newBuilder(uri("/api/admin/flows"))
                .POST(HttpRequest.BodyPublishers.noBody()));
        assertThat(created.statusCode()).isEqualTo(201);
        UUID flowId = UUID.fromString(read(created.body()).get("flowId").asText());

        HttpResponse<String> configured = send(
                HttpRequest.newBuilder(uri("/api/admin/flows/" + flowId + "/configuration"))
                        .header("Content-Type", "application/json")
                        .PUT(HttpRequest.BodyPublishers.ofString(flowDocument())));
        assertThat(configured.statusCode()).as("отказ был бы: %s", configured.body()).isEqualTo(200);

        HttpResponse<String> started = send(HttpRequest.newBuilder(uri("/api/admin/flows/" + flowId + "/state"))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString("{\"state\": \"ACTIVE\"}")));
        assertThat(started.statusCode()).as("отказ был бы: %s", started.body()).isEqualTo(200);
        return flowId;
    }

    private int rowsOf(org.jooq.Condition condition) {
        return context.getBean(DSLContext.class).fetchCount(COMMENT_REF, condition);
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

    private static JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static class ExternalSideBean {

        @Bean(name = EXTERNAL_CONNECTOR)
        Connector stubTracker() {
            return externalSide;
        }
    }
}
