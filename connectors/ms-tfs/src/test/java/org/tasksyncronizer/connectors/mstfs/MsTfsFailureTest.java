package org.tasksyncronizer.connectors.mstfs;

import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.CircuitOpenException;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.ExternalApiGuard;
import org.tasksyncronizer.core.connector.ExternalApiGuardSettings;
import org.tasksyncronizer.core.connector.TransientConnectorException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.as;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Task 9: which failures a retry could plausibly fix — <b>every branch driven
 * by a real error body</b>, because the classification is built on what the
 * server said rather than on a status the client library does not keep (D19,
 * D35, D-T13, TFS-15).
 */
class MsTfsFailureTest extends MsTfsTestBase {

    private static final Instant NOON = Instant.parse("2026-08-20T12:00:00Z");

    /** An error body in the shape TFS serves one. */
    private static String error(String typeKey, String message) {
        return "{\"$id\":\"1\",\"innerException\":null,\"message\":\"" + message + "\","
                + "\"typeName\":\"Microsoft.TeamFoundation." + typeKey + "\","
                + "\"typeKey\":\"" + typeKey + "\",\"errorCode\":0,\"eventId\":3200}";
    }

    private static final Map<String, String> JSON = Map.of("Content-Type", "application/json");

    @Test
    @DisplayName("TFS-15.1: a server reporting its own unavailability is transient")
    void serviceUnavailableIsTransient() {
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "a bug"));
        var connector = connector(10);
        tfs.failNextResponse(503, error("VssServiceUnavailableException",
                "TF400733: The request has been cancelled: the service is temporarily unavailable."), JSON);

        assertThatThrownBy(() -> connector.get(String.valueOf(id)))
                .isInstanceOf(TransientConnectorException.class);
    }

    @Test
    @DisplayName("TFS-15.1: throttling is transient")
    void throttlingIsTransient() {
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "a bug"));
        var connector = connector(10);
        tfs.failNextResponse(429, error("VssRequestThrottledException",
                "TF400733: The request has been throttled; retry after the interval given."), JSON);

        assertThatThrownBy(() -> connector.get(String.valueOf(id)))
                .isInstanceOf(TransientConnectorException.class);
    }

    @Test
    @DisplayName("TFS-15.1: a connection this connector cannot make is transient, judged by type and not by text")
    void aDeadServerIsTransient() {
        var connector = connector(10);
        wireMock.stop();

        assertThatThrownBy(() -> connector.get("101"))
                .as("a dropped connection and a connect timeout are the one part of this classification"
                        + " that does not rest on a string the server chose")
                .isInstanceOf(TransientConnectorException.class);
    }

    @Test
    @DisplayName("TFS-15.2: a work item rule refusal is non-transient and names the invalid field")
    void aRuleRefusalIsNonTransient() {
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "a bug", "System.State", "New"));
        tfs.enforceStateTransitions();
        var connector = connector(10);

        assertThatThrownBy(() -> connector.update(String.valueOf(id), new org.tasksyncronizer.core.connector
                .EntityPatch(List.of(new org.tasksyncronizer.core.connector.CanonFieldChange.ResolvedValue(
                        "state", "System.State",
                        org.tasksyncronizer.core.connector.FieldKind.ENUM,
                        com.fasterxml.jackson.databind.node.TextNode.valueOf("Closed"))))))
                .isInstanceOf(ConnectorException.class)
                .isNotInstanceOf(TransientConnectorException.class)
                .as("during a revision replay this message is the only report an operator gets of why"
                        + " the history stopped where it did (D111, D114)")
                .hasMessageContaining("System.State")
                .hasMessageContaining("TransitionNotAllowed");
    }

    @Test
    @DisplayName("TFS-15.2: a refused credential is non-transient — retrying a revoked token forever reports nothing")
    void aRefusedCredentialIsNonTransient() {
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "a bug"));
        var connector = connector(10);
        tfs.failNextResponse(401, "", Map.of("Content-Type", "text/plain"));

        assertThatThrownBy(() -> connector.get(String.valueOf(id)))
                .isInstanceOf(ConnectorException.class)
                .isNotInstanceOf(TransientConnectorException.class);
    }

    @Test
    @DisplayName("TFS-15.5: the sign-in page reaching the classifier is a named failure, never an absent work item")
    void theAnonymousSignInPageIsNotAbsence() {
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "a bug that is very much there"));
        var connector = connector(10);
        // A 404, and the status is the point. On a 401 the client library
        // builds its own exception and throws TFS's body away, so the code
        // inside the body never reaches classification at all. It reaches it
        // under any other error status — which is what a gateway or an SSO proxy
        // in front of TFS answers an unauthenticated request with, and what TFS
        // itself answers for a resource an anonymous caller may not even see.
        // 404 is then the exact collision: the status that means "no such work
        // item" carrying a body that means "you are not signed in". That is the
        // path on which `tf400813` among the absence markers turned a live
        // collection into an empty one (D-T17).
        tfs.failNextResponse(404, recorded("errors/unauthenticated-401-sign-in-page.html"),
                Map.of("Content-Type", "text/html; charset=utf-8"));

        assertThatThrownBy(() -> connector.get(String.valueOf(id)))
                .as("read as absence this answers empty for every work item behind that gateway, and the"
                        + " capability that detects deletions would carry it to the other side of the"
                        + " flow — with no exception raised and no retry spent")
                .isInstanceOf(ConnectorException.class)
                .isNotInstanceOf(TransientConnectorException.class)
                .as("and it names itself: a truncated secret or a lost header is an ordinary deployment"
                        + " accident, and the operator has to be able to read which one it was")
                .hasMessageContaining("unauthenticated");
        assertThat(tfs.item(id)).as("nothing has happened to the work item").isPresent();
    }

    @Test
    @DisplayName("TFS-15.5: the refusal's message is a sentence, not the sign-in page it arrived in")
    void aRefusalDoesNotCarryTheWholeSignInPageIntoItsMessage() {
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "a bug"));
        var connector = connector(10);
        String signInPage = recorded("errors/unauthenticated-401-sign-in-page.html");
        tfs.failNextResponse(404, signInPage, Map.of("Content-Type", "text/html; charset=utf-8"));

        assertThatThrownBy(() -> connector.get(String.valueOf(id)))
                .isInstanceOf(ConnectorException.class)
                .extracting(Throwable::getMessage, as(InstanceOfAssertFactories.STRING))
                .as("this message is what D111 and D114 report on and what goes into a log line, once"
                        + " per failing pair. The page is %d bytes; a batch of pairs failing behind the"
                        + " same gateway would be megabytes of markup where a sentence was intended",
                        signInPage.length())
                .hasSizeLessThan(signInPage.length() / 10)
                .as("and it still says what happened — the body was never what carried that")
                .contains("unauthenticated");
    }

    @Test
    @DisplayName("TFS-15.5: a 401 is a named failure too, though the library answers it before the body is read")
    void aRefusalOfTheCredentialNamesItself() {
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "a bug"));
        var connector = connector(10);
        tfs.failNextResponse(401, recorded("errors/unauthenticated-401-sign-in-page.html"),
                Map.of("Content-Type", "text/html; charset=utf-8"));

        assertThatThrownBy(() -> connector.get(String.valueOf(id)))
                .isInstanceOf(ConnectorException.class)
                .isNotInstanceOf(TransientConnectorException.class)
                .hasMessageContaining("unauthenticated");
    }

    @Test
    @DisplayName("TFS-15.5: an unauthenticated listing raises rather than reporting a page with nothing on it")
    void anUnauthenticatedListingIsNotAnEmptyPage() {
        tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "a bug"));
        var connector = connector(10);
        tfs.failNextResponse(404, recorded("errors/unauthenticated-401-sign-in-page.html"),
                Map.of("Content-Type", "text/html; charset=utf-8"));

        assertThatThrownBy(() -> connector.listChanged(scope(PROJECT), Instant.EPOCH, Optional.empty()))
                .as("an empty page reads as \"nothing changed\", so the flow stops while believing itself"
                        + " healthy — quieter than the get case and worse for it")
                .isInstanceOf(ConnectorException.class);
    }

    @Test
    @DisplayName("TFS-19: the collection's JSON refusal to an anonymous request carries a byte-order mark, and the library cannot read it")
    void theAnonymousJsonRefusalCarriesAByteOrderMark() {
        String body = recorded("errors/unauthenticated-401.json");
        assertThat(body.charAt(0))
                .as("observed: this one error body — and no other the collection serves — begins with"
                        + " U+FEFF. Recorded because it is why the code inside it never reaches"
                        + " classification: the library's parser refuses the body first")
                .isEqualTo('\uFEFF');

        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "a bug"));
        var connector = connector(10);
        tfs.failNextResponse(404, body, JSON);

        assertThatThrownBy(() -> connector.get(String.valueOf(id)))
                .as("whatever the reason, it must not come out as an absent work item")
                .isInstanceOf(ConnectorException.class)
                .isNotInstanceOf(TransientConnectorException.class);
    }

    @Test
    @DisplayName("TFS-15.5: a deletion refused as unauthenticated does not report a deletion that never happened")
    void anUnauthenticatedDeletionDoesNotFinishQuietly() {
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "a bug nobody deleted"));
        var connector = connector(10);
        tfs.failNextResponse(404, recorded("errors/unauthenticated-401-sign-in-page.html"),
                Map.of("Content-Type", "text/html; charset=utf-8"));

        assertThatThrownBy(() -> connector.delete(String.valueOf(id)))
                .as("delete swallows an absence because a retried tick would do the same (D4) — so the"
                        + " same misreading that emptied get here returns success for a work item still"
                        + " sitting in the collection, and the flow records it deleted on both sides")
                .isInstanceOf(ConnectorException.class);
        assertThat(tfs.item(id)).as("still there, which is the whole complaint").isPresent();
    }

    @Test
    @DisplayName("TFS-15.6: a token the server parsed and rejected is a failure too, though its refusal looks nothing alike")
    void aRejectedCredentialOfTheRightShapeIsNotAbsence() {
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "a bug"));
        var connector = connector(10);
        // Empty. An expired or revoked token names nothing at all, which is why
        // this case was already classified correctly while the anonymous one was
        // not — it reaches the unrecognized default, and that default is
        // non-transient.
        tfs.failNextResponse(401, recorded("errors/rejected-credential-401.json"),
                Map.of("Content-Type", "text/plain"));

        assertThatThrownBy(() -> connector.get(String.valueOf(id)))
                .isInstanceOf(ConnectorException.class)
                .isNotInstanceOf(TransientConnectorException.class);
    }

    @Test
    @DisplayName("TFS-21.1: a work item whose team project was deleted refuses a single read, and that is a failure")
    void aWorkItemOfADeletedProjectRaisesRatherThanReadingAsAbsent() {
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "a bug in a deleted project"));
        var connector = connector(10);
        tfs.failNextResponse(404, recorded("errors/project-not-found-404.json"), JSON);

        assertThatThrownBy(() -> connector.get(String.valueOf(id)))
                .as("it comes back in every listing and hydrates in every batch read, so reporting it"
                        + " deleted would carry a deletion of a record that never went anywhere; a noisy"
                        + " failure is fixed by an operator, a false deletion by a restore")
                .isInstanceOf(ConnectorException.class)
                .isNotInstanceOf(TransientConnectorException.class);
    }

    @Test
    @DisplayName("TFS-21.2: the other 404 — no such work item — is absence, as it always was")
    void aWorkItemThatDoesNotExistStillReadsAsAbsent() {
        var connector = connector(10);
        tfs.failNextResponse(404, recorded("errors/work-item-not-found-404.json"), JSON);

        assertThat(connector.get("2147483000"))
                .as("the two refusals share a status code and differ only in the error type TFS named,"
                        + " so this is what keeps the distinction from being a coincidence")
                .isEmpty();
    }

    @Test
    @DisplayName("TFS-15.3: a failure this classification does not recognize is non-transient")
    void anUnrecognizedFailureIsNonTransient() {
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "a bug"));
        var connector = connector(10);
        tfs.failNextResponse(500, error("SomeExceptionNobodyHasSeenBefore",
                "An error nobody wrote a branch for."), JSON);

        assertThatThrownBy(() -> connector.get(String.valueOf(id)))
                .as("retrying what will not get better costs the rate budget and reports nothing;"
                        + " reporting what a retry would have fixed costs one operator glance")
                .isInstanceOf(ConnectorException.class)
                .isNotInstanceOf(TransientConnectorException.class);
    }

    @Test
    @DisplayName("TFS-7.1/TFS-13.1: absence is not a failure at all")
    void absenceIsNotAFailure() {
        var connector = connector(10);

        assertThat(connector.get("999999")).isEmpty();
        assertThatCode(() -> connector.delete("999999")).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("TFS-13.2: a deletion refused for any other reason raises rather than reporting a deletion that did not happen")
    void aRefusedDeletionRaises() {
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "a bug"));
        var connector = connector(10);
        tfs.failNextResponse(403, error("PermissionDeniedException",
                "TF401019: You do not have permission to delete this work item."), JSON);

        assertThatThrownBy(() -> connector.delete(String.valueOf(id)))
                .as("a quiet success would tell the platform the work item is gone while it is still"
                        + " there, and the next reconciliation reads that as a deletion on the other side")
                .isInstanceOf(ConnectorException.class);
        assertThat(tfs.item(id)).isPresent();
    }

    @Test
    @DisplayName("D90: no failure message carries the personal access token")
    void noFailureMessageCarriesTheToken() {
        var connector = connector(10);
        tfs.failNextResponse(500, error("SomethingBroke", "TFS fell over."), JSON);

        assertThatThrownBy(() -> connector.get("101"))
                .satisfies(failure -> {
                    for (Throwable current = failure; current != null; current = current.getCause()) {
                        assertThat(String.valueOf(current.getMessage())).doesNotContain(FAKE_PAT);
                    }
                });
    }

    @Test
    @DisplayName("9.4: one connector attempt is several requests on the wire, because the library retries underneath")
    void theLibraryRetriesUnderneathTheGuard() {
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "a bug"));
        var connector = connector(10);
        // A Retry-After is what the library's own retry layer keys on, and it
        // cannot be switched off: the guard's budget is set knowing that.
        tfs.failNextResponse(503, error("VssServiceUnavailableException", "Temporarily unavailable."),
                Map.of("Content-Type", "application/json", "Retry-After", "0"));
        wireMock.resetRequests();

        connector.get(String.valueOf(id));

        assertThat(wireMock.getAllServeEvents())
                .as("the platform saw one call; the wire saw the refusal and then the retry")
                .hasSizeGreaterThan(1);
    }

    @Test
    @DisplayName("TFS-15.4: an open circuit fails immediately rather than holding the flow's lock waiting")
    void anOpenCircuitFailsImmediately() {
        ExternalApiGuard guard = ExternalApiGuard.of(MsTfsStub.NAME, ExternalApiGuardSettings.builder()
                .maxAttempts(1)
                .circuitBreakerWindow(2)
                .failureRateThresholdPercent(50)
                .circuitOpenDuration(Duration.ofMinutes(5))
                .build());
        var connector = new MsTfsConnector(settings(), guard, 10);
        wireMock.stop();

        for (int attempt = 0; attempt < 2; attempt++) {
            assertThatThrownBy(() -> connector.get("101")).isInstanceOf(ConnectorException.class);
        }

        assertThatThrownBy(() -> connector.get("101"))
                .as("a tick that slept out the breaker's window would hold the flow's advisory lock"
                        + " doing nothing (D34)")
                .isInstanceOf(CircuitOpenException.class);
    }

    @Test
    @DisplayName("TFS-16.1: two concurrent calls through one connector share no state")
    void concurrentCallsShareNoState() throws Exception {
        int firstTarget = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "first target"));
        int secondTarget = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "second target"));
        int reader = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "read me"));
        int writer = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "written to"));
        tfs.link(writer, "System.LinkTypes.Related", firstTarget);
        tfs.link(writer, "System.LinkTypes.Related", secondTarget);
        var connector = connector(10);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> reading = pool.submit(() -> {
                for (int index = 0; index < 20; index++) {
                    assertThat(connector.get(String.valueOf(reader))).isPresent();
                    connector.listChanged(scope(PROJECT), Instant.EPOCH, Optional.empty());
                }
                return null;
            });
            Future<?> writing = pool.submit(() -> {
                connector.update(String.valueOf(writer), new org.tasksyncronizer.core.connector.EntityPatch(
                        List.of(new org.tasksyncronizer.core.connector.CanonFieldChange.LinkSetChange(
                                "related", "System.LinkTypes.Related",
                                List.of(),
                                List.of(com.fasterxml.jackson.databind.node.TextNode
                                        .valueOf(String.valueOf(firstTarget)))))));
                connector.update(String.valueOf(writer), new org.tasksyncronizer.core.connector.EntityPatch(
                        List.of(new org.tasksyncronizer.core.connector.CanonFieldChange.LinkSetChange(
                                "related", "System.LinkTypes.Related",
                                List.of(),
                                List.of(com.fasterxml.jackson.databind.node.TextNode
                                        .valueOf(String.valueOf(secondTarget)))))));
                return null;
            });
            reading.get(60, TimeUnit.SECONDS);
            writing.get(60, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        assertThat(tfs.relationsOf(writer))
                .as("the second removal's position is not the one the first call read; a cached read"
                        + " would have removed the wrong relation or nothing at all")
                .isEmpty();
    }
}
