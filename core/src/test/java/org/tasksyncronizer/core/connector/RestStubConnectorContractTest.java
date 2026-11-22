package org.tasksyncronizer.core.connector;

import com.fasterxml.jackson.databind.JsonNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlMatching;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED;

/**
 * Runs the reusable contract suite (task 9.1) against a real connector over
 * HTTP — which is also task 3.7: "never a full-entity overwrite" is a claim
 * about the request that leaves the process, and only a wire-level subject can
 * substantiate it.
 *
 * <p>It doubles as the suite's own regression test: if a future edit makes one
 * of the suite's checks vacuous, this is where that shows up.
 */
class RestStubConnectorContractTest extends ConnectorContractTestSuite {

    /** The WireMock scenario that makes a deletion of {@code OPS-1} stick. */
    private static final String DELETION = "OPS-1 is deleted";
    private static final String GONE = "gone";

    /** The scenario that makes a written comment come back from the read (CMT-6.3). */
    private static final String COMMENTS = "OPS-2 has been commented on";
    private static final String COMMENTED = "commented";

    /** A second system that takes a comment write and never answers it (CONN-25.4). */
    private WireMockServer silentOnCommentWrites;

    private static final String ENTITY = """
            {"id": "OPS-1", "updatedAt": "2026-01-01T00:00:00Z", "deleted": false,
             "fields": {"summary": "an issue", "status": "open"}}""";

    private WireMockServer externalSystem;

