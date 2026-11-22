package org.tasksyncronizer.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import org.jooq.DSLContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.tasksyncronizer.connectors.mstfs.MsTfsConnector;
import org.tasksyncronizer.connectors.mstfs.MsTfsSettings;
import org.tasksyncronizer.connectors.mstfs.MsTfsStub;
import org.tasksyncronizer.core.canon.EntityPairSnapshotRepository;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.EntityPatch;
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
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Task 12: the whole chain against TFS, with a stub connector on the other side
 * (D-E1, D-E2).
 *
 * <p><b>The pairing is the reverse of {@link ActivatedFlowEndToEndTest}'s, and
 * that is the point.</b> {@code InitialLoadBatchHandler} reads
 * {@code flow.externalSide()} and creates on {@code flow.ownSide()} (D36, §7.7),
 * so putting TFS on the <em>external</em> side is what finally drives a real
 * connector's <em>read</em> path end to end: the scope a flow declared, the WIQL
 * query, the keyset cursor, the batch hydration and the resumption. No connector
 * had ever been the source of a load before.
 *
 * <p>It is also the first end-to-end run of D84's per-revision replay, because
 * this is the first connector to answer {@code supportsRevisions() == true}:
 * {@code LoadCounterpartCreator} branches on the <em>source</em> connector's
 * capability, and until now that source was always a fixture.
 *
 * <p><b>The write path of the TFS connector is deliberately not covered here</b>,
 * and cannot be: a backfill creates on the own side, so reaching TFS's writes
 * end to end needs the steady-state cycle that {@code change-detection} owns.
 * They are covered by the connector module's own tests and by the compliance
 * suite, which checks them on the bytes actually sent.
 *
 * <p>Nothing stub-shaped ships in the deployable JAR: the own side is
 * {@code core}'s {@link InMemoryConnector} test fixture, registered as a bean
 * under the name the flow's side declaration uses.
 */
