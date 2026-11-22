package org.tasksyncronizer.core.connector;

import com.fasterxml.jackson.databind.node.TextNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.http.RequestMethod;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.urlMatching;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task 3.7, from both sides. The compliant connector is checked by
 * {@link RestStubConnectorContractTest}; what that cannot show is whether the
 * check would <em>catch</em> anything, and a contract test that no
 * implementation can fail is decoration.
 *
 * <p>So this pairs the compliant connector against a deliberately
 * non-compliant one and asserts they are distinguishable at the wire: the
 * failure D99 describes — unmapped external fields disappearing on every sync
 * cycle — is visible in the request, and the suite's assertion is what sees it.
 */
class FullOverwriteProhibitionTest {

    private WireMockServer externalSystem;

    @BeforeEach
    void startExternalSystem() {
        externalSystem = new WireMockServer(options().dynamicPort());
        externalSystem.start();
        externalSystem.stubFor(any(urlMatching(".*")).willReturn(aResponse()
                .withStatus(200).withHeader("Content-Type", "application/json")
                .withBody("""
                        {"id": "OPS-1", "updatedAt": "2026-01-01T00:00:00Z",
                         "fields": {"summary": "an issue", "externally_owned": "must survive"}}""")));
    }

    @AfterEach
    void stopExternalSystem() {
        externalSystem.stop();
    }

    @Test
    void aCompliantConnectorPatchesOnlyThePatchedField() {
        Connector connector = new RestStubConnector(externalSystem.baseUrl());

        connector.update("OPS-1", new EntityPatch(List.of(new CanonFieldChange.ResolvedValue(
                "title", "summary", FieldKind.SCALAR, new TextNode("new summary")))));

        List<ServeEvent> writes = externalSystem.getAllServeEvents();
        assertThat(writes).singleElement().satisfies(event -> {
            assertThat(event.getRequest().getMethod()).isEqualTo(RequestMethod.PATCH);
            assertThat(event.getRequest().getBodyAsString()).contains("summary", "new summary");
            assertThat(event.getRequest().getBodyAsString())
                    .as("a field outside the flow's mapping is never mentioned, so it cannot be lost")
                    .doesNotContain("externally_owned");
        });
    }

    @Test
    void anOverwritingConnectorIsDistinguishableAtTheWire() {
        Connector overwriting = new OverwritingConnector(externalSystem.baseUrl());

        overwriting.update("OPS-1", new EntityPatch(List.of(new CanonFieldChange.ResolvedValue(
                "title", "summary", FieldKind.SCALAR, new TextNode("new summary")))));

        List<ServeEvent> requests = externalSystem.getAllServeEvents();
        assertThat(requests)
                .as("read-modify-write: the read is the first half of the race D99 forbids")
                .anySatisfy(event -> assertThat(event.getRequest().getMethod()).isEqualTo(RequestMethod.GET));
        assertThat(requests)
                .anySatisfy(event -> assertThat(event.getRequest().getMethod()).isEqualTo(RequestMethod.PUT));
    }

    /**
     * The mistake D99 exists to forbid, written out: read the entity, merge the
     * patch into it, PUT the whole thing back. It looks reasonable and it
     * destroys data — anything the external system gained between the read and
     * the write is gone, and so is any field the flow does not map if the read
     * ever returns a partial view.
     */
    private static final class OverwritingConnector implements Connector {

        private final RestStubConnector delegate;
        private final java.net.http.HttpClient http = java.net.http.HttpClient.newHttpClient();
        private final String baseUrl;

        private OverwritingConnector(String baseUrl) {
            this.baseUrl = baseUrl;
            this.delegate = new RestStubConnector(baseUrl);
        }

        @Override
        public void update(String id, EntityPatch patch) {
            ExternalEntity current = delegate.get(id).orElseThrow();
            com.fasterxml.jackson.databind.node.ObjectNode whole = current.nativePayload().deepCopy();
            patch.changes().forEach(change -> {
                if (change instanceof CanonFieldChange.ResolvedValue value) {
                    whole.set(value.canonField(), value.nativeValue());
                }
            });
            try {
                http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(baseUrl + "/api/issue/" + id))
                                .header("Content-Type", "application/json")
                                .PUT(java.net.http.HttpRequest.BodyPublishers.ofString(whole.toString()))
                                .build(),
                        java.net.http.HttpResponse.BodyHandlers.ofString());
            } catch (Exception e) {
                throw new ConnectorException("PUT failed", e);
            }
        }

        @Override
        public ConnectorCapabilities capabilities() {
            return delegate.capabilities();
        }

        @Override
        public void checkAccess() {
            delegate.checkAccess();
        }

        @Override
        public Page<ExternalEntity> listChanged(ScopeDescriptor scope, java.time.Instant since,
                                                java.util.Optional<PageCursor> cursor) {
            return delegate.listChanged(scope, since, cursor);
        }

        @Override
        public Page<String> listIds(ScopeDescriptor scope, java.util.Optional<PageCursor> cursor) {
            return delegate.listIds(scope, cursor);
        }

        @Override
        public java.util.Optional<ExternalEntity> get(String id) {
            return delegate.get(id);
        }

        @Override
        public String create(EntityDraft draft) {
            return delegate.create(draft);
        }

        @Override
        public void delete(String id) {
            delegate.delete(id);
        }

        @Override
        public AttachmentContent downloadAttachment(String attachmentId) {
            return delegate.downloadAttachment(attachmentId);
        }

        @Override
        public AttachmentRef uploadAttachment(String entityId, AttachmentUpload upload) {
            return delegate.uploadAttachment(entityId, upload);
        }

        @Override
        public CommentPresence commentPresence(ExternalEntity entity) {
            return delegate.commentPresence(entity);
        }

        @Override
        public java.util.List<ExternalComment> listComments(String entityId) {
            return delegate.listComments(entityId);
        }

        @Override
        public ExternalComment addComment(String entityId, CommentDraft draft) {
            return delegate.addComment(entityId, draft);
        }

    }
}
