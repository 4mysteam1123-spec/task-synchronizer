package org.tasksyncronizer.core.operatorconsole;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowadmin.FlowStateRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * OPS-26: a decision a retry cannot carry out is not accepted — rather than
 * accepted, stamped applied, and nothing moved, which is what a
 * {@code RETRY_CAUSE} on {@code CREATE_UNCONFIRMED} did (issue #85).
 */
class RetryNotApplicableTest extends AbstractOperatorConsolePostgresTest {

    private static final Instant NOON = Instant.parse("2026-09-25T12:00:00Z");

    private final SyncIncidentRepository incidents = new SyncIncidentRepository();

    @Test
    @DisplayName("OPS-26.1: a retry of an unconfirmed creation is refused on submission")
    void aRetryOfAnUnconfirmedCreationIsRefused() {
        UUID flowId = newFlow();
        UUID incidentId = raised(flowId, IncidentClassifier.CREATE_UNCONFIRMED, Map.of(), 0);

        assertThatThrownBy(() -> console().decide(incidentId, ResolutionAction.RETRY_CAUSE, null))
                .as("a second create after an unknown outcome may be the duplicate IL-8.2 exists to prevent")
                .isInstanceOf(RetryNotApplicableException.class)
                .hasMessageContaining("CREATE_UNCONFIRMED");
        assertThat(new ResolutionRepository().pending(dsl(), flowId, 100)).isEmpty();
    }

    @Test
    @DisplayName("OPS-26.3: a retry of a refused creation is accepted")
    void aRetryOfARefusedCreationIsAccepted() {
        UUID flowId = newFlow();
        UUID incidentId = raised(flowId, IncidentClassifier.CREATE_REFUSED,
                Map.of("errorType", "CreateRefusedException"), 0);

        console().decide(incidentId, ResolutionAction.RETRY_CAUSE, null);

        assertThat(new ResolutionRepository().pending(dsl(), flowId, 100)).hasSize(1);
    }

    @Test
    @DisplayName("OPS-26.2: D69's pull does not offer a cause a retry cannot fix")
    void thePullDoesNotOfferAnUnconfirmedCreation() {
        UUID flowId = newFlow();
        raised(flowId, IncidentClassifier.CREATE_UNCONFIRMED, Map.of(), 1);
        UUID refused = raised(flowId, IncidentClassifier.CREATE_REFUSED,
                Map.of("errorType", "CreateRefusedException"), 1);

        assertThat(incidents.openRaisedUnderAnotherVersion(dsl(), flowId, 2, 100))
                .as("offered and not stamped it would eat the pull's budget every tick; stamped it would"
                        + " read as reviewed")
                .extracting(SyncIncident::id)
                .containsExactly(refused);
    }

    private UUID raised(UUID flowId, IncidentClassifier classifier, Map<String, String> fields, long version) {
        UUID pairId = newPair(flowId, "EXT-" + UUID.randomUUID());
        incidents.raise(dsl(), RaisedIncident.onPair(flowId, TASK, pairId, SideLabel.B, "EXT", null,
                IncidentDetail.of(classifier, fields)).under(version), NOON);
        return incidents.open(dsl(), flowId).stream()
                .filter(incident -> pairId.equals(incident.pairId()))
                .findFirst().orElseThrow().id();
    }

    private ConsoleService console() {
        return new ConsoleService(dsl(), incidents, new ResolutionRepository(), OperatorJournal.none(),
                new FlowStateRepository(), "operator", Clock.fixed(NOON, ZoneOffset.UTC));
    }
}
