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
import org.tasksyncronizer.core.canon.EntityPairSnapshotRepository;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairState;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Task 8: the whole chain, once, for real (F1, D36, D87).
 *
 * <p>A real Spring context over a Testcontainers Postgres, a flow whose own side
 * is the sferaTasks connector pointed at WireMock and whose external side is
 * {@code core}'s {@link InMemoryConnector} fixture, <b>created, configured and
 * started over HTTP</b> against the flow-admin surface this deployment serves
 * (FAPI-1.1) — and then nothing but waiting. What it proves is that
 * every link holds at once: the surface, wiring, validation, scheduling,
 * locking, paging, matching, creation, snapshotting. Nothing here reaches a bean
 * to set the flow going: that is the whole difference between a platform a flow
 * can be configured in and one it cannot.
 *
 * <p>The backfill's direction is why sferaTasks is the own side.
 * {@code InitialLoadBatchHandler} reads {@code flow.externalSide()} and creates
 * on {@code flow.ownSide()} (D36, §7.7), so the real connector is on the
 * <em>writing</em> end of the first load and a fixture on the external side is
 * enough to feed it. The reverse pairing would exercise no write path at all.
 */
@Testcontainers
class ActivatedFlowEndToEndTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final String EXTERNAL_CONNECTOR = "stubTracker";
    private static final Duration PATIENTLY = Duration.ofSeconds(60);

    /**
     * Handed to the context through a static, because the test has to seed the
     * external side before the flow is activated and assert against the very
     * same instance afterwards.
     */
    private static ExternalSideConnector externalSide;

    /**
     * Учётные данные единственной учётной записи поверхности. Пароль здесь
     * есть, а хеша в репозитории нет: он считается на месте, чтобы в дереве не
     * лежало значение, которое выглядит как хеш настоящего пароля (D90, D91).
     */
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
        externalSide = new ExternalSideConnector(InMemoryConnector.builder()
                .pageSize(2)
                .build());
    }

    @AfterEach
    void stopEverything() {
        if (context != null) {
            context.close();
        }
        wireMock.stop();
        // Not tidiness. A flow this test activated keeps its `scheduled_tasks`
        // row, and the next test's context picks it up again — resolving that
        // flow's connectors by name onto *this* test's fresh stubs. It used to
        // be near-harmless, because a drained backfill had nothing left to do;
        // steady-state polling has no terminal state (CD-15), so the previous
        // test's flow now polls this test's stubs for as long as the class runs.
        TestDatabase.wipe(POSTGRES);
    }

    @Test
    @DisplayName("FAPI-1.1: поток заводится в работающем сервисе — по HTTP, без перезапуска")
    void anActivatedFlowBackfillsItsOwnSystemAndPairsEveryRecordItLoaded() {
        seedExternal("EXT-1", "first task", "open");
        seedExternal("EXT-2", "second task", "open");
        seedExternal("EXT-3", "third task", "done");
        start();

        UUID flowId = createFlow();
        configure(flowId, flowDocument(""));
        assertThat(changeState(flowId, "ACTIVE").statusCode())
                .as("поток заведён в работающем сервисе: ни перезапуска, ни повторного развёртывания"
                        + " для этого не потребовалось (FAPI-1.1)")
                .isEqualTo(200);
        await().atMost(PATIENTLY).until(() -> syncedPairsOf(flowId).size() == 3);

        assertThat(sferaTasks.valuesOf("name"))
                .as("asserted where the writes actually happen: three tasks now exist in sferaTasks, "
                        + "created through the flow's own write expressions (D100, D104)")
                .containsExactlyInAnyOrder("first task", "second task", "third task");
        assertThat(sferaTasks.valuesOf("status")).containsExactlyInAnyOrder("open", "open", "done");

        List<EntityPair> pairs = syncedPairsOf(flowId);
        assertThat(pairs).allSatisfy(pair -> {
            assertThat(pair.identity().idOn(SideLabel.A))
                    .as("both sides are named, so the pair is a record of what exists on each (F13, D79)")
                    .isNotNull();
            assertThat(pair.identity().idOn(SideLabel.B)).isNotNull();
            assertThat(firstSnapshotOf(pair))
                    .as("the pair's first snapshot is built from the state the load actually applied "
                            + "(D87); without it the next comparison has no baseline")
                    .isTrue();
        });
    }

    @Test
    void aFlowBackfillsOnlyWhatItsSelectionCoversAndLeavesTheRestAlone() {
        seedExternal("EXT-1", "an open task", "open");
        seedExternal("EXT-2", "another open task", "open");
        seedExternal("EXT-3", "a task nobody selected", "done");
        start();

        // Each side's selection is written in that system's own language, and
        // the core reads neither (D98): sferaTasks takes a `sfera-dsl` predicate
        // under `query`, this fixture understands `match`, and both refuse a
        // setting they do not know rather than widening the pass back to
        // everything.
        UUID flowId = startedFlow(flowDocument(
                """
                ,"scope": {"A": {"query": "type in (\\"task\\",\\"defect\\")"},
                               "B": {"match": {"state": "open"}}}"""));

        await().atMost(PATIENTLY).until(() -> syncedPairsOf(flowId).size() == 2);
        await().during(Duration.ofSeconds(3)).atMost(Duration.ofSeconds(15))
                .until(() -> pairsOf(flowId).size() == 2);

        assertThat(sferaTasks.valuesOf("name"))
                .as("a record outside the declared selection is one the flow never asked to "
                        + "synchronize, and a counterpart created for it cannot be undone")
                .containsExactlyInAnyOrder("an open task", "another open task");
        // Side A's declared selection reaches no connector during a *backfill*:
        // the load reads the source side only (IL-18) — the own side is written
        // to, never enumerated. Steady state is the other half, and it has now
        // shipped: a flow reads *both* of its systems, because a change made in
        // «Сфера» has to be found too (F17, CD-2). So the query comes back —
        // carrying side A's own declared scope, which is what makes it a poll of
        // what this flow selected rather than of everything sferaTasks holds.
        await().atMost(PATIENTLY).until(() -> !sferaTasksQueriesIssued().isEmpty());
        assertThat(sferaTasksQueriesIssued())
                .as("steady state polls both sides, each under the scope its own side declares (D98)")
                .allSatisfy(query -> assertThat(query).contains("type in (\"task\",\"defect\")"));
        assertThat(syncedPairsOf(flowId))
                .as("every «Сфера» record the poll finds is one this flow created and already pairs, "
                        + "so polling the own side creates nothing back")
                .hasSize(2);
    }

    /** The decoded `query` of every listing the sferaTasks side was asked for. */
    private List<String> sferaTasksQueriesIssued() {
        List<String> queries = new ArrayList<>();
        wireMock.getAllServeEvents().stream()
                .map(event -> event.getRequest().getUrl())
                .filter(url -> url.startsWith("/api/v1/entities?"))
                .forEach(url -> {
                    for (String parameter : url.split("\\?", 2)[1].split("&")) {
                        if (parameter.startsWith("query=")) {
                            queries.add(URLDecoder.decode(
                                    parameter.substring("query=".length()), StandardCharsets.UTF_8));
                        }
                    }
                });
        return queries;
    }

    @Test
    void deactivatingMidBackfillStopsItAndReactivatingFinishesFromTheCommittedCursor() {
        for (int index = 1; index <= 6; index++) {
            seedExternal("EXT-" + index, "task " + index, "open");
        }
        // The external side serves one page and then stops, so the load commits
        // that page's cursor and can get no further. That is how "a backfill
        // that has partly drained" becomes a state a test can deactivate in.
        externalSide.failFromListCall(2);
        start();

        UUID flowId = startedFlow(flowDocument(""));
        await().atMost(PATIENTLY).until(() -> pairsOf(flowId).size() == 2);

        assertThat(changeState(flowId, "STOPPED").statusCode()).isEqualTo(200);
        int readsAtDeactivation = readsOnceTheFlowHasStopped();

        await().during(Duration.ofSeconds(3)).atMost(Duration.ofSeconds(15))
                .until(() -> externalSide.listCalls() == readsAtDeactivation);
        assertThat(pairsOf(flowId))
                .as("a deactivated flow runs no further batch")
                .hasSize(2);

        externalSide.serveReadsAgain();
        // Документ не подаётся заново — он уже сохранён, и активному потоку его
        // подать нельзя (FAPI-3.2); возобновляет загрузку сам запуск.
        assertThat(changeState(flowId, "ACTIVE").statusCode()).isEqualTo(200);

        // Waited on the state creation *finishes* in, not on the pair row it
        // starts with: the pair is committed before the counterpart is created
        // (D86), so six pairs is a moment at which the sixth task may still be
        // in flight to sferaTasks.
        await().atMost(PATIENTLY).until(() -> syncedPairsOf(flowId).size() == 6);
        assertThat(pairsOf(flowId)).hasSize(6);
        assertThat(sferaTasks.created())
                .as("the load continued from the cursor its last batch committed; a restart from the "
                        + "first page would have created a second task for everything already paired")
                .isEqualTo(6);
    }

    /**
     * Issue #85, end to end: «Сфера» refuses to create a task that lacks the
     * area its status model needs, the pair waits in {@code ERROR} under
     * {@code CREATE_REFUSED}, the record is corrected at its source, and one
     * {@code RETRY_CAUSE} over HTTP gets it created (IL-8.5, IL-21, OPS-26.3).
     *
     * <p>Before {@code create-refusal} the same run left the pair in
     * {@code PENDING} for ever under {@code CREATE_UNCONFIRMED}, and the retry
     * was accepted, stamped applied, and moved nothing.
     */
    @Test
    @DisplayName("IL-21: отказ «Сферы» в создании снимается правкой причины и одним повтором")
    void aCreationSferaTasksRefusedIsCreatedOnceTheCauseIsFixedAndRetried() {
        seedExternal("EXT-1", "a task with no area", "open");
        seedExternalWithProject("EXT-2", "a task with an area", "open", "PPTS");
        start("tasksyncronizer.console.enabled=true");

        UUID flowId = startedFlow(flowDocument("").replace(
                "\"space\": [{\"nativeField\": \"state\", \"expression\": \"'PPTS'\"}]",
                "\"space\": \"project\""));
        await().atMost(PATIENTLY).until(() -> stateOf(flowId, "EXT-1") == PairState.ERROR
                && stateOf(flowId, "EXT-2") == PairState.SYNCED);

        JsonNode refused = openIncidents(flowId).stream()
                .filter(incident -> incident.path("classifier").asText().equals("CREATE_REFUSED"))
                .findFirst().orElseThrow();
        assertThat(refused.path("retryable").asBoolean()).isTrue();
        assertThat(openIncidents(flowId))
                .as("nothing about this record is unconfirmed: «Сфера» said no")
                .noneMatch(incident -> incident.path("classifier").asText().equals("CREATE_UNCONFIRMED"));

        seedExternalWithProject("EXT-1", "a task with no area", "open", "PPTS");
        HttpResponse<String> decided = send(HttpRequest.newBuilder(
                        uri("/api/console/incidents/" + refused.path("id").asText() + "/decisions"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"action\":\"RETRY_CAUSE\"}")));
        assertThat(decided.statusCode()).as(decided.body()).isEqualTo(202);

        await().atMost(PATIENTLY).until(() -> stateOf(flowId, "EXT-1") == PairState.SYNCED);
        assertThat(sferaTasks.valuesOf("name")).contains("a task with no area");
        await().atMost(PATIENTLY).until(() -> openIncidents(flowId).stream()
                .noneMatch(incident -> incident.path("classifier").asText().equals("CREATE_REFUSED")));
    }

    /**
     * Issue #91, end to end: a record suppressed by a skip rule is created once
     * the analyst removes the rule — although nothing will ever list it again
     * (PAIR-7.3, CD-5.5, D149 as amended by {@code create-permit}).
     *
     * <p>Before {@code create-permit} the D69 sweep moved the pair
     * {@code SKIPPED -> PENDING} and nothing created it: the window never
     * delivered the record again, the pass took only refused creations, and a
     * page re-read would have raised {@code CREATE_UNCONFIRMED} about a
     * {@code create} nobody had issued.
     */
    @Test
    @DisplayName("PAIR-7.3: снятое правило пропуска создаёт двойника записи, которая давно за водяным знаком")
    void aRecordSuppressedByARuleIsCreatedOnceTheRuleIsRemoved() {
        seedExternal("EXT-1", "a draft task", "draft");
        start("tasksyncronizer.console.enabled=true");
        String suppressingDrafts = ",\"skipRules\": [{\"condition\": \"state = 'draft'\", \"appliesTo\": \"toOwn\"}]";

        UUID flowId = startedFlow(flowDocument(suppressingDrafts));
        await().atMost(PATIENTLY).until(() -> stateOf(flowId, "EXT-1") == PairState.SKIPPED);

        // A record changed much later moves the watermark past the suppressed
        // one: from here on no listing delivers it again.
        seedExternalAt("EXT-LATER", "a later task", "open", Instant.parse("2026-06-01T00:00:00Z"));
        await().atMost(PATIENTLY).until(() -> stateOf(flowId, "EXT-LATER") == PairState.SYNCED);

        assertThat(changeState(flowId, "STOPPED").statusCode()).isEqualTo(200);
        configure(flowId, flowDocument(""));
        assertThat(changeState(flowId, "ACTIVE").statusCode()).isEqualTo(200);

        await().atMost(PATIENTLY).until(() -> stateOf(flowId, "EXT-1") == PairState.SYNCED);
        assertThat(sferaTasks.valuesOf("name"))
                .as("created onto the pair that was suppressed, not onto a second one")
                .containsOnlyOnce("a draft task");
        assertThat(pairsOf(flowId)).hasSize(2);
        assertThat(openIncidents(flowId))
                .as("no create had been issued for it, so nothing about it is unconfirmed (OPS-5.6)")
                .noneMatch(incident -> incident.path("classifier").asText().equals("CREATE_UNCONFIRMED"));
    }

    /**
     * Issue #92, end to end: a dictionary edit reaches records the window has
     * long left behind, through one {@code RETRY_CAUSE} over HTTP and no rewind
     * of the watermark (ENM-7.2, OPS-10.6, CD-23.1).
     *
     * <p>Before {@code addressed-retry} the same run marked the decision applied
     * and moved nothing: the pairs stood in {@code SYNCED} — an unmapped value
     * drops out of the canon and the rest travels — so the fan-out, which read
     * «stuck» off the pair's state, found none of them, and no listing ever
     * delivered their records again.
     */
    @Test
    @DisplayName("ENM-7.2: правка справочника доходит до записей за окном одним «повторить причину»")
    void aDictionaryFixReachesRecordsBehindTheWindowThroughOneRetry() {
        seedExternal("EXT-1", "a task", "open");
        seedExternal("EXT-2", "another task", "open");
        seedExternal("EXT-3", "a third task", "open");
        start("tasksyncronizer.console.enabled=true");
        DSLContext dsl = context.getBean(DSLContext.class);
        correspond(dsl, "open", "OPEN");
        // «Сфера» gives a task it has just created the status `created`, and a
        // real deployment maps it; left unmapped it would be a cause of its own
        // on the own side, and not the one this test is about.
        correspond(dsl, "created", "CREATED");

        UUID flowId = startedFlow(enumFlowDocument());
        await().atMost(PATIENTLY).until(() -> stateOf(flowId, "EXT-3") == PairState.SYNCED
                && sferaTasks.valuesOf("status").stream().filter("open"::equals).count() == 3);

        // Two records move to a value the dictionary does not know yet: the
        // tick raises one cause on two pairs and carries nothing of it.
        seedExternalAt("EXT-1", "a task", "blocked", Instant.parse("2026-02-01T00:00:00Z"));
        seedExternalAt("EXT-2", "another task", "blocked", Instant.parse("2026-02-01T00:00:00Z"));
        await().atMost(PATIENTLY).until(() -> unmapped(flowId).size() == 2);

        // A record changed much later moves the watermark past the two: from
        // here on no listing delivers them again.
        seedExternalAt("EXT-LATER", "a later task", "open", Instant.parse("2026-06-01T00:00:00Z"));
        await().atMost(PATIENTLY).until(() -> stateOf(flowId, "EXT-LATER") == PairState.SYNCED);
        int reads = externalSide.readsOf("EXT-1");

        // The correspondence is added the way the runbook tells an operator to:
        // straight into the table, around the service (ENM-7).
        correspond(dsl, "blocked", "BLOCKED");
        HttpResponse<String> decided = send(HttpRequest.newBuilder(
                        uri("/api/console/incidents/" + unmapped(flowId).get(0).path("id").asText()
                                + "/decisions"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"action\":\"RETRY_CAUSE\"}")));
        assertThat(decided.statusCode()).as(decided.body()).isEqualTo(202);

        await().atMost(PATIENTLY).until(() -> unmapped(flowId).isEmpty());
        assertThat(sferaTasks.valuesOf("status"))
                .as("the value travelled to both records a listing no longer delivers")
                .filteredOn("blocked"::equals)
                .hasSize(2);
        assertThat(externalSide.readsOf("EXT-1"))
                .as("carried by an addressed read the decision owed, not by a rewound window")
                .isGreaterThan(reads);
    }

    /**
     * The flow of {@link #flowDocument} with its status an enum, resolved
     * through the pair's dictionary on both sides — no inline map, so the
     * correspondences live in exactly one place (MAP-3.9).
     */
    private static String enumFlowDocument() {
        return """
                {"sides": {"A": {"connector": "sferaTasks", "own": true},
                           "B": {"connector": "stubTracker"}},
                 "selections": {"task": {
                    "mappings": {
                      "A": {"canonFields": {
                              "title": {"kind": "scalar"},
                              "workflow_status": {"kind": "enum",
                                  "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}},
                              "entity_kind": {"kind": "scalar"},
                              "space": {"kind": "scalar"},
                              "urgency": {"kind": "scalar"}
                            },
                            "read": {"title": "name",
                                     "workflow_status": [{"nativeField": "status", "expression": "$mapEnum(status)"}],
                                     "entity_kind": "type", "space": "area", "urgency": "priority"},
                            "write": {"title": "name",
                                      "workflow_status": [{"nativeField": "status", "expression": "$mapEnum($)"}],
                                      "entity_kind": "type", "space": "area", "urgency": "priority"}},
                      "B": {"canonFields": {
                              "title": {"kind": "scalar"},
                              "workflow_status": {"kind": "enum",
                                  "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}},
                              "entity_kind": {"kind": "scalar"},
                              "space": {"kind": "scalar"},
                              "urgency": {"kind": "scalar"}
                            },
                            "read": {"title": "summary",
                                     "workflow_status": [{"nativeField": "state", "expression": "$mapEnum(state)"}],
                                     "entity_kind": [{"nativeField": "state", "expression": "'task'"}],
                                     "space": [{"nativeField": "state", "expression": "'PPTS'"}],
                                     "urgency": [{"nativeField": "state", "expression": "'average'"}]},
                            "write": {"title": "summary",
                                      "workflow_status": [{"nativeField": "state", "expression": "$mapEnum($)"}]}}}}}}
                """;
    }

    private List<JsonNode> unmapped(UUID flowId) {
        return openIncidents(flowId).stream()
                .filter(incident -> incident.path("classifier").asText().equals("VALUE_NOT_MAPPED"))
                .toList();
    }

    /** One row of the pair's dictionary, by the SQL the runbook spells out (ENM-7). */
    private static void correspond(DSLContext dsl, String nativeValue, String canonValue) {
        dsl.execute("""
                insert into enum_dictionary
                    (id, connector_first, connector_second, canon_field,
                     native_first, native_second, canon_value, created_at, updated_at)
                values (gen_random_uuid(), 'sferaTasks', 'stubTracker', 'workflow_status',
                        ?, ?, ?, now(), now())""", nativeValue, nativeValue, canonValue);
    }

    private void seedExternalAt(String id, String summary, String state, Instant at) {
        ObjectNode payload = MAPPER.createObjectNode();
        payload.put("summary", summary);
        payload.put("state", state);
        externalSide.seed(id, at, payload);
    }

    private PairState stateOf(UUID flowId, String externalId) {
        return new EntityPairRepository()
                .findBySideId(context.getBean(DSLContext.class), flowId, TASK, SideLabel.B, externalId)
                .map(EntityPair::state)
                .orElse(null);
    }

    private List<JsonNode> openIncidents(UUID flowId) {
        HttpResponse<String> response = send(HttpRequest.newBuilder(
                uri("/api/console/flows/" + flowId + "/incidents")).GET());
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        List<JsonNode> rows = new ArrayList<>();
        document(response.body()).forEach(rows::add);
        return rows;
    }

    private void seedExternalWithProject(String id, String summary, String state, String project) {
        ObjectNode payload = MAPPER.createObjectNode();
        payload.put("summary", summary);
        payload.put("state", state);
        payload.put("project", project);
        externalSide.seed(id, Instant.parse("2026-01-02T00:00:00Z"), payload);
    }

    /**
     * How many pages the external side has served once the flow has actually
     * come to a stop — which is not the count at the instant
     * {@code deactivate} returned.
     *
     * <p>Deactivation deletes the scheduled row and lets an execution already
     * picked run to its end under its lock, deliberately: stopping a flow
     * cannot be conditional on catching it between ticks (F12). So a batch in
     * flight still asks for its next page after {@code deactivate} returns, and
     * a baseline read at that instant is a number the counter has already left
     * behind — the claim below would then fail against behavior that is
     * correct. Reading it once the counter has held still for longer than the
     * flow's whole tick interval is the same claim, made about the flow rather
     * than about a race with it.
     */
    private int readsOnceTheFlowHasStopped() {
        AtomicInteger lastSeen = new AtomicInteger(-1);
        await().atMost(PATIENTLY).during(Duration.ofSeconds(3)).until(() -> {
            int served = externalSide.listCalls();
            return lastSeen.getAndSet(served) == served;
        });
        return lastSeen.get();
    }

    @Test
    @DisplayName("FAPI-3.4: такт, выполняющийся в момент остановки, доигрывает по прочитанному документу")
    void aTickInFlightFinishesOnTheDocumentItReadAtItsStart() throws Exception {
        for (int index = 1; index <= 6; index++) {
            seedExternal("EXT-" + index, "task " + index, "open");
        }
        // Второй запрос страницы блокируется: с этого момента пакет потока
        // выполняется прямо сейчас, и это состояние можно удержать.
        externalSide.holdReadsFromCall(2);
        start();

        UUID flowId;
        // В finally, а не строкой после утверждений: удерживаемое чтение висит
        // на потоке-исполнителе планировщика, и утверждение, упавшее до
        // освобождения, оставило бы его висеть до конца сборки — вместо текста
        // упавшей проверки получилась бы зависшая сборка.
        try {
            flowId = startedFlow(flowDocument(""));
            externalSide.awaitHeldRead();

            // Остановка не ждёт конца такта — это сделало бы её зависящей от
            // того, попал ли оператор между тактами (F12); и правка тоже не
            // ждёт.
            assertThat(changeState(flowId, "STOPPED").statusCode()).isEqualTo(200);
            configure(flowId, flowDocument("").replace("\"task\":", "\"defect\":"));
        } finally {
            externalSide.releaseAnyHeldRead();
        }

        // Пакет, начатый до правки, доигрывает по документу, который прочитал в
        // своём начале: его пары принадлежат прежней выборке. Пары новой не
        // появляются вовсе — следующего задания у остановленного потока нет,
        // поэтому счёт останавливается на том, что успел сделать этот пакет.
        assertThat(pairsOnceTheCountStopsChanging(flowId))
                .as("удерживаемый такт действительно доработал: иначе утверждение ниже было бы"
                        + " утверждением о пустом множестве")
                .isPositive();
        assertThat(pairsOf(flowId))
                .as("такт, перечитывающий документ в середине, работал бы по двум документам сразу")
                .allSatisfy(pair -> assertThat(pair.identity().selection()).isEqualTo(TASK));
        assertThat(configurationSelectionsOf(flowId))
                .as("новый документ при этом сохранён — правка не ждала конца такта")
                .containsExactly("defect");
    }

    /**
     * Число пар потока, когда оно перестало меняться. Не «сколько их сейчас»:
     * пакет, отпущенный только что, ещё дописывает свои пары, и число,
     * прочитанное в этот момент, счётчик уже оставил позади.
     */
    private int pairsOnceTheCountStopsChanging(UUID flowId) {
        AtomicInteger lastSeen = new AtomicInteger(-1);
        await().atMost(PATIENTLY).during(Duration.ofSeconds(3)).until(() -> {
            int pairs = pairsOf(flowId).size();
            return lastSeen.getAndSet(pairs) == pairs;
        });
        return lastSeen.get();
    }

    /** Имена выборок, объявленные текущим сохранённым документом потока. */
    private List<String> configurationSelectionsOf(UUID flowId) {
        HttpResponse<String> stored = send(HttpRequest.newBuilder(
                uri("/api/admin/flows/" + flowId + "/configuration")).GET());
        assertThat(stored.statusCode()).isEqualTo(200);
        List<String> names = new ArrayList<>();
        document(stored.body()).get("selections").fieldNames().forEachRemaining(names::add);
        return names;
    }

    // ----------------------------------------------------------------- setup

    /**
     * The flow an analyst would write: sferaTasks as the own system on side A,
     * the external tracker on side B, one selection, and both sides' fields
     * mapped onto the same two canonical fields.
     *
     * <p><b>No native name here equals its canonical one</b>, on either side.
     * That is the configuration that proves the addressing: a connector still
     * writing by {@code canonField} would put a {@code title} key into
     * sferaTasks, succeed, leave {@code name} at its old value, and rewrite the
     * same task on every cycle with nothing raising (CONN-10.3).
     */
    private static String flowDocument(String extraSelectionSections) {
        return """
                {"sides": {"A": {"connector": "sferaTasks", "own": true},
                           "B": {"connector": "stubTracker"}},
                 "selections": {"task": {
                    "mappings": {
                      "A": {"canonFields": {
                              "title": {"kind": "scalar"},
                              "workflow_status": {"kind": "scalar"},
                              "entity_kind": {"kind": "scalar"},
                              "space": {"kind": "scalar"},
                              "urgency": {"kind": "scalar"}
                            },
                            "read": {"title": "name", "workflow_status": "status",
                                     "entity_kind": "type", "space": "area", "urgency": "priority"},
                            "write": {"title": "name", "workflow_status": "status",
                                      "entity_kind": "type", "space": "area", "urgency": "priority"}},
                      "B": {"canonFields": {
                              "title": {"kind": "scalar"},
                              "workflow_status": {"kind": "scalar"},
                              "entity_kind": {"kind": "scalar"},
                              "space": {"kind": "scalar"},
                              "urgency": {"kind": "scalar"}
                            },
                            "read": {"title": "summary", "workflow_status": "state",
                                     "entity_kind": [{"nativeField": "state", "expression": "'task'"}],
                                     "space": [{"nativeField": "state", "expression": "'PPTS'"}],
                                     "urgency": [{"nativeField": "state", "expression": "'average'"}]},
                            "write": {"title": "summary", "workflow_status": "state"}}}%s}}}
                """.formatted(extraSelectionSections);
    }

    private void seedExternal(String id, String summary, String state) {
        ObjectNode payload = MAPPER.createObjectNode();
        payload.put("summary", summary);
        payload.put("state", state);
        externalSide.seed(id, Instant.parse("2026-01-01T00:00:00Z"), payload);
    }

    private void start(String... extraProperties) {
        context = new SpringApplicationBuilder(Application.class)
                // Тип приложения не задаётся руками: его решает сама
                // поверхность (FAPI-10) — включённая настройка плюс настроенная
                // база данных, и ничто иное.
                .sources(ExternalSideBean.class)
                .properties(
                        "spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                        "spring.datasource.username=" + POSTGRES.getUsername(),
                        "spring.datasource.password=" + POSTGRES.getPassword(),
                        "SFERA_TASKS_BASE_URL=" + wireMock.baseUrl(),
                        // A fake token; nothing in this repository reads a real
                        // credential (D90, D91).
                        "SFERA_TASKS_TOKEN=test-only-bearer-token",
                        // The test profile shortens the flow's cadences rather
                        // than lengthening the wait: the schedule is what decides
                        // when a batch runs, and waiting on the outcome is what
                        // Awaitility below does.
                        //
                        // Both intervals, not just the backfill's. FixedDelay
                        // runs the first tick at once, so the first POLL_MERGE
                        // that finds the backfill finished is the *second* one —
                        // one whole interval after activation. Left at its
                        // default of a minute, that lands within seconds of the
                        // 60s budget the wait for it allows, and the test fails
                        // by timing out on a poll that had not come round yet.
                        "tasksyncronizer.activation.initial-load-interval=PT1S",
                        // And the steady-state cadence with it. Steady-state
                        // polling does not begin until the backfill has read
                        // its source through, so at the default minute the
                        // first poll of a flow lands one whole interval after
                        // the load finishes — which is the same minute the
                        // wait below allows, and a race the test loses under
                        // load rather than a behaviour it means to assert.
                        "tasksyncronizer.activation.poll-merge-interval=PT1S",
                        "tasksyncronizer.orchestration.polling-interval=200ms",
                        "tasksyncronizer.admin-api.enabled=true",
                        "tasksyncronizer.admin-api.username=" + OPERATOR,
                        "tasksyncronizer.admin-api.password-hash={bcrypt}"
                                + new BCryptPasswordEncoder().encode(OPERATOR_PASSWORD),
                        "server.port=0")
                .properties(extraProperties)
                .run();
    }

    // ------------------------------------------------------------------ HTTP

    /** Три обращения, которыми поток заводится снаружи: создать, настроить, запустить. */
    private UUID startedFlow(String document) {
        UUID flowId = createFlow();
        configure(flowId, document);
        assertThat(changeState(flowId, "ACTIVE").statusCode()).isEqualTo(200);
        return flowId;
    }

    private UUID createFlow() {
        HttpResponse<String> response = send(HttpRequest.newBuilder(uri("/api/admin/flows"))
                .POST(HttpRequest.BodyPublishers.noBody()));
        assertThat(response.statusCode()).isEqualTo(201);
        return UUID.fromString(document(response.body()).get("flowId").asText());
    }

    private void configure(UUID flowId, String flowDocument) {
        HttpResponse<String> response = send(
                HttpRequest.newBuilder(uri("/api/admin/flows/" + flowId + "/configuration"))
                        .header("Content-Type", "application/json")
                        .PUT(HttpRequest.BodyPublishers.ofString(flowDocument)));
        assertThat(response.statusCode())
                .as("отказ был бы: %s", response.body())
                .isEqualTo(200);
    }

    private HttpResponse<String> changeState(UUID flowId, String state) {
        return send(HttpRequest.newBuilder(uri("/api/admin/flows/" + flowId + "/state"))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString("{\"state\": \"" + state + "\"}")));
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

    private List<EntityPair> syncedPairsOf(UUID flowId) {
        return new EntityPairRepository()
                .findByState(context.getBean(DSLContext.class), flowId, PairState.SYNCED);
    }

    /** Every pair of the flow, whatever state it is in. */
    private List<EntityPair> pairsOf(UUID flowId) {
        EntityPairRepository pairs = new EntityPairRepository();
        DSLContext dsl = context.getBean(DSLContext.class);
        return java.util.Arrays.stream(PairState.values())
                .flatMap(state -> pairs.findByState(dsl, flowId, state).stream())
                .toList();
    }

    /**
     * A pair that has been canonized at least once. {@code canonVersion == 0}
     * rather than an absent snapshot is the question to ask: a freshly created
     * pair reads back as present with version zero, because the snapshot is a
     * property of a row the pair lifecycle already created.
     */
    private boolean firstSnapshotOf(EntityPair pair) {
        return new EntityPairSnapshotRepository(context.getBean(DSLContext.class))
                .findById(pair.id())
                .filter(snapshot -> snapshot.canonVersion() > 0)
                .isPresent();
    }

    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * The flow's external side, contributed under the bean name its side
     * declaration uses — which is the whole of how {@code Connectors} resolves a
     * connector, and therefore how a test registers one without any deployable
     * stub existing.
     */
    // Deliberately not @Configuration: a static nested @Configuration in the
    // application's own package is a component-scan candidate, so it would be
    // picked up by every other test that starts this context and quietly add a
    // connector none of them asked for. Registered explicitly through
    // .sources(...) instead, where a class carrying @Bean methods is configured
    // in "lite" mode and is nobody else's business.
    static class ExternalSideBean {

        @Bean(name = EXTERNAL_CONNECTOR)
        Connector stubTracker() {
            return externalSide;
        }
    }
}
