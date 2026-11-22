package org.tasksyncronizer.connectors.sferatasks;

import com.fasterxml.jackson.databind.node.TextNode;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.CanonFieldChange;
import org.tasksyncronizer.core.connector.EntityDraft;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.FieldKind;
import org.tasksyncronizer.core.connector.SecretFieldGuard;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Task 3.5: the credential goes on the request and nowhere else (N10, D90, D91).
 *
 * <p>Everything a connector returns reaches the canonical snapshot,
 * {@code operation_log} and {@code sync_incident}, which N8 exposes to operators
 * as plain SQL with no access control of its own. There is no later checkpoint
 * that would catch a token that got that far.
 */
class SferaTasksCredentialTest extends SferaTasksTestBase {

    private static final Instant T1 = Instant.parse("2026-08-19T10:00:01Z");

    @Test
    void theTokenTravelsAsAnAuthorizationHeaderAndNowhereElse() {
        stub.seed("PPTS-1", T1, Map.of("name", "a task"));

        connector(10).get("PPTS-1");

        List<LoggedRequest> issued = requestsIssued();
        assertThat(issued).isNotEmpty();
        assertThat(issued).allSatisfy(request -> {
            assertThat(request.getHeader("Authorization")).isEqualTo("Bearer " + FAKE_TOKEN);
            assertThat(request.getUrl())
                    .as("a token in a query string is a token in every access log between here and there")
                    .doesNotContain(FAKE_TOKEN);
            assertThat(request.getBodyAsString()).doesNotContain(FAKE_TOKEN);
        });
    }

    @Test
    void nothingTheConnectorReturnsCarriesTheToken() {
        stub.seed("PPTS-1", T1, Map.of("name", "a task"));

        ExternalEntity entity = connector(10).get("PPTS-1").orElseThrow();

        assertThat(entity.nativePayload().toString()).doesNotContain(FAKE_TOKEN);
    }

    @Test
    void aFailingRequestDoesNotLeakTheTokenThroughItsMessageOrItsCause() {
        stub.answerNextWith(401);

        assertThatThrownBy(() -> connector(10).checkAccess())
                .as("exception messages reach operation_log and sync_incident (D91)")
                .satisfies(failure -> {
                    for (Throwable link = failure; link != null; link = link.getCause()) {
                        assertThat(String.valueOf(link.getMessage())).doesNotContain(FAKE_TOKEN);
                    }
                });
    }

    @Test
    void noFieldNameOfAReadRecordLooksLikeACredential() {
        stub.seed("PPTS-1", T1, Map.of("name", "a task"));

        ExternalEntity entity = connector(10).get("PPTS-1").orElseThrow();

        List<String> names = new ArrayList<>();
        entity.nativePayload().fieldNames().forEachRemaining(names::add);
        assertThat(SecretFieldGuard.suspectFieldNames(names))
                .as("a credential-shaped field mapped into the canon would reach the snapshot, "
                        + "operation_log and sync_incident (D91)")
                .isEmpty();
    }

    @Test
    void anOutboundDraftCarriesNoCredentialShapedField() {
        // The four values sferaTasks requires on creation, all mapped fields:
        // the connector substitutes none of them (D-SF16).
        EntityDraft draft = new EntityDraft("task", List.of(
                new CanonFieldChange.ResolvedValue("title", "name", FieldKind.SCALAR, new TextNode("a task")),
                new CanonFieldChange.ResolvedValue("kind", "type", FieldKind.SCALAR, new TextNode("task")),
                new CanonFieldChange.ResolvedValue("space", "area", FieldKind.SCALAR, new TextNode("PPTS")),
                new CanonFieldChange.ResolvedValue(
                        "urgency", "priority", FieldKind.SCALAR, new TextNode("average"))));

        connector(10).create(draft);

        List<String> outboundFieldNames = new ArrayList<>();
        requestsIssued().stream()
                .filter(request -> request.getMethod().getName().equals("POST"))
                .forEach(request -> fieldNamesIn(request).forEach(outboundFieldNames::add));

        assertThat(SecretFieldGuard.suspectFieldNames(outboundFieldNames)).isEmpty();
    }

    private List<String> fieldNamesIn(LoggedRequest request) {
        List<String> names = new ArrayList<>();
        try {
            MAPPER.readTree(request.getBodyAsString()).fieldNames().forEachRemaining(names::add);
        } catch (Exception e) {
            throw new IllegalStateException("outbound body is not JSON", e);
        }
        return names;
    }

    private List<LoggedRequest> requestsIssued() {
        return wireMock.getAllServeEvents().stream().map(ServeEvent::getRequest).toList();
    }
}
