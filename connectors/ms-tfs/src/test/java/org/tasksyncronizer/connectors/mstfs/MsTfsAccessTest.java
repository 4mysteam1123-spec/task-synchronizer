package org.tasksyncronizer.connectors.mstfs;

import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.TransientConnectorException;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * TFS-22: what {@code checkAccess} asks the collection, and what it makes of
 * the answer.
 *
 * <p>The endpoint is the collection's own {@code connectionData} — what it says
 * about itself and about the caller it authenticated. A work item would be
 * worse: it can be deleted, and its team project can be deleted with it
 * (TFS-21), so an absence would read as an absence of access. Anything keyed by
 * a selection is out of reach entirely, since this method is given none.
 *
 * <p><b>The shape of that response is transcribed, not observed</b> — no live
 * run ever captured it. The module README's observed/transcribed table says so.
 */
class MsTfsAccessTest extends MsTfsTestBase {

    private static final Instant NOON = Instant.parse("2026-08-20T12:00:00Z");

    @Test
    @DisplayName("TFS-22.1: an accepted credential is one request, to neither a work item nor a project")
    void anAcceptedCredentialPassesWithoutTouchingAWorkItem() {
        tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "a bug"));

        assertThatCode(() -> connector(10).checkAccess()).doesNotThrowAnyException();

        List<String> paths = issued().stream()
                .map(request -> request.getUrl().split("\\?", 2)[0])
                .toList();
        assertThat(paths)
                .as("the check has to reach the collection; an answer from the connector's own state"
                        + " would succeed against a server that is down (CONN-22.1)")
                .containsExactly("/_apis/connectionData");
    }

    @Test
    @DisplayName("TFS-22.1: the request carries the credential the connector works with")
    void theRequestIsAuthenticated() {
        connector(10).checkAccess();

        assertThat(issued())
                .singleElement()
                .satisfies(request -> assertThat(request.getHeader("Authorization"))
                        .as("an unauthenticated request would satisfy \"the server answered\" and prove"
                                + " nothing about access")
                        .startsWith("Basic "));
    }

    @Test
    @DisplayName("TFS-22.2: a refusal under a status that is not 401 is still a refusal")
    void aRefusalArrivingAsA404IsNotReadAsSuccess() {
        // The collision TFS-15.5 is about, at its worst point: read as anything
        // but a refusal here, checkAccess would not merely miss it — it would
        // confirm an access that does not exist, and the activation would report
        // a flow ready whose every tick then fails.
        tfs.failNextResponse(404, recorded("errors/unauthenticated-401-sign-in-page.html"),
                Map.of("Content-Type", "text/html; charset=utf-8"));

        assertThatThrownBy(() -> connector(10).checkAccess())
                .isInstanceOf(ConnectorException.class)
                .isNotInstanceOf(TransientConnectorException.class)
                .hasMessageContaining("unauthenticated");
    }

    @Test
    @DisplayName("TFS-22.2: a 401 is a refusal too, and carries no credential into its message")
    void aRejectedCredentialIsNonTransientAndLeaksNothing() {
        tfs.failNextResponse(401, recorded("errors/rejected-credential-401.json"), Map.of());

        assertThatThrownBy(() -> connector(10).checkAccess())
                .isInstanceOf(ConnectorException.class)
                .isNotInstanceOf(TransientConnectorException.class)
                .satisfies(failure -> {
                    for (Throwable link = failure; link != null; link = link.getCause()) {
                        assertThat(String.valueOf(link.getMessage()))
                                .doesNotContain(FAKE_PAT);
                    }
                });
    }

    @Test
    @DisplayName("TFS-22.2: a 200 naming the anonymous identity is a refusal, not an accepted credential")
    void anAnonymousIdentityIsNotReadAsSuccess() {
        // The endpoint belongs to the Location service and answers a caller it
        // authenticated as nobody: 200, well-formed, and `authenticatedUser` the
        // all-zeros identity. It is what a proxy stripping the Authorization
        // header, or a deployment whose token was never set, looks like from
        // here — and it is the one refusal that arrives without a refusing
        // status, so nothing above this method could catch it.
        tfs.failNextResponse(200, connectionDataFor(MsTfsConnector.ANONYMOUS_IDENTITY),
                Map.of("Content-Type", "application/json"));

        assertThatThrownBy(() -> connector(10).checkAccess())
                .as("read as success, this confirms access that does not exist: the activation reports"
                        + " the flow ready and every read and write of it then runs unauthenticated")
                .isInstanceOf(ConnectorException.class)
                .isNotInstanceOf(TransientConnectorException.class)
                .hasMessageContaining("credential");
    }

    @Test
    @DisplayName("TFS-22.2: a 200 naming no caller at all is the same refusal")
    void anAnswerWithoutAnIdentityIsNotReadAsSuccess() {
        tfs.failNextResponse(200, "{\"instanceId\":\"6f9b8e28-0000-4a44-9a2b-1a1f0d0f0001\"}",
                Map.of("Content-Type", "application/json"));

        assertThatThrownBy(() -> connector(10).checkAccess())
                .isInstanceOf(ConnectorException.class)
                .isNotInstanceOf(TransientConnectorException.class)
                .hasMessageContaining("credential");
    }

    @Test
    @DisplayName("TFS-22.2: neither refusal carries the credential into its message")
    void theRefusalOfAnAnonymousAnswerLeaksNothing() {
        tfs.failNextResponse(200, connectionDataFor(MsTfsConnector.ANONYMOUS_IDENTITY),
                Map.of("Content-Type", "application/json"));

        assertThatThrownBy(() -> connector(10).checkAccess())
                .satisfies(failure -> {
                    for (Throwable link = failure; link != null; link = link.getCause()) {
                        assertThat(String.valueOf(link.getMessage())).doesNotContain(FAKE_PAT);
                    }
                });
    }

    @Test
    @DisplayName("TFS-22.1: a named caller is what this check lets through")
    void anIdentifiedCallerPasses() {
        // The premise the two refusals rest on, asserted rather than assumed: an
        // identity that is somebody passes. Without it the check could be
        // turning every answer down and the refusals above would still pass —
        // and every activation against a healthy collection would fail.
        tfs.failNextResponse(200, connectionDataFor("3c1f0d0f-0000-4a44-9a2b-6f9b8e280003"),
                Map.of("Content-Type", "application/json"));

        assertThatCode(() -> connector(10).checkAccess()).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("TFS-22.3: a server reporting itself unavailable is transient instead")
    void anUnavailableServerIsTransient() {
        tfs.failNextResponse(503, error("VssServiceUnavailableException",
                "TF400733: The request has been cancelled: the service is temporarily unavailable."),
                Map.of("Content-Type", "application/json"));

        assertThatThrownBy(() -> connector(10).checkAccess())
                .as("the two are told apart by the retry tiers: one is worth repeating and one is not")
                .isInstanceOf(TransientConnectorException.class);
    }

    /** A {@code connectionData} answer naming {@code identity} as the caller. */
    private static String connectionDataFor(String identity) {
        return "{\"instanceId\":\"6f9b8e28-0000-4a44-9a2b-1a1f0d0f0001\","
                + "\"authenticatedUser\":{\"id\":\"" + identity + "\","
                + "\"providerDisplayName\":\"Anonymous\"}}";
    }

    /** An error body in the shape TFS serves one. */
    private static String error(String typeKey, String message) {
        return "{\"$id\":\"1\",\"innerException\":null,\"message\":\"" + message + "\","
                + "\"typeName\":\"Microsoft.TeamFoundation." + typeKey + "\","
                + "\"typeKey\":\"" + typeKey + "\",\"errorCode\":0,\"eventId\":3200}";
    }

    private List<LoggedRequest> issued() {
        return wireMock.getAllServeEvents().stream().map(ServeEvent::getRequest).toList();
    }
}
