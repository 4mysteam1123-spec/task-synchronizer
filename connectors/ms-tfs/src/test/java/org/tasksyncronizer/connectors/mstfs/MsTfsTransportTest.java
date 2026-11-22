package org.tasksyncronizer.connectors.mstfs;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.Page;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * TFS-18.3: the transport this connector chose, asserted on the bytes rather
 * than read off its own Javadoc.
 *
 * <p>The library offers typed builders for these same resources, and they
 * resolve their paths from the server: two {@code OPTIONS} negotiations, cached
 * process-wide. Choosing the generic request instead is what keeps every path
 * the compliance suite sees a function of this connector (TFS-1.2) and keeps
 * the connector free of state shared between calls (TFS-16) — but the choice is
 * invisible in a return value, so it is checked here, where a later refactor
 * back onto a builder fails instead of silently reintroducing both.
 */
class MsTfsTransportTest extends MsTfsTestBase {

    private static final Instant NOON = Instant.parse("2026-08-20T12:00:00Z");

    @Test
    @DisplayName("TFS-18.3: every request pins the api-version itself")
    void everyRequestPinsTheApiVersion() {
        tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "bug"));
        MsTfsConnector connector = connector(10);

        Page<ExternalEntity> page = connector.listChanged(scope(PROJECT), Instant.EPOCH, Optional.empty());
        connector.get(page.items().get(0).id());
        connector.checkAccess();

        List<LoggedRequest> issued = issuedRequests();
        assertThat(issued).as("the calls above have to reach the collection over HTTP").isNotEmpty();
        assertThat(issued)
                .as("a request without api-version is one the server answers by its own default, "
                        + "which is the negotiation this connector exists to avoid")
                .allSatisfy(request -> assertThat(request.getUrl()).contains("api-version="));
    }

    @Test
    @DisplayName("TFS-18.3: no request negotiates resource areas or route templates")
    void nothingNegotiatesRouteTemplates() {
        tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "bug"));
        MsTfsConnector connector = connector(10);

        connector.listChanged(scope(PROJECT), Instant.EPOCH, Optional.empty());

        List<LoggedRequest> issued = issuedRequests();
        // noneSatisfy passes on an empty list, and an enumeration that issued
        // nothing would prove nothing about how its path was composed.
        assertThat(issued).as("the enumeration has to reach the collection over HTTP").isNotEmpty();
        assertThat(issued)
                .as("an OPTIONS handshake means a typed builder is composing the path, so what the "
                        + "compliance suite observes stops being this connector's own doing")
                .noneSatisfy(request -> assertThat(request.getMethod().getName()).isEqualTo("OPTIONS"));
    }

    @Test
    @DisplayName("D-T24: what a redirect to another origin does to the credential — measured, not assumed")
    void aCrossOriginRedirectDropsTheCredential() {
        // One of the ways a request arrives at TFS unauthenticated is a
        // redirect, and the library follows them (`followRedirects(NORMAL)`)
        // while MsTfsWire pins only the HTTP version. Whether the header
        // survives is a property of the JDK client underneath, so it is
        // established here rather than reasoned about: the answer decides
        // whether the redirect policy has to be pinned the way HTTP/1.1 is.
        WireMockServer elsewhere = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        elsewhere.start();
        try {
            elsewhere.stubFor(WireMock.any(WireMock.anyUrl())
                    .willReturn(WireMock.okJson("{\"count\":0,\"value\":[]}")));
            tfs.failNextResponse(302, "", Map.of("Location", elsewhere.baseUrl() + "/_apis/connectionData"));

            // Refused, and that is the measurement's own conclusion arriving as
            // behaviour: the other origin is not this collection, it answers
            // something that names no caller, and `checkAccess` will not call
            // that an accepted credential (TFS-22.2). Caught rather than
            // asserted away, because what this test is about is the header
            // journal below — the refusal is checked in MsTfsAccessTest, on the
            // answer shape rather than on the route to it.
            assertThatThrownBy(() -> connector(10).checkAccess())
                    .as("a request that arrived somewhere else, unauthenticated, must not come back"
                            + " as access this deployment has")
                    .isInstanceOf(ConnectorException.class);

            // The control, without which the assertion below is vacuous: if the
            // library never sent an Authorization header in the first place,
            // "absent after the redirect" would say nothing at all.
            assertThat(issuedRequests())
                    .as("the request that was redirected did carry the credential")
                    .anySatisfy(request ->
                            assertThat(request.getHeader("Authorization")).startsWith("Basic "));

            List<LoggedRequest> followed = elsewhere.getAllServeEvents().stream()
                    .map(ServeEvent::getRequest).toList();
            assertThat(followed)
                    .as("the client followed the redirect at all — if it stopped following them this"
                            + " whole concern would be moot, and that too is worth failing on")
                    .isNotEmpty();
            assertThat(followed)
                    .as("MEASURED on this JDK: the Authorization header does NOT survive a redirect to"
                            + " another origin. So a TFS behind something that redirects across hosts"
                            + " receives an anonymous request, and what comes back is the refusal"
                            + " TFS-15.5 is about — which is exactly why that refusal must never be"
                            + " classified as an absent work item. The connector needs no redirect"
                            + " policy of its own for this: dropping the credential is the safe"
                            + " direction, and it is the JDK's default rather than something this"
                            + " module set.")
                    .allSatisfy(request -> assertThat(request.getHeader("Authorization")).isNull());
        } finally {
            elsewhere.stop();
        }
    }

    @Test
    @DisplayName("D-T24: a redirect within the same origin keeps the credential — which is why no policy is pinned")
    void aSameOriginRedirectKeepsTheCredential() {
        // The other half of the measurement, and the half that settles what to
        // do about it. Pinning `followRedirects(NEVER)` would turn a silently
        // anonymous request into a loud one — but it would also break a
        // collection that legitimately redirects within itself, and this shows
        // such a redirect works and stays authenticated. So the default is left
        // alone: it keeps what should work working, and the one case it makes
        // anonymous is now classified as an authentication refusal rather than
        // as an absent work item (TFS-15.5).
        // The redirect target is marked so the request that *followed* it can be
        // picked out by name. Asserting on the last request of the journal
        // instead would have read the redirected request rather than the one
        // that followed it, and that one carries the header unconditionally
        // because the connector sets it. The measurement would then hold
        // whether or not the JDK kept the credential, which is the one thing it
        // is here to find out.
        String followed = "/_apis/connectionData?api-version=" + MsTfsWire.API_VERSION + "&followed=true";
        tfs.failNextResponse(302, "", Map.of("Location", wireMock.baseUrl() + followed));

        connector(10).checkAccess();

        List<LoggedRequest> afterTheRedirect = issuedRequests().stream()
                .filter(request -> request.getUrl().contains("followed=true"))
                .toList();
        assertThat(afterTheRedirect)
                .as("the redirect was followed back into the same collection")
                .hasSize(1);
        assertThat(afterTheRedirect.get(0).getHeader("Authorization"))
                .as("MEASURED: same scheme, host and port — the credential survives")
                .startsWith("Basic ");
    }

    private List<LoggedRequest> issuedRequests() {
        return wireMock.getAllServeEvents().stream().map(ServeEvent::getRequest).toList();
    }
}
