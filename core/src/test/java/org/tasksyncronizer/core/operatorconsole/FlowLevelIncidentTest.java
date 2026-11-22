package org.tasksyncronizer.core.operatorconsole;

import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.CredentialRefusedException;
import org.tasksyncronizer.core.connector.FieldRefusedException;
import org.tasksyncronizer.core.connector.PermissionDeniedException;
import org.tasksyncronizer.core.connector.RateLimitedException;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.orchestration.FlowJobHandler;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tasks 2.5 and 2.7 (OPS-3, OPS-5.2): a refusal that is about the flow's access
 * to a system, and a permanent write refusal that used to be retried for ever.
 *
 * <p>The second is the obligation AGENTS.md booked against this capability
 * before it existed: since schema discovery was removed, a {@code nativeField}
 * the external system does not have is stored, activated and scheduled, and the
 * first write that uses it is refused — permanently. Retried by the second tier
 * on every tick, failing on the same record each time, with the log as the only
 * trace. One row per cause is what turns that into something an operator can
 * read.
 */
class FlowLevelIncidentTest extends AbstractOperatorConsolePostgresTest {

    private static final Instant NOON = Instant.parse("2026-09-05T12:00:00Z");

    private final SyncIncidentRepository incidents = new SyncIncidentRepository();
    private final IncidentIntake intake = new StoringIncidentIntake(
            incidents, new FlowConfigRepository(), Clock.fixed(NOON, ZoneOffset.UTC));

    @Test
    void aRefusedCredentialIsAnIncidentAboutTheFlowAndNotAboutARecord() {
        UUID flowId = newFlow();

        run(flowId, () -> {
            throw new CredentialRefusedException("the collection refused the request");
        });

        assertThat(incidents.open(dsl(), flowId)).singleElement().satisfies(incident -> {
            assertThat(incident.level())
                    .as("no record was read, and attributing it to a pair would send an operator"
                            + " to a record with nothing wrong with it")
                    .isEqualTo(IncidentLevel.FLOW);
            assertThat(incident.classifier()).isEqualTo(IncidentClassifier.PERMISSION_DENIED);
            assertThat(incident.detail().fields())
                    .containsEntry("errorType", "CredentialRefusedException");
        });
    }

    @Test
    void aRightNotGrantedAndASpentBudgetAreBothAboutTheFlow() {
        UUID flowId = newFlow();

        run(flowId, () -> {
            throw new PermissionDeniedException("listing refused on rights");
        });
        run(flowId, () -> {
            throw new RateLimitedException("429");
        });

        assertThat(incidents.open(dsl(), flowId))
                .extracting(SyncIncident::classifier)
                .containsExactlyInAnyOrder(
                        IncidentClassifier.PERMISSION_DENIED, IncidentClassifier.RATE_LIMITED);
        assertThat(incidents.open(dsl(), flowId))
                .allSatisfy(incident -> assertThat(incident.pairId()).isNull());
    }

    /**
     * OPS-5.2: the same permanent refusal on every tick is one row whose count
     * moves, not a row per tick. Without that rule the retry tier's own repeats
     * multiply by the ticks, and "ten thousand open incidents" comes to mean one
     * typo.
     */
    @Test
    void aPermanentWriteRefusalIsOneIncidentHoweverManyTicksMeetIt() {
        UUID flowId = newFlow();

        for (int tick = 0; tick < 5; tick++) {
            run(flowId, () -> {
                throw new FieldRefusedException("titel", "no such field");
            });
        }

        assertThat(incidents.open(dsl(), flowId)).singleElement().satisfies(incident -> {
            assertThat(incident.classifier()).isEqualTo(IncidentClassifier.FIELD_MISSING);
            assertThat(incident.occurrences()).isEqualTo(5);
            assertThat(incident.detail().fields())
                    .as("the field to correct is named, rather than left to be read out of prose")
                    .containsEntry("nativeField", "titel");
        });
    }

    /**
     * Reporting is not handling. db-scheduler reschedules a failed execution and
     * counts it (D35), and the batch's own retry tiers see the same exception
     * they always did — a swallowed failure would make a flow that cannot reach
     * its system look like one with nothing to do.
     */
    @Test
    void theFailureIsRethrownSoTheRetryTiersStillSeeIt() {
        UUID flowId = newFlow();

        assertThatThrownBy(() -> runRethrowing(flowId, () -> {
            throw new RateLimitedException("429");
        })).isInstanceOf(RateLimitedException.class);
    }

    /** An ordinary refusal is not about the flow, and is left to whoever raised it. */
    @Test
    void anUnclassifiedConnectorFailureRaisesNoFlowLevelIncident() {
        UUID flowId = newFlow();

        assertThatThrownBy(() -> runRethrowing(flowId, () -> {
            throw new ConnectorException("PUT /entities/7 returned 400");
        })).isInstanceOf(ConnectorException.class);

        assertThat(incidents.open(dsl(), flowId))
                .as("a refusal about one record belongs to the pair that met it, and the capability"
                        + " that met it raises it with the pair named")
                .isEmpty();
    }

    /**
     * One tick that met {@code body}'s failure. The failure is re-thrown by the
     * decorator — that is its contract — and swallowed here, because these tests
     * are about what was recorded; the re-throw has a test of its own.
     */
    private void run(UUID flowId, Runnable body) {
        try {
            runRethrowing(flowId, body);
        } catch (RuntimeException expected) {
            // Reported and passed on, which is the point.
        }
    }

    private void runRethrowing(UUID flowId, Runnable body) {
        FlowJobHandler job = (id, context) -> body.run();
        new IncidentReportingJob(job, intake).run(flowId, dsl());
    }
}
