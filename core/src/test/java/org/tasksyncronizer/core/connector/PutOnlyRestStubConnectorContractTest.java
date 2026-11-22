package org.tasksyncronizer.core.connector;

import com.fasterxml.jackson.databind.JsonNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.urlMatching;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The contract suite run against D108's <em>other</em> sanctioned write path: a
 * connector that declares {@code supportsPartialUpdate: false} and therefore
 * PUTs a whole resource it read first.
 *
 * <p>Running the suite twice, once per write path, is the point. Every check in
 * it is meant to hold for any compliant connector, and a check that quietly
 * assumed patch semantics — no PUT ever, a removal named in the request body —
 * would fail a correct whole-resource connector while looking like a real
 * contract violation. Only a subject of this shape can tell the two apart.
 */
class PutOnlyRestStubConnectorContractTest extends ConnectorContractTestSuite {

    /** The WireMock scenario that makes a deletion of {@code OPS-1} stick. */
    private static final String DELETION = "OPS-1 is deleted";
    private static final String GONE = "gone";

    private static final String ENTITY = """
            {"id": "OPS-1", "updatedAt": "2026-01-01T00:00:00Z", "deleted": false, "etag": "etag-7",
             "fields": {"summary": "an issue", "status": "open", "issuelinks": ["OPS-4"]}}""";

    private WireMockServer externalSystem;

    /** A second system that refuses every creation it is sent (CONN-26). */
    private WireMockServer refusingCreation;

    @BeforeEach
    void startExternalSystem() {
        externalSystem = new WireMockServer(options().dynamicPort());
        externalSystem.start();

        refusingCreation = new WireMockServer(options().dynamicPort());
        refusingCreation.start();
        refusingCreation.stubFor(post(urlPathEqualTo("/api/issue"))
                .willReturn(aResponse().withStatus(400)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"message\": \"summary must not be empty\"}")));

        externalSystem.stubFor(get(urlPathEqualTo("/api/whoami"))
                .willReturn(okJson("{\"user\": \"the-integration-account\"}")));
        externalSystem.stubFor(get(urlPathEqualTo("/api/issue")).willReturn(okJson("""
                {"items": [{"id": "OPS-1", "updatedAt": "2026-01-01T00:00:00Z",
                            "fields": {"summary": "an issue"}}]}""")));
        externalSystem.stubFor(get(urlPathEqualTo("/api/issue/ids"))
                .willReturn(okJson("{\"ids\": [\"OPS-1\"]}")));
        externalSystem.stubFor(get(urlPathEqualTo("/api/issue/OPS-1")).willReturn(okJson(ENTITY)));
        externalSystem.stubFor(post(urlPathEqualTo("/api/issue")).willReturn(okJson("{\"id\": \"OPS-2\"}")));
        externalSystem.stubFor(put(urlPathMatching("/api/issue/[^/]+")).willReturn(okJson("{}")));
        externalSystem.stubFor(delete(urlPathMatching("/api/issue/[^/]+"))
                .willReturn(aResponse().withStatus(204)));

        // A deletion this system actually performs, so that "write to an
        // identifier that was deleted" is a state this fixture can be put into
        // (CONN-23.3). Without it the stub serves a deleted entity exactly as it
        // serves a live one, and the read this write path starts with would find
        // it there.
        externalSystem.stubFor(delete(urlPathEqualTo("/api/issue/OPS-1"))
                .inScenario(DELETION).whenScenarioStateIs(STARTED)
                .willSetStateTo(GONE)
                .willReturn(aResponse().withStatus(204)));
        externalSystem.stubFor(any(urlPathEqualTo("/api/issue/OPS-1"))
                .inScenario(DELETION).whenScenarioStateIs(GONE)
                .willReturn(aResponse().withStatus(404)));

        externalSystem.stubFor(any(urlMatching("/api/issue/(?!ids).*"))
                .atPriority(10)
                .willReturn(aResponse().withStatus(404)));
    }

    @AfterEach
    void stopExternalSystem() {
        externalSystem.stop();
        refusingCreation.stop();
    }

    @Override
    protected Connector connectorRefusingCreation() {
        return new PutOnlyRestStubConnector(refusingCreation.baseUrl());
    }

    @Override
    protected ConnectorUnderTest connectorUnderTest() {
        externalSystem.resetRequests();
        return new ConnectorUnderTest(
                new PutOnlyRestStubConnector(externalSystem.baseUrl()),
                ScopeDescriptor.of(MAPPER.createObjectNode().put("project", "OPS")),
                "OPS-1",
                // Canonical name first, then what this system calls the field.
                // They differ on purpose: a suite that could not tell them apart
                // would pass a connector still addressing fields by canonical
                // name (CONN-10.3). "description" is the second address the same
                // canonical field may arrive under (CONN-10.4).
                MappedTestField.of("title", "summary", "description"),
                MappedTestField.of("related", "issuelinks"));
    }

    @Override
    protected List<WriteRequest> writeRequestsIssued() {
        return externalSystem.getAllServeEvents().stream()
                .map(ServeEvent::getRequest)
                .map(request -> new WriteRequest(
                        request.getMethod().getName(), request.getUrl(), parse(request.getBodyAsString())))
                .toList();
    }

    /**
     * The suite establishes that a whole-resource write is allowed here; this
     * establishes it is being done the way D108 requires — the version read is
     * sent back as the write's precondition, so a third party's change lands as
     * a rejection rather than as a silent overwrite.
     */
    @Test
    void theWholeResourceWriteCarriesTheVersionItRead() {
        ConnectorUnderTest subject = connectorUnderTest();

        subject.connector().update("OPS-1", new EntityPatch(List.of(new CanonFieldChange.ResolvedValue(
                "title", "summary", FieldKind.SCALAR, MAPPER.getNodeFactory().textNode("renamed")))));

        assertThat(writeRequestsIssued())
                .filteredOn(write -> write.method().equals("PUT"))
                .singleElement()
                .satisfies(write -> {
                    assertThat(write.body().path("etag").asText()).isEqualTo("etag-7");
                    assertThat(write.body().path("fields").path("summary").asText())
                            .as("written under the native name, not the canonical one")
                            .isEqualTo("renamed");
                    assertThat(write.body().path("fields").has("title")).isFalse();
                    assertThat(write.body().path("fields").path("status").asText())
                            .as("a whole-resource write must carry back the fields this flow does not map")
                            .isEqualTo("open");
                });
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
