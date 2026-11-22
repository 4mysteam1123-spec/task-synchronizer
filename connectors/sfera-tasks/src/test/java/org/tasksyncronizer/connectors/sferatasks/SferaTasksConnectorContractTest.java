package org.tasksyncronizer.connectors.sferatasks;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.tasksyncronizer.core.connector.ConnectorContractTestSuite;
import org.tasksyncronizer.core.connector.ExternalApiGuard;
import org.tasksyncronizer.core.connector.ScopeDescriptor;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Task 6.1: the compliance suite, run against this connector over its real
 * transport, with <b>no suite check overridden, skipped or weakened</b> — and
 * one stand-down in the <em>fixture</em>, named here so an audit of D8
 * compliance does not have to find it further down the file.
 *
 * <p>{@link #connectorUnderTest()} calls {@code stub.acceptAnyCreation()}, so
 * every creation check below runs against a sferaTasks that accepts a body the
 * running instance refuses with a {@code 400}. The reasoning is at that call
 * and it is the suite's own: it creates with the single field it was handed and
 * states outright that it checks nothing about an external system's semantics.
 * The requirement itself — {@code name}, {@code type}, {@code area} and
 * {@code priority} on every creation (D-SF16) — is exercised by
 * {@link SferaTasksWriteTest}, where it belongs. What this class establishes is
 * therefore contract compliance, not that the fixture refuses everything the
 * instance refuses.
 *
 * <p>The suite is mostly prohibitions — no full-entity overwrite (D99), no enum
 * or user resolution (D104), no reading the current link set to compute a delta
 * (D117), no credential-shaped field reaching the core (D90, D91) — and most of
 * them are invisible from what the connector returns. They are checked against
 * the requests it issued, which is why the sferaTasks stub is hosted by WireMock
 * rather than run standalone: the journal <em>is</em> the evidence.
 */
class SferaTasksConnectorContractTest extends ConnectorContractTestSuite {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SEEDED_ID = "PPTS-1";

    /** A child {@link #SEEDED_ID} carries, which the D117 check removes. */
    private static final String SEEDED_CHILD = "PPTS-17";

    private SferaTasksStub stub;
    private WireMockServer wireMock;

    /** A sferaTasks that takes a comment write and never answers it (CONN-25.4). */
    private WireMockServer silentOnCommentWrites;

    @BeforeEach
    void startSferaTasks() {
        stub = new SferaTasksStub();
        wireMock = SferaTasksStub.startServing(stub);
        silentOnCommentWrites = new WireMockServer(
                com.github.tomakehurst.wiremock.core.WireMockConfiguration.options().dynamicPort());
        silentOnCommentWrites.start();
        silentOnCommentWrites.stubFor(com.github.tomakehurst.wiremock.client.WireMock
                .patch(com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching("/api/v1/entities/.*"))
                .willReturn(com.github.tomakehurst.wiremock.client.WireMock.aResponse()
                        .withFault(com.github.tomakehurst.wiremock.http.Fault.CONNECTION_RESET_BY_PEER)));
    }

    /** A second sferaTasks that enforces what a creation requires (CONN-26). */
    private WireMockServer refusingCreation;

    @AfterEach
    void stopSferaTasks() {
        wireMock.stop();
        silentOnCommentWrites.stop();
        if (refusingCreation != null) {
            refusingCreation.stop();
        }
    }

    /**
     * The same connector against a sferaTasks that still demands its four
     * creation fields — the subject above stands that down so the suite can
     * drive the contract — and so refuses the suite's one-field draft the way
     * the running instance does (`recorded/write/create-name-and-type-only-400.json`).
     */
    @Override
    protected org.tasksyncronizer.core.connector.Connector connectorRefusingCreation() {
        refusingCreation = SferaTasksStub.startServing(new SferaTasksStub());
        return new SferaTasksConnector(
                SferaTasksSettings.from(Map.of(
                        SferaTasksSettings.BASE_URL_VARIABLE, refusingCreation.baseUrl(),
                        SferaTasksSettings.TOKEN_VARIABLE, "test-only-bearer-token")::get),
                ExternalApiGuard.unrestricted("sfera-tasks-refusing"),
                10);
    }

    /**
     * The same connector against a system that takes the write and answers
     * nothing.
     *
     * <p>Its guard is one that <b>would</b> retry — the unrestricted guard the
     * ordinary subject carries is configured with a single attempt, so the
     * check would pass against a connector routing the write through the
     * retrying call and prove nothing (CONN-25.4).
     */
    @Override
    protected java.util.Optional<org.tasksyncronizer.core.connector.Connector>
            connectorWhoseCommentWriteNeverAnswers() {

        silentOnCommentWrites.resetRequests();
        return java.util.Optional.of(new SferaTasksConnector(
                SferaTasksSettings.from(Map.of(
                        SferaTasksSettings.BASE_URL_VARIABLE, silentOnCommentWrites.baseUrl(),
                        SferaTasksSettings.TOKEN_VARIABLE, "test-only-bearer-token")::get),
                ExternalApiGuard.of("sfera-tasks-silent",
                        org.tasksyncronizer.core.connector.ExternalApiGuardSettings.builder()
                                .requestsPerPeriod(1000)
                                .period(java.time.Duration.ofSeconds(1))
                                .initialBackoff(java.time.Duration.ofMillis(5))
                                .maxAttempts(3)
                                .circuitBreakerWindow(100)
                                .build()),
                10));
    }

    /**
     * A child the seeded entity really has, for the D117 check to remove
     * (CONN-20.4).
     *
     * <p>Declared for the same reason an API removing a link by its position
     * declares one: this system removes a link with a call of its own,
     * addressed by an identifier that exists only in what was read, so asking
     * it to remove a target the entity does not carry is a request the
     * connector correctly never makes — nothing to observe, and a check
     * confined to a body would pass a connector that removed nothing at all.
     * Naming a real child makes the same check stricter: the removal has to
     * actually happen.
     */
    @Override
    protected String existingLinkTargetToRemove() {
        return SEEDED_CHILD;
    }

    @Override
    protected ConnectorUnderTest connectorUnderTest() {
        if (stub.entity(SEEDED_ID).isEmpty()) {
            stub.seed(SEEDED_ID, Instant.parse("2026-08-19T10:00:00Z"),
                    Map.of("name", "a seeded task", "description", "open"));
        }
        if (!stub.holdsLink(SEEDED_ID, "children", new TextNode(SEEDED_CHILD))) {
            // Re-seeded per call rather than once: a check that removes it runs
            // beside checks that do not, and "since this call" is what the
            // fixture means everywhere else too.
            stub.seedLink(SEEDED_ID, "children", new TextNode(SEEDED_CHILD));
        }
        // The suite creates with the one field it was handed, and states
        // outright that it checks nothing about an external system's semantics
        // — "whether a Jira transition is legal, whether a CRM requires an
        // owner — those are that connector's own tests". sferaTasks demands four
        // fields on creation (D-SF16), which SferaTasksWriteTest exercises; the
        // fixture stands that requirement down here so the suite can drive the
        // contract rather than the system's validation rules.
        stub.acceptAnyCreation();
        // "Since this call" is what writeRequestsIssued() means, and seeding
        // goes through the store rather than over HTTP, so nothing the fixture
        // did is in the journal either way.
        wireMock.resetRequests();

        return new ConnectorUnderTest(
                new SferaTasksConnector(
                        SferaTasksSettings.from(Map.of(
                                SferaTasksSettings.BASE_URL_VARIABLE, wireMock.baseUrl(),
                                SferaTasksSettings.TOKEN_VARIABLE, "test-only-bearer-token")::get),
                        ExternalApiGuard.unrestricted("sfera-tasks"),
                        10),
                // A side that declares no selection: the empty descriptor, which
                // means the whole side and is what every flow handed this
                // connector before selections could be written (D-SF13).
                ScopeDescriptor.everything(),
                SEEDED_ID,
                // The canonical name a flow gives the field, and what sferaTasks
                // calls it. They are unrelated on purpose: the connector writes
                // the name the change carries and derives nothing (CONN-10.3).
                MappedTestField.of("title", "name", "description"),
                MappedTestField.of("child_tasks", "children"));
    }

    @Override
    protected List<WriteRequest> writeRequestsIssued() {
        if (!silentOnCommentWrites.getAllServeEvents().isEmpty()) {
            // The CONN-25.4 check drives the silent system and counts what left
            // this process; every other check drives the one that answers.
            return silentOnCommentWrites.getAllServeEvents().stream()
                    .map(ServeEvent::getRequest)
                    .map(SferaTasksConnectorContractTest::asWriteRequest)
                    .toList();
        }
        return wireMock.getAllServeEvents().stream()
                .map(ServeEvent::getRequest)
                .map(SferaTasksConnectorContractTest::asWriteRequest)
                .toList();
    }

    private static WriteRequest asWriteRequest(LoggedRequest request) {
        return new WriteRequest(
                request.getMethod().getName(),
                request.getUrl().split("\\?", 2)[0],
                parse(request.getBodyAsString()));
    }

    private static JsonNode parse(String body) {
        if (body == null || body.isBlank()) {
            return JSON.createObjectNode();
        }
        try {
            return JSON.readTree(body);
        } catch (IOException e) {
            return JSON.createObjectNode();
        }
    }
}