@Testcontainers
class MsTfsFlowEndToEndTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String WORK_ITEM = "work_item";
    private static final String OWN_CONNECTOR = "stubOwnSystem";
    private static final String PROJECT = "Contoso";
    private static final Duration PATIENTLY = Duration.ofSeconds(90);
    private static final Instant NOON = Instant.parse("2026-08-20T12:00:00Z");

    /** What the deployed connector reads per page; a test does not get to shrink it. */
    private static final int ONE_PAGE = 100;

    /**
     * Handed to the context through a static, because the test asserts against
     * the very same instance the context wires in.
     */
    private static InMemoryConnector ownSide;

    private MsTfsStub tfs;
    private WireMockServer wireMock;
    private ConfigurableApplicationContext context;

    @BeforeEach
    void startEverything() {
        tfs = new MsTfsStub();
        wireMock = MsTfsStub.startServing(tfs);
        ownSide = InMemoryConnector.builder()
                .pageSize(50)
                .build();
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
    @DisplayName("12.3: a backfill reads TFS through its declared selection and pairs everything it loaded")
    void backfillsFromTfsAndPairsEveryWorkItemItLoaded() {
        tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "first bug", "System.State", "New"));
        tfs.seed(PROJECT, "Bug", NOON.plusSeconds(1), Map.of("System.Title", "second bug", "System.State", "Active"));
        tfs.seed(PROJECT, "Bug", NOON.plusSeconds(2), Map.of("System.Title", "third bug", "System.State", "New"));
        // Outside the declared selection: a different team project entirely.
        tfs.seed("Fabrikam", "Bug", NOON.plusSeconds(3), Map.of("System.Title", "somebody else's bug"));
        start();

        UUID flowId = Flows.started(context, document(flowDocument()));

        await().atMost(PATIENTLY).until(() -> syncedPairsOf(flowId).size() == 3);

        assertThat(ownSideSummaries())
                .as("read out of TFS through the flow's own read expressions and written to the other"
                        + " side through its write expressions (D100, D104)")
                .containsExactlyInAnyOrder("first bug", "second bug", "third bug");
        assertThat(ownSideSummaries())
                .as("a work item outside the declared selection is one the flow never asked to"
                        + " synchronize, and a counterpart created for it cannot be undone (D98)")
                .doesNotContain("somebody else's bug");

        assertThat(syncedPairsOf(flowId)).allSatisfy(pair -> {
            assertThat(pair.identity().idOn(SideLabel.A)).isNotNull();
            assertThat(pair.identity().idOn(SideLabel.B)).isNotNull();
            assertThat(firstSnapshotOf(pair))
                    .as("the pair's first snapshot is built from the state the load actually applied"
                            + " (D87); without it the next comparison has no baseline")
                    .isTrue();
        });
    }

    @Test
    @DisplayName("12.4: a work item with three revisions arrives as a creation and two updates, in order")
    void replaysHistoryOneRevisionAtATime() {
        int id = tfs.seed(PROJECT, "Bug", NOON,
                Map.of("System.Title", "a bug with a past", "System.State", "New"));
        tfs.revise(id, NOON.plusSeconds(3600), Map.of("System.State", "Active"));
        tfs.revise(id, NOON.plusSeconds(7200), Map.of("System.State", "Resolved"));
        start();

        UUID flowId = Flows.started(context, document(flowDocument()));
        await().atMost(PATIENTLY).until(() -> syncedPairsOf(flowId).size() == 1);

        assertThat(ownSideProgressValues())
                .as("the other side ends in the final state, as it must")
                .containsExactly("Resolved");
        // The whole point of D84: the counterpart is created in the *first*
        // revision's state, and each later revision is applied as its own
        // update, in the order they happened — not one write in the final state.
        assertThat(createdState)
                .as("created from the first revision, not from the current one (D84)")
                .isEqualTo("New");
        assertThat(statesAppliedAsUpdates())
                .as("then each subsequent revision as its own update, chronologically")
                .containsExactly("Active", "Resolved");
        assertThat(lastAppliedRevisionOf(flowId))
                .as("progress is committed per revision, so an interrupted replay resumes at the last"
                        + " applied one rather than starting over (D86)")
                .isEqualTo("3");
    }

    @Test
    @DisplayName("12.5: a load stopped mid-way finishes from its committed cursor, creating no duplicate")
    void interruptedAndResumed() {
        // More than one page, so the load commits a cursor and can be caught
        // part-way: the connector's page size is its own business, and a test
        // that shrank it would be testing a configuration no deployment runs.
        int total = ONE_PAGE + 25;
        for (int index = 0; index < total; index++) {
            tfs.seed(PROJECT, "Bug", NOON.plusSeconds(index),
                    Map.of("System.Title", "bug " + index, "System.State", "New"));
        }
        // The collection serves the first listing and then stops, so the load
        // commits that page's cursor and can get no further. That is how "a
        // backfill that has partly drained" becomes a state a test can
        // deactivate in.
        tfs.refuseQueriesFrom(2);
        start();

        UUID flowId = Flows.started(context, document(flowDocument()));
        await().atMost(PATIENTLY).until(() -> syncedPairsOf(flowId).size() == ONE_PAGE);

        Flows.stop(context, flowId);
        int pairsAtDeactivation = pairsOnceTheFlowHasStopped(flowId);
        assertThat(pairsAtDeactivation)
                .as("a deactivated flow runs no further batch")
                .isLessThan(total);

        tfs.serveQueriesAgain();
        // Останавливать и запускать поток — единственный способ довести
        // прерванную загрузку до конца; документ при этом не подаётся заново,
        // он уже сохранён (FAPI-3.2).
        Flows.start(context, flowId);

        await().atMost(PATIENTLY).until(() -> syncedPairsOf(flowId).size() == total);
        assertThat(ownSideSummaries())
                .as("the load continued from the cursor its last batch committed; a restart from the"
                        + " first page would have created a second counterpart for everything already"
                        + " paired, and nothing afterwards could tell")
                .hasSize(total)
                .doesNotHaveDuplicates();
    }

    // ----------------------------------------------------------------- setup

    /**
     * The flow an analyst would write: a stub standing in for the organization's
     * own system on side A, TFS on side B, one selection, and both sides'
     * fields mapped onto the same canonical fields.
     *
     * <p><b>No native name here equals its canonical one</b>, on either side.
     * That is the configuration that proves the addressing: a connector still
     * writing by {@code canonField} would put a {@code title} key where TFS
     * wants {@code System.Title}, succeed, and rewrite the same work item every
     * cycle with nothing raising (CONN-10.3).
     *
     * <p>Side B declares a selection and <b>must</b>: a TFS collection spans
     * every team project of the organization, so this connector refuses an empty
     * scope rather than reading one (D-T7, TFS-6.2). Side A declares none, and
     * the fixture reads its whole side.
     *
     * <p>{@code System.WorkItemType} and {@code System.TeamProject} are mapped
     * for write on side B even though nothing here writes to TFS — they are what
     * a creation on that side would be addressed by (TFS-8), and leaving them
     * out would make this document one that could not be used in the direction
     * {@code change-detection} will add.
     */
    private static String flowDocument() {
        return """
                {"sides": {"A": {"connector": "%s", "own": true},
                           "B": {"connector": "%s"}},
                 "selections": {"%s": {
                    "scope": {"B": {"teamProject": "%s", "workItemTypes": ["Bug"]}},
                    "mappings": {
                      "A": {"canonFields": {
                              "title": {"kind": "scalar"},
                              "workflow_status": {"kind": "scalar"}
                            },
                            "read": {"title": "summary", "workflow_status": "progress"},
                            "write": {"title": "summary", "workflow_status": "progress"}},
                      "B": {"canonFields": {
                              "title": {"kind": "scalar"},
                              "workflow_status": {"kind": "scalar"},
                              "work_item_type": {"kind": "scalar"},
                              "team_project": {"kind": "scalar"}
                            },
                            "read": {"title": "System.Title", "workflow_status": "System.State",
                                     "work_item_type": "System.WorkItemType",
                                     "team_project": "System.TeamProject"},
                            "write": {"title": "System.Title", "workflow_status": "System.State",
                                      "work_item_type": "System.WorkItemType",
                                      "team_project": "System.TeamProject"}}}}}}
                """.formatted(OWN_CONNECTOR, MsTfsConnector.NAME, WORK_ITEM, PROJECT);
    }

    private void start() {
        context = new SpringApplicationBuilder(Application.class)
                .web(WebApplicationType.NONE)
                .sources(OwnSideBean.class)
                .properties(
                        "spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                        "spring.datasource.username=" + POSTGRES.getUsername(),
                        "spring.datasource.password=" + POSTGRES.getPassword(),
                        MsTfsSettings.COLLECTION_URL_VARIABLE + "=" + wireMock.baseUrl(),
                        // A fake token; nothing in this repository reads a real
                        // credential (D90, D91).
                        MsTfsSettings.PAT_VARIABLE + "=test-only-personal-access-token",
                        // The test profile shortens the backfill's cadence
                        // rather than lengthening the wait: the schedule decides
                        // when a batch runs, and waiting on the outcome is what
                        // Awaitility does below.
                        "tasksyncronizer.activation.initial-load-interval=PT1S",
                        "tasksyncronizer.orchestration.polling-interval=200ms")
                .run();
    }

    private List<String> ownSideSummaries() {
        return ownSideValuesOf("summary");
    }

    private List<String> ownSideProgressValues() {
        return ownSideValuesOf("progress");
    }

    /**
     * One native field of every entity on the own side — <b>paged to the end</b>,
     * because the fixture pages like any connector and a first-page-only read
     * would quietly assert against a prefix.
     */
    private List<String> ownSideValuesOf(String nativeField) {
        List<String> values = new java.util.ArrayList<>();
        java.util.Optional<org.tasksyncronizer.core.connector.PageCursor> cursor =
                java.util.Optional.empty();
        do {
            var page = ownSide.listChanged(
                    org.tasksyncronizer.core.connector.ScopeDescriptor.everything(),
                    Instant.EPOCH, cursor);
            page.items().forEach(entity ->
                    values.add(entity.nativePayload().path(nativeField).asText()));
            cursor = page.nextCursor();
        } while (cursor.isPresent());
        return values;
    }

    /**
     * The state the counterpart was <em>created</em> in — what the whole of D84
     * is about, and the one fact that is <b>not</b> recoverable from the
     * entity's current value or from the updates that followed it. Captured at
     * creation time by {@link RecordingOwnSide}.
     */
    private static volatile String createdState;

    private List<String> statesAppliedAsUpdates() {
        return ownSide.patchesReceived().stream()
                .flatMap(patch -> patch.changes().stream())
                .filter(change -> change instanceof
                        org.tasksyncronizer.core.connector.CanonFieldChange.ResolvedValue value
                        && "progress".equals(value.nativeField()))
                .map(change -> ((org.tasksyncronizer.core.connector.CanonFieldChange.ResolvedValue) change)
                        .nativeValue().asText())
                .toList();
    }

    private String lastAppliedRevisionOf(UUID flowId) {
        return context.getBean(DSLContext.class)
                .fetchOne("select last_applied_revision from revision_replay_progress"
                        + " where flow_id = ? limit 1", flowId)
                .get(0, String.class);
    }

    private List<EntityPair> syncedPairsOf(UUID flowId) {
        return new EntityPairRepository()
                .findByState(context.getBean(DSLContext.class), flowId, PairState.SYNCED);
    }

    private List<EntityPair> pairsOf(UUID flowId) {
        EntityPairRepository pairs = new EntityPairRepository();
        DSLContext dsl = context.getBean(DSLContext.class);
        return Arrays.stream(PairState.values())
                .flatMap(state -> pairs.findByState(dsl, flowId, state).stream())
                .toList();
    }

    /**
     * How many pairs the flow has once it has actually come to a stop — which is
     * not the count at the instant {@code deactivate} returned.
     *
     * <p>Deactivation deletes the scheduled row and lets an execution already
     * picked run to its end under its lock, deliberately: stopping a flow cannot
     * be conditional on catching it between ticks (F12). So a batch in flight
     * still finishes after {@code deactivate} returns.
     */
    private int pairsOnceTheFlowHasStopped(UUID flowId) {
        java.util.concurrent.atomic.AtomicInteger lastSeen =
                new java.util.concurrent.atomic.AtomicInteger(-1);
        await().atMost(PATIENTLY).during(Duration.ofSeconds(3)).until(() -> {
            int seen = pairsOf(flowId).size();
            return lastSeen.getAndSet(seen) == seen;
        });
        return lastSeen.get();
    }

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
     * The flow's own side, contributed under the bean name its side declaration
     * uses — the whole of how {@code Connectors} resolves a connector, and
     * therefore how a test registers one without any deployable stub existing.
     */
    // Deliberately not @Configuration: a static nested @Configuration in the
    // application's own package is a component-scan candidate, so every other
    // test that starts this context would pick it up.
    static class OwnSideBean {

        @Bean(name = OWN_CONNECTOR)
        Connector stubOwnSystem() {
            return new RecordingOwnSide(ownSide);
        }
    }

    /**
     * The own side, plus the one fact D84 needs and no fixture records: the
     * state a counterpart was <em>created</em> in.
     *
     * <p>Without it, "created from the first revision then updated twice" and
     * "created from the last revision then updated twice with the same values"
     * look identical from the outside, and the second is exactly the bug this
     * scenario exists to catch.
     */
    private record RecordingOwnSide(InMemoryConnector delegate) implements Connector {

        @Override
        public String create(org.tasksyncronizer.core.connector.EntityDraft draft) {
            draft.values().stream()
                    .filter(value -> "progress".equals(value.nativeField()))
                    .findFirst()
                    .ifPresent(value -> createdState = value.nativeValue().asText());
            return delegate.create(draft);
        }

        @Override
        public org.tasksyncronizer.core.connector.ConnectorCapabilities capabilities() {
            return delegate.capabilities();
        }

        @Override
        public void checkAccess() {
            delegate.checkAccess();
        }

        @Override
        public org.tasksyncronizer.core.connector.Page<
                org.tasksyncronizer.core.connector.ExternalEntity> listChanged(
                org.tasksyncronizer.core.connector.ScopeDescriptor scope, Instant since,
                java.util.Optional<org.tasksyncronizer.core.connector.PageCursor> cursor) {
            return delegate.listChanged(scope, since, cursor);
        }

        @Override
        public org.tasksyncronizer.core.connector.Page<String> listIds(
                org.tasksyncronizer.core.connector.ScopeDescriptor scope,
                java.util.Optional<org.tasksyncronizer.core.connector.PageCursor> cursor) {
            return delegate.listIds(scope, cursor);
        }

        @Override
        public java.util.Optional<org.tasksyncronizer.core.connector.ExternalEntity> get(String id) {
            return delegate.get(id);
        }

        @Override
        public void update(String id, EntityPatch patch) {
            delegate.update(id, patch);
        }

        @Override
        public void delete(String id) {
            delegate.delete(id);
        }

        @Override
        public org.tasksyncronizer.core.connector.AttachmentContent downloadAttachment(String attachmentId) {
            return delegate.downloadAttachment(attachmentId);
        }

        @Override
        public org.tasksyncronizer.core.connector.AttachmentRef uploadAttachment(
                String entityId, org.tasksyncronizer.core.connector.AttachmentUpload upload) {
            return delegate.uploadAttachment(entityId, upload);
        }

        @Override
        public org.tasksyncronizer.core.connector.CommentPresence commentPresence(
                org.tasksyncronizer.core.connector.ExternalEntity entity) {
            return delegate.commentPresence(entity);
        }

        @Override
        public java.util.List<org.tasksyncronizer.core.connector.ExternalComment> listComments(
                String entityId) {
            return delegate.listComments(entityId);
        }

        @Override
        public org.tasksyncronizer.core.connector.ExternalComment addComment(
                String entityId, org.tasksyncronizer.core.connector.CommentDraft draft) {
            return delegate.addComment(entityId, draft);
        }

        // Delegated like every other method, and worth saying why: capabilities()
        // is delegated too, so a wrapper that let these two fall through to
        // Connector's throwing defaults would declare supportsRevisions and then
        // raise from the methods that declaration is about — a mismatch created
        // by the wrapper alone (D83).
        @Override
        public List<org.tasksyncronizer.core.connector.RevisionRef> listRevisions(
                String id, java.util.Optional<String> sinceRevision) {
            return delegate.listRevisions(id, sinceRevision);
        }

        @Override
        public org.tasksyncronizer.core.connector.ExternalEntity getAtRevision(
                String id, String revision) {
            return delegate.getAtRevision(id, revision);
        }
    }
}
