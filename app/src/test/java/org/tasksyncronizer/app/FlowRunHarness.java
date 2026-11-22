package org.tasksyncronizer.app;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import org.jooq.DSLContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.tasksyncronizer.connectors.mstfs.MsTfsSettings;
import org.tasksyncronizer.connectors.mstfs.MsTfsStub;
import org.tasksyncronizer.core.enumdictionary.ConnectorPair;
import org.tasksyncronizer.core.enumdictionary.EnumDictionaryEntry;
import org.tasksyncronizer.core.enumdictionary.EnumDictionaryService;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairState;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The stand every run of a shipped flow is made on: a database, both connectors
 * behind WireMock, and the deployment properties that make a batch run in
 * seconds rather than in minutes.
 *
 * <p><b>One stand, not one per flow</b> (D-P18). One team project is one flow
 * (D-P4), so there are four of these tests coming, and a stand copied per flow
 * drifts per flow — silently, because each copy goes on passing about a
 * slightly different deployment. An interval changed here reaches every flow's
 * run; changed in a copy, it reaches one and nobody is told about the other
 * three.
 *
 * <p>It carries no {@code @Test} of its own on purpose: what is asserted about
 * a flow belongs either to {@link FlowRunCheck} — the statements every flow of
 * this pair makes — to {@link TypeReadinessTest}, or to the flow's own test. A
 * scenario put here would run for the readiness check too, which is a different
 * claim on a different fixture.
 */
@Testcontainers
abstract class FlowRunHarness {

    @Container
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:16-alpine");

    static final Instant NOON = Instant.parse("2026-08-03T12:00:00Z");

    // ------------------------------------------------- what a flow supplies

    /** The flow's shipped document. */
    abstract ObjectNode document();

    /** The selection label inside that document. */
    abstract String selectionLabel();

    /** The one team project this flow reads. */
    abstract String teamProject();

    /** The area path a seeded work item carries. */
    abstract String areaPath();

    /** The «Сфера» space that area path is expected to resolve to. */
    abstract String spaceCode();

    MsTfsStub tfs;
    SferaTasksApiStub sfera;
    WireMockServer tfsServer;
    WireMockServer sferaServer;
    ConfigurableApplicationContext context;

    @BeforeEach
    void setUp() {
        tfs = new MsTfsStub();
        tfsServer = MsTfsStub.startServing(tfs);

        sfera = new SferaTasksApiStub();
        sferaServer = SferaTasksApiStub.startServing(sfera);
    }

    @AfterEach
    void tearDown() {
        if (context != null) {
            context.close();
            context = null;
        }
        // Before the next test's context comes up: its flows, its scheduled
        // jobs and its pairs would otherwise go on ticking against the stubs
        // built below, addressing this test's records by numbers that restart
        // with every stub.
        TestDatabase.wipe(POSTGRES);
        tfsServer.stop();
        sferaServer.stop();
    }

    /**
     * The correspondences a run needs, TFS value → «Сфера» code.
     *
     * <p>Fixture data of the test, not of the document: every shipped document
     * of this pair declares one inline table — the work item type — and leaves
     * every other correspondence to the connector pair's dictionary, unfilled
     * (TSP-18, TSK-6, D-P12). Where a value has to travel for a claim to be
     * observable, the test that makes the claim puts it there.
     */
    void seedDictionary(Map<String, Map<String, String>> values) {
        ConnectorPair pair = ConnectorPair.of("sferaTasks", "msTfs");
        EnumDictionaryService dictionary = context.getBean(EnumDictionaryService.class);
        values.forEach((canonField, correspondences) -> correspondences.forEach(
                (nativeValue, canonValue) -> dictionary.add(pair, canonField,
                        EnumDictionaryEntry.of(pair, "msTfs", nativeValue, canonValue,
                                canonValue))));
    }

    /** The area correspondence alone — «Сфера» refuses a creation without it. */
    void seedTheAreaTheFixtureCarries() {
        seedDictionary(Map.of("area", Map.of(areaPath(), spaceCode())));
    }

    ObjectNode onlyCreation() {
        assertThat(sfera.creationBodies()).hasSize(1);
        return sfera.creationBodies().get(0);
    }

    List<EntityPair> syncedPairs(UUID flowId) {
        return pairsInState(flowId, PairState.SYNCED);
    }

    List<EntityPair> pairsInState(UUID flowId, PairState state) {
        return new EntityPairRepository()
                .findByState(context.getBean(DSLContext.class), flowId, state);
    }

    /** The TFS side's identifiers, so a pair can be named by the work item behind it. */
    static List<String> externalIdsOf(List<EntityPair> pairs) {
        return pairs.stream().map(pair -> pair.identity().externalIdB()).toList();
    }

    void start() {
        context = new SpringApplicationBuilder(Application.class)
                .web(WebApplicationType.NONE)
                .properties(
                        "spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                        "spring.datasource.username=" + POSTGRES.getUsername(),
                        "spring.datasource.password=" + POSTGRES.getPassword(),
                        MsTfsSettings.COLLECTION_URL_VARIABLE + "=" + tfsServer.baseUrl(),
                        MsTfsSettings.PAT_VARIABLE + "=test-only-personal-access-token",
                        "SFERA_TASKS_BASE_URL=" + sferaServer.baseUrl(),
                        "SFERA_TASKS_TOKEN=test-only-bearer-token",
                        // The schedule decides when a batch runs; waiting on the
                        // outcome is Awaitility's job in the tests.
                        "tasksyncronizer.activation.initial-load-interval=PT1S",
                        // Steady state on the same footing as the backfill. At
                        // the one-minute default the first poll of «Сфера»
                        // lands within a whisker of the awaits, which is a
                        // flake rather than a check.
                        "tasksyncronizer.activation.poll-merge-interval=PT1S",
                        "tasksyncronizer.orchestration.polling-interval=200ms")
                .run();
    }
}