    @BeforeEach
    void startExternalSystem() {
        externalSystem = new WireMockServer(options().dynamicPort());
        externalSystem.start();

        externalSystem.stubFor(get(urlPathEqualTo("/api/whoami"))
                .willReturn(okJson("{\"user\": \"the-integration-account\"}")));
        externalSystem.stubFor(get(urlPathEqualTo("/api/issue")).willReturn(okJson("""
                {"items": [{"id": "OPS-1", "updatedAt": "2026-01-01T00:00:00Z",
                            "fields": {"summary": "an issue"}}],
                 "nextCursor": null}""")));
        externalSystem.stubFor(get(urlPathEqualTo("/api/issue/ids"))
                .willReturn(okJson("{\"ids\": [\"OPS-1\"], \"nextCursor\": null}")));
        externalSystem.stubFor(get(urlPathEqualTo("/api/issue/OPS-1")).willReturn(okJson(ENTITY)));

        // Revision history (D83). Three stubs in priority order, because the
        // interesting part of the contract is what happens to `since`: it is
        // honoured for an anchor this system holds, and refused — not silently
        // widened back to full history — for one it does not.
        externalSystem.stubFor(get(urlPathEqualTo("/api/issue/OPS-1/revisions"))
                .withQueryParam("since", equalTo("r1"))
                .atPriority(1)
                .willReturn(okJson("""
                        {"revisions": [{"revision": "r2", "changedAt": "2026-01-01T00:00:00Z"}]}""")));
        externalSystem.stubFor(get(urlPathEqualTo("/api/issue/OPS-1/revisions"))
                .withQueryParam("since", matching(".*"))
                .atPriority(2)
                .willReturn(aResponse().withStatus(404)));
        externalSystem.stubFor(get(urlPathEqualTo("/api/issue/OPS-1/revisions"))
                .atPriority(3)
                .willReturn(okJson("""
                        {"revisions": [{"revision": "r1", "changedAt": "2025-12-31T09:00:00Z"},
                                       {"revision": "r2", "changedAt": "2026-01-01T00:00:00Z"}]}""")));
        externalSystem.stubFor(get(urlPathEqualTo("/api/issue/OPS-1/revisions/r1")).willReturn(okJson("""
                {"id": "OPS-1", "updatedAt": "2025-12-31T09:00:00Z", "deleted": false,
                 "fields": {"summary": "an issue", "status": "new",
                            "revisionAuthor": "kim", "revisionChangedAt": "2025-12-31T09:00:00Z"}}""")));
        externalSystem.stubFor(get(urlPathEqualTo("/api/issue/OPS-1/revisions/r2")).willReturn(okJson("""
                {"id": "OPS-1", "updatedAt": "2026-01-01T00:00:00Z", "deleted": false,
                 "fields": {"summary": "an issue", "status": "open",
                            "revisionAuthor": "sasha", "revisionChangedAt": "2026-01-01T00:00:00Z"}}""")));
        externalSystem.stubFor(post(urlPathEqualTo("/api/issue"))
                .willReturn(okJson("{\"id\": \"OPS-2\"}")));
        // Only an issue this system has. A PATCH matcher covering every id
        // would answer 200 to a write aimed at an identifier that is not
        // there — and the check that a connector names that refusal
        // (CONN-23.1) would then be reading a fixture that never refuses.
        externalSystem.stubFor(patch(urlPathMatching("/api/issue/OPS-[^/]+")).willReturn(okJson("{}")));
        externalSystem.stubFor(delete(urlPathMatching("/api/issue/[^/]+")).willReturn(aResponse().withStatus(204)));

        // A deletion this system actually performs, so that "write to an
        // identifier that was deleted" is a state this fixture can be put into
        // (CONN-23.3). Without it the stub answers a deleted entity exactly as
        // it answers a live one, and the check would pass on a connector that
        // reads a deletion out of its system and reports one — which is the
        // claim CONN-23 says a connector may not make.
        externalSystem.stubFor(delete(urlPathEqualTo("/api/issue/OPS-1"))
                .inScenario(DELETION).whenScenarioStateIs(STARTED)
                .willSetStateTo(GONE)
                .willReturn(aResponse().withStatus(204)));
        externalSystem.stubFor(any(urlPathEqualTo("/api/issue/OPS-1"))
                .inScenario(DELETION).whenScenarioStateIs(GONE)
                .willReturn(aResponse().withStatus(404)));

        // Attachments, as a store of its own addressed by the id the upload
        // returned (CONN-24): a blob belongs to the system rather than to a
        // record, so the download names no issue.
        externalSystem.stubFor(post(urlPathEqualTo("/api/issue/OPS-1/attachments"))
                .willReturn(okJson("{\"id\": \"att-1\"}")));
        externalSystem.stubFor(get(urlPathEqualTo("/api/attachments/att-1"))
                .willReturn(aResponse().withStatus(200)
                        .withBody("contract-suite attachment payload")));
        // Content this system does not hold is refused, never answered emptily
        // (CONN-24.3).
        externalSystem.stubFor(get(urlPathMatching("/api/attachments/.*"))
                .atPriority(10)
                .willReturn(aResponse().withStatus(404)));

        // Comments, with enough state to tell the one check that matters apart
        // from a fixture that always says yes: the write's identifier has to
        // come back from the read (CMT-6.3), so the read answers nothing until
        // a comment has actually been written.
        externalSystem.stubFor(get(urlPathMatching("/api/issue/[^/]+/comments"))
                .inScenario(COMMENTS).whenScenarioStateIs(STARTED)
                .willReturn(okJson("{\"comments\": []}")));
        externalSystem.stubFor(post(urlPathMatching("/api/issue/[^/]+/comments"))
                .inScenario(COMMENTS).whenScenarioStateIs(STARTED)
                .willSetStateTo(COMMENTED)
                .willReturn(okJson("""
                        {"id": "c-1", "text": "contract-suite comment",
                         "author": "the-integration-account",
                         "createdAt": "2026-01-02T00:00:00Z"}""")));
        externalSystem.stubFor(get(urlPathMatching("/api/issue/[^/]+/comments"))
                .inScenario(COMMENTS).whenScenarioStateIs(COMMENTED)
                .willReturn(okJson("""
                        {"comments": [{"id": "c-1", "text": "contract-suite comment",
                                       "author": "the-integration-account",
                                       "createdAt": "2026-01-02T00:00:00Z"}]}""")));
        // A record with a comment on it reports a count, which is what makes
        // `commentPresence` answerable without a call (CONN-25.1).
        externalSystem.stubFor(get(urlPathEqualTo("/api/issue/OPS-2"))
                .inScenario(COMMENTS).whenScenarioStateIs(COMMENTED)
                .willReturn(okJson("""
                        {"id": "OPS-2", "updatedAt": "2026-01-02T00:00:00Z", "deleted": false,
                         "fields": {"summary": "an issue", "commentCount": 1}}""")));

        // Anything not stubbed above is an entity the external system does not
        // have. 404 rather than WireMock's default, so `get` of an unknown id
        // is the "gone" the contract expects and not a transport failure.
        externalSystem.stubFor(any(urlMatching("/api/issue/(?!ids).*"))
                .atPriority(10)
                .willReturn(aResponse().withStatus(404)));
    }

