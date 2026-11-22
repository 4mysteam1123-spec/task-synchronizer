package org.tasksyncronizer.connectors.sferatasks;

import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.TransientConnectorException;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * SFERA-19: what {@code checkAccess} asks sferaTasks, and what it makes of the
 * answer.
 *
 * <p>The endpoint is the one recorded as {@code catalogs/current-user.json} —
 * the account the configured token belongs to — because it is the cheapest
 * answer that is <em>also</em> worthless to a caller sferaTasks did not
 * authenticate. A listing would depend on a selection this method is not given,
 * and a particular task can be deleted, so its absence would read as an absence
 * of access.
 */
class SferaTasksAccessTest extends SferaTasksTestBase {

    @Test
    @DisplayName("SFERA-19.1: an accepted token is one request to the current-user endpoint")
    void anAcceptedTokenPassesInOneRequest() {
        assertThatCode(() -> connector(10).checkAccess()).doesNotThrowAnyException();

        List<String> issued = wireMock.getAllServeEvents().stream()
                .map(event -> event.getRequest().getUrl())
                .toList();
        assertThat(issued)
                .as("the check has to reach sferaTasks; an answer from the connector's own state would"
                        + " succeed against an instance that is down (CONN-22.1)")
                .containsExactly("/api/v1/users/current-user");
    }

    @Test
    @DisplayName("SFERA-19.1: the request carries the bearer token the connector works with")
    void theRequestIsAuthenticatedWithTheWorkingToken() {
        connector(10).checkAccess();

        assertThat(wireMock.getAllServeEvents())
                .singleElement()
                .satisfies(event -> assertThat(event.getRequest().getHeader("Authorization"))
                        .as("an unauthenticated request would satisfy \"the system answered\" and prove"
                                + " nothing about access")
                        .isEqualTo("Bearer " + FAKE_TOKEN));
    }

    @Test
    @DisplayName("SFERA-19.2: a rejected token raises a non-transient failure, and carries no token")
    void aRejectedTokenIsNonTransientAndLeaksNothing() {
        stub.answerNextWith(401);

        assertThatThrownBy(() -> connector(10).checkAccess())
                .isInstanceOf(ConnectorException.class)
                .as("a retry does not mend a credential; the place this has to be seen is the"
                        + " activation's refusal, not an attempt counter")
                .isNotInstanceOf(TransientConnectorException.class)
                .satisfies(failure -> {
                    for (Throwable link = failure; link != null; link = link.getCause()) {
                        assertThat(String.valueOf(link.getMessage())).doesNotContain(FAKE_TOKEN);
                    }
                });
    }

    @Test
    @DisplayName("SFERA-19.2: a 200 that names no account is not an accepted credential")
    void anAnswerNamingNoAccountIsNotSuccess() {
        // The status says the instance answered. It does not say it authenticated
        // anybody, and those are the two halves CONN-22 asks for. An empty body
        // is the reachable shape of the second half failing: this connector
        // reads one as an empty object, so before the answer was read at all
        // this returned normally and the activation reported the flow ready.
        stub.answerNextWithBody(200, "");

        assertThatThrownBy(() -> connector(10).checkAccess())
                .as("returning here would confirm access nobody has, and every request of the flow"
                        + " afterwards would run under the credential that was not accepted")
                .isInstanceOf(ConnectorException.class)
                .isNotInstanceOf(TransientConnectorException.class)
                .hasMessageContaining("authenticated");
    }

    @Test
    @DisplayName("SFERA-19.2: an account served without an identifier is not one either")
    void anAccountWithoutAnIdentifierIsNotSuccess() {
        // `{}` and a body carrying everything but the identity are the same
        // answer to the only question asked here.
        stub.answerNextWithBody(200, "{\"login\":\"\",\"activityStatus\":\"active\"}");

        assertThatThrownBy(() -> connector(10).checkAccess())
                .isInstanceOf(ConnectorException.class)
                .isNotInstanceOf(TransientConnectorException.class)
                .hasMessageContaining("authenticated");
    }

    @Test
    @DisplayName("SFERA-19.2: the refusal carries no bearer token")
    void theRefusalOfAnEmptyAnswerLeaksNothing() {
        stub.answerNextWithBody(200, "");

        assertThatThrownBy(() -> connector(10).checkAccess())
                .satisfies(failure -> {
                    for (Throwable link = failure; link != null; link = link.getCause()) {
                        assertThat(String.valueOf(link.getMessage())).doesNotContain(FAKE_TOKEN);
                    }
                });
    }

    @Test
    @DisplayName("SFERA-19.1: the recorded answer is one this check accepts")
    void theRecordedAccountPassesTheCheck() {
        // The premise the two refusals above rest on, asserted rather than
        // assumed: the shape sferaTasks actually serves — recorded, not
        // hand-written — is one the check lets through. Without it the check
        // could be refusing every answer and the tests above would still pass.
        assertThatCode(() -> connector(10).checkAccess())
                .as("catalogs/current-user.json is the instance's own answer; a check that turned it"
                        + " down would refuse every activation against a healthy sferaTasks")
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("SFERA-19.3: an unreachable instance raises a transient failure instead")
    void anUnreachableInstanceIsTransient() {
        stub.answerNextWith(503);

        assertThatThrownBy(() -> connector(10).checkAccess())
                .as("the two are told apart by the retry tiers: one is worth repeating and one is not")
                .isInstanceOf(TransientConnectorException.class);
    }

    @Test
    @DisplayName("SFERA-19: no selection and no scope reach the request")
    void theCheckIsIndependentOfAnyFlow() {
        connector(10).checkAccess();
        connector(10).checkAccess();

        assertThat(wireMock.getAllServeEvents())
                .as("access belongs to the instance and the token, so two flows asking ask the same")
                .extracting(ServeEvent::getRequest)
                .allSatisfy(request -> assertThat(request.getUrl())
                        .isEqualTo("/api/v1/users/current-user"));
    }
}
