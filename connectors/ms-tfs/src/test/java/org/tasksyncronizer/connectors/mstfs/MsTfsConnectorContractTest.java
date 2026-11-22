package org.tasksyncronizer.connectors.mstfs;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.tasksyncronizer.core.connector.CanonFieldChange;
import org.tasksyncronizer.core.connector.ConnectorContractTestSuite;
import org.tasksyncronizer.core.connector.ExternalApiGuard;
import org.tasksyncronizer.core.connector.FieldKind;
import org.tasksyncronizer.core.connector.ScopeDescriptor;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Task 10.1: the compliance suite, run against this connector over its real
 * transport, with <b>no check overridden, skipped or weakened</b> — including
 * the revision block, which no connector had ever executed before, because none
 * had ever declared the capability that opts into it (D83).
 *
 * <p>Two things about the fixture are named here rather than left to be found
 * further down the file:
 *
 * <ul>
 *   <li><b>The seeded work item carries three revisions.</b> The revision block
 *       needs at least two — a single-revision entity cannot show whether
 *       history is ordered or whether an anchor narrows anything — and three
 *       makes "narrows or returns everything" a distinguishable answer.</li>
 *   <li><b>Two field names are cleared of the credential heuristic</b>
 *       ({@link #fieldNamesClearedOfLookingLikeCredentials()}). They are
 *       ordinary business fields of a TFS collection whose names contain the
 *       words "secret" and "certificate", carried by the seeded work item; the
 *       alternative ways of getting the check green — dropping them from the
 *       record, or overriding the check here — both make the fixture or the
 *       check less true rather than more.</li>
 * </ul>
 *
 * <p>The suite is mostly prohibitions — no full-entity overwrite (D99), no enum
 * or user resolution (D104), no reading the current link set to compute a delta
 * (D117), no credential-shaped field reaching the core (D90, D91) — and most of
 * them are invisible from what the connector returns. They are checked against
 * the requests it issued, which is why TFS is hosted by WireMock rather than run
 * standalone: <b>the journal is the evidence</b>, and it holds the bytes the
 * client library actually sent (TFS-1.2).
 */
class MsTfsConnectorContractTest extends ConnectorContractTestSuite {

    /**
     * Ordinary business fields of a TFS collection whose names trip the D91
     * heuristic, cleared by name because a human read them (D91,
     * {@code SecretFieldGuard}).
     *
     * <p>{@code KL.UserSecretStorage} names the storage a work item's secrets
     * are <em>kept in</em> — a location, not a credential. {@code
     * KL.CertificateStartDate} is a date. Neither can carry credential material:
     * one is a reference to a store, the other is a timestamp.
     */
    static final Set<String> BUSINESS_FIELDS_THAT_LOOK_LIKE_CREDENTIALS =
            Set.of("KL.UserSecretStorage", "KL.CertificateStartDate");

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PROJECT = "Contoso";

    private MsTfsStub tfs;
    private WireMockServer wireMock;
    /**
     * A second collection, whose every answer is the refusal TFS gives an
     * unauthenticated request — built by {@link #refusingCollection()} on the
     * first check that asks for it, and by none of the others.
     */
    private WireMockServer refusing;
    /** A collection that answers the work item and never answers its comment write (CONN-25.4). */
    private WireMockServer silentOnCommentWrites;
    /** A collection that refuses every creation by the rules of its work item type (CONN-26). */
    private WireMockServer refusingCreation;
    private String seededId;
    private String relatedId;

    @BeforeEach
    void startTfs() {
        tfs = new MsTfsStub();
        wireMock = MsTfsStub.startServing(tfs);

        // The two business fields whose names trip the D91 heuristic go onto
        // the seeded work item, because the check that reads them reads a
        // record's native payload. See
        // MsTfsStub#businessFieldsThatLookLikeCredentials.
        Map<String, Object> fields = new java.util.LinkedHashMap<>(Map.of(
                "System.Title", "a seeded work item",
                "System.State", "New",
                "Microsoft.VSTS.Scheduling.FinishDate", "2026-09-01T00:00:00Z"));
        fields.putAll(MsTfsStub.businessFieldsThatLookLikeCredentials());
        int id = tfs.seed(PROJECT, "Bug", Instant.parse("2026-08-19T10:00:00Z"), fields);
        // The revision block needs a history to enumerate; a single-revision
        // work item cannot show whether it is ordered or narrowed.
        tfs.revise(id, Instant.parse("2026-08-19T11:00:00Z"), Map.of("System.State", "Active"));
        tfs.revise(id, Instant.parse("2026-08-19T12:00:00Z"), Map.of("System.State", "Resolved"));
        // A relation to remove, for the D117 check.
        int related = tfs.seed(PROJECT, "Bug", Instant.parse("2026-08-19T09:00:00Z"),
                Map.of("System.Title", "the related one"));
        tfs.link(id, "System.LinkTypes.Related", related);
        seededId = String.valueOf(id);
        relatedId = String.valueOf(related);
    }

    @AfterEach
    void stopTfs() {
        // In a finally, because a throw out of the first would otherwise leak
        // the second server and its port for the rest of the run — every
        // remaining check of a ~30-check suite.
        try {
            wireMock.stop();
        } finally {
            try {
                if (refusing != null) {
                    refusing.stop();
                }
            } finally {
                try {
                    if (silentOnCommentWrites != null) {
                        silentOnCommentWrites.stop();
                    }
                } finally {
                    if (refusingCreation != null) {
                        refusingCreation.stop();
                    }
                }
            }
        }
    }

    /**
     * The same connector against a collection that answers the address lookup
     * and then takes the comment write without ever answering it (CONN-25.4).
     *
     * <p>The work item read has to succeed: the comment resource wants the team
     * project in its path, so a fixture that refused everything would fail
     * before the write and the check would be reading its own fixture.
     *
     * <p>Its guard is one that <b>would</b> retry — the unrestricted guard the
     * ordinary subject carries has a single attempt, so the check would pass
     * against a connector routing the write through the retrying call and prove
     * nothing.
     */
    @Override
    protected Optional<org.tasksyncronizer.core.connector.Connector>
            connectorWhoseCommentWriteNeverAnswers() {

        if (silentOnCommentWrites == null) {
            silentOnCommentWrites = new WireMockServer(WireMockConfiguration.options().dynamicPort());
            silentOnCommentWrites.start();
            silentOnCommentWrites.stubFor(WireMock.post(
                            WireMock.urlPathMatching("/[^/]+/_apis/wit/workItems/\\d+/comments"))
                    .willReturn(WireMock.aResponse()
                            .withFault(com.github.tomakehurst.wiremock.http.Fault.CONNECTION_RESET_BY_PEER)));
            silentOnCommentWrites.stubFor(WireMock.get(
                            WireMock.urlPathMatching("/_apis/wit/workitems/\\d+"))
                    .willReturn(WireMock.aResponse().withStatus(200)
                            .withHeader("Content-Type", "application/json")
                            .withBody("{\"id\": " + seededId + ", \"fields\": {\"System.TeamProject\": \""
                                    + PROJECT + "\"}}")));
        }
        silentOnCommentWrites.resetRequests();
        return Optional.of(new MsTfsConnector(
                MsTfsSettings.from(Map.of(
                        MsTfsSettings.COLLECTION_URL_VARIABLE, silentOnCommentWrites.baseUrl(),
                        MsTfsSettings.PAT_VARIABLE, "test-only-personal-access-token")::get),
                ExternalApiGuard.of("ms-tfs-silent",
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
     * The refusing collection, started on demand.
     *
     * <p>Three of this suite's checks need it — CONN-21.1, CONN-21.2 and
     * CONN-22.2, which runs on this same declaration point rather than on one
     * of its own — and the rest do not. Started from {@code @BeforeEach} it
     * bound a port and started Jetty ahead of every inherited check, and ~28 of
     * those servers answered nothing.
     */
    private String refusingCollection() {
        if (refusing == null) {
            refusing = new WireMockServer(WireMockConfiguration.options().dynamicPort());
            refusing.start();
            // The collection's own answer to a request it read as unauthenticated,
            // under the status that makes it dangerous: 404 is what "no such work
            // item" also arrives as, so this is the exact collision CONN-21 is
            // about. Served for every request, because the point is that the
            // refusal does not depend on what was asked for.
            refusing.stubFor(WireMock.any(WireMock.anyUrl()).willReturn(WireMock.aResponse()
                    .withStatus(404)
                    .withHeader("Content-Type", "text/html; charset=utf-8")
                    .withBody(recorded("errors/unauthenticated-401-sign-in-page.html"))));
        }
        return refusing.baseUrl();
    }

    /**
     * TFS does distinguish this refusal, so this connector declares it and the
     * suite runs CONN-21 against it (CONN-21.3 leaves a connector that declares
     * nothing neither passed nor failed).
     *
     * <p>The body is the collection's own, out of the recorded set — a
     * hand-written one would check that the classifier agrees with whoever
     * wrote the test.
     */
    @Override
    protected Optional<RefusedConnector> connectorRefusingAnUnauthenticatedRequest() {
        return Optional.of(new RefusedConnector(
                new MsTfsConnector(
                        MsTfsSettings.from(Map.of(
                                MsTfsSettings.COLLECTION_URL_VARIABLE, refusingCollection(),
                                MsTfsSettings.PAT_VARIABLE, "test-only-personal-access-token")::get),
                        ExternalApiGuard.unrestricted(MsTfsStub.NAME),
                        10),
                scope(),
                // Seeded in the real fixture above, so a `get` answering empty
                // here is the misreading rather than the truth.
                seededId));
    }

    /**
     * The same connector against a collection refusing every creation by a
     * rule of the work item type — the {@code RuleValidationException} TFS
     * answers a missing required field with (CONN-26, TFS-24).
     *
     * <p><b>Transcribed, not recorded</b>: the live run only read, because
     * creating work items in somebody else's collection leaves them there
     * (TFS-19). The module's README says so beside the classification.
     */
    @Override
    protected org.tasksyncronizer.core.connector.Connector connectorRefusingCreation() {
        refusingCreation = new WireMockServer(
                com.github.tomakehurst.wiremock.core.WireMockConfiguration.options().dynamicPort());
        refusingCreation.start();
        refusingCreation.stubFor(com.github.tomakehurst.wiremock.client.WireMock
                .post(com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching(".*/_apis/wit/workitems/.*"))
                .willReturn(com.github.tomakehurst.wiremock.client.WireMock.aResponse()
                        .withStatus(400)
                        .withHeader("Content-Type", "application/json; charset=utf-8")
                        .withBody("""
                                {"$id":"1","innerException":null,\
                                "message":"TF401320: Rule Error for field Title. Error code: Required, InvalidEmpty.",\
                                "typeName":"Microsoft.TeamFoundation.WorkItemTracking.Server.RuleValidationException, \
                                Microsoft.TeamFoundation.WorkItemTracking.Server",\
                                "typeKey":"RuleValidationException","errorCode":0,"eventId":3200}""")));
        return new MsTfsConnector(
                MsTfsSettings.from(Map.of(
                        MsTfsSettings.COLLECTION_URL_VARIABLE, refusingCreation.baseUrl(),
                        MsTfsSettings.PAT_VARIABLE, "test-only-personal-access-token")::get),
                ExternalApiGuard.unrestricted(MsTfsStub.NAME),
                10);
    }

    /** A response body the real collection served (TFS-19). */
    private static String recorded(String response) {
        try (InputStream stream = MsTfsConnectorContractTest.class.getClassLoader()
                .getResourceAsStream("recorded/" + response)) {
            if (stream == null) {
                throw new IllegalStateException("missing recorded response: " + response);
            }
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    protected Set<String> fieldNamesClearedOfLookingLikeCredentials() {
        return BUSINESS_FIELDS_THAT_LOOK_LIKE_CREDENTIALS;
    }

    /**
     * The three values TFS will not create a work item without — its type, the
     * team project it belongs to, and a title.
     *
     * <p>All three arrive as mapped fields under TFS's own names for them
     * (TFS-8): there is nothing else to take the first two from, since
     * {@code create} is handed no scope and the selection label names a
     * selection rather than a type. Declared here rather than stood down in the
     * fixture, so the fixture keeps refusing what a running collection refuses
     * and the suite still drives the contract rather than the system's rules.
     */
    @Override
    protected List<CanonFieldChange.ResolvedValue> valuesEveryCreationRequires() {
        return List.of(
                new CanonFieldChange.ResolvedValue("work_item_type",
                        MsTfsConnector.WORK_ITEM_TYPE_FIELD, FieldKind.SCALAR, new TextNode("Bug")),
                new CanonFieldChange.ResolvedValue("team_project",
                        MsTfsConnector.TEAM_PROJECT_FIELD, FieldKind.SCALAR, new TextNode(PROJECT)),
                new CanonFieldChange.ResolvedValue("title",
                        "System.Title", FieldKind.SCALAR, new TextNode("created by the contract suite")));
    }

    /**
     * The relation seeded onto the work item above. TFS removes a relation by
     * its position rather than by its target, so the connector has to find it
     * before it can remove it — handed a target that is not there, the only
     * correct behaviour is to report nothing to remove, which is unobservable.
     */
    @Override
    protected String existingLinkTargetToRemove() {
        return relatedId;
    }

    @Override
    protected ConnectorUnderTest connectorUnderTest() {
        // "Since this call" is what writeRequestsIssued() means, and seeding
        // goes through the store rather than over HTTP, so nothing the fixture
        // did is in the journal either way.
        wireMock.resetRequests();

        return new ConnectorUnderTest(
                new MsTfsConnector(
                        MsTfsSettings.from(Map.of(
                                MsTfsSettings.COLLECTION_URL_VARIABLE, wireMock.baseUrl(),
                                MsTfsSettings.PAT_VARIABLE, "test-only-personal-access-token")::get),
                        ExternalApiGuard.unrestricted(MsTfsStub.NAME),
                        10),
                scope(),
                seededId,
                // The canonical name a flow gives the field, and the two
                // reference names TFS knows it by. Two, because one canonical
                // concept living in different fields on different work item
                // types is ordinary in TFS rather than exotic — which is what
                // CONN-10.4 checks (MAP-19).
                MappedTestField.of("due_date",
                        "Microsoft.VSTS.Scheduling.FinishDate",
                        "Microsoft.VSTS.Scheduling.TargetDate"),
                MappedTestField.of("related_items", "System.LinkTypes.Related"));
    }

    /**
     * The suite creates with the one field it was handed plus this scope's own
     * required values, because TFS demands a work item type and a team project
     * on every creation and both arrive as mapped fields (TFS-8). The suite
     * states outright that it checks nothing about an external system's
     * semantics, so the two are supplied through the draft the same way a
     * flow's mapping supplies them.
     */
    private ScopeDescriptor scope() {
        return ScopeDescriptor.of(JSON.createObjectNode().put("teamProject", PROJECT));
    }

    @Override
    protected List<WriteRequest> writeRequestsIssued() {
        if (silentOnCommentWrites != null && !silentOnCommentWrites.getAllServeEvents().isEmpty()) {
            // The CONN-25.4 check drives the silent collection and counts what
            // left this process; every other check drives the one that answers.
            return silentOnCommentWrites.getAllServeEvents().stream()
                    .map(ServeEvent::getRequest)
                    .map(MsTfsConnectorContractTest::asWriteRequest)
                    .toList();
        }
        return wireMock.getAllServeEvents().stream()
                .map(ServeEvent::getRequest)
                .map(MsTfsConnectorContractTest::asWriteRequest)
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