    /**
     * The system that takes the write and never answers (CONN-25.4): a fault
     * rather than a delay, because what is being checked is how many requests
     * leave this process and a delay would only make the test slow.
     */
    @BeforeEach
    void startTheSystemThatNeverAnswersAComment() {
        silentOnCommentWrites = new WireMockServer(options().dynamicPort());
        silentOnCommentWrites.start();
        silentOnCommentWrites.stubFor(post(urlPathMatching("/api/issue/[^/]+/comments"))
                .willReturn(aResponse().withFault(
                        com.github.tomakehurst.wiremock.http.Fault.CONNECTION_RESET_BY_PEER)));
        // The same second system refuses every creation the way a system refuses
        // one it did not accept (CONN-26): 400, a body naming what is wrong.
        silentOnCommentWrites.stubFor(post(urlPathEqualTo("/api/issue"))
                .willReturn(aResponse().withStatus(400)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"message\": \"summary must not be empty\"}")));
    }

    @Override
    protected Connector connectorRefusingCreation() {
        return new RestStubConnector(silentOnCommentWrites.baseUrl());
    }

    @AfterEach
    void stopExternalSystem() {
        externalSystem.stop();
        silentOnCommentWrites.stop();
    }

    @Override
    protected java.util.Optional<Connector> connectorWhoseCommentWriteNeverAnswers() {
        silentOnCommentWrites.resetRequests();
        // A guard that *would* retry, deliberately: the unrestricted one this
        // module's ordinary subject carries is configured with a single
        // attempt, so the check would pass against a connector routing the
        // write through the retrying call and prove nothing (CONN-25.4).
        return java.util.Optional.of(new RestStubConnector(
                silentOnCommentWrites.baseUrl(),
                ExternalApiGuard.of("rest-stub-silent", ExternalApiGuardSettings.builder()
                        .requestsPerPeriod(1000)
                        .period(java.time.Duration.ofSeconds(1))
                        .initialBackoff(java.time.Duration.ofMillis(5))
                        .maxAttempts(3)
                        .circuitBreakerWindow(100)
                        .build()),
                ConnectorCapabilities.builder()
                        .partialUpdate(PartialUpdateSupport.supported())
                        .supportsIdCursorPagination(true)
                        .build()));
    }

    @Override
    protected ConnectorUnderTest connectorUnderTest() {
        // Resetting the journal here is what makes writeRequestsIssued() mean
        // "since this test's subject was created".
        externalSystem.resetRequests();
        return new ConnectorUnderTest(
                new RestStubConnector(externalSystem.baseUrl()),
                ScopeDescriptor.of(MAPPER.createObjectNode().put("project", "OPS")),
                "OPS-1",
                // The canonical name a flow would give the field, and the names
                // this system knows it by — deliberately different, so the
                // addressing checks have something to tell apart (CONN-10.3),
                // and two of them, so CONN-10.4 has a second address to use.
                MappedTestField.of("title", "summary", "description"),
                MappedTestField.of("related_tasks", "related"));
    }

    @Override
    protected List<WriteRequest> writeRequestsIssued() {
        if (!silentOnCommentWrites.getAllServeEvents().isEmpty()) {
            // The CONN-25.4 check drives the silent system and then counts what
            // left the process; every other check drives the one that answers.
            return silentOnCommentWrites.getAllServeEvents().stream()
                    .map(ServeEvent::getRequest)
                    .map(request -> new WriteRequest(
                            request.getMethod().getName(), request.getUrl(),
                            parse(request.getBodyAsString())))
                    .toList();
        }
        return externalSystem.getAllServeEvents().stream()
                .map(ServeEvent::getRequest)
                .map(request -> new WriteRequest(
                        request.getMethod().getName(), request.getUrl(), parse(request.getBodyAsString())))
                .toList();
    }

    private static JsonNode parse(String body) {
        if (body == null || body.isBlank()) {
            return MAPPER.createObjectNode();
        }
        try {
            return MAPPER.readTree(body);
        } catch (Exception e) {
            return MAPPER.getNodeFactory().textNode(body);
        }
    }

    private static com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder okJson(String body) {
        return aResponse().withStatus(200).withHeader("Content-Type", "application/json").withBody(body);
    }
}
