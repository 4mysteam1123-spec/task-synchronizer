package org.tasksyncronizer.core.operatorconsole;

import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.activation.FlowActivation;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.flowadmin.FlowState;
import org.tasksyncronizer.core.flowadmin.FlowStateRepository;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.orchestration.FlowJobKind;
import org.tasksyncronizer.core.orchestration.FlowJobScheduler;

import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tasks 5.3, 5.7 and 6.5: what stopping a flow actually consists of, and what
 * an operator can find out about it afterwards (OPS-11, OPS-12.1).
 *
 * <p>Both halves or neither. The desired state alone leaves the jobs on the
 * schedule — a flow that says it is stopped and goes on working. The schedule
 * alone leaves the desired state active with nothing scheduled, which is
 * precisely the divergence FAPI-5 and UI-2.2 present as a fault; producing it
 * deliberately would make the platform manufacture the symptom it teaches
 * operators to distrust.
 */
class PlatformFlowStopTest extends AbstractOperatorConsolePostgresTest {

    private static final String DOCUMENT = """
            {"sides": {"A": {"connector": "own-system", "own": true},
                       "B": {"connector": "jira"}},
             "selections": {"task": {}}}""";

    private DSLContext dsl;
    private FlowJobScheduler scheduler;
    private FlowActivation activation;
    private final FlowStateRepository states = new FlowStateRepository();
    private final OperatorJournal journal = new StoredOperatorJournal(Clock.systemUTC());
    private PlatformFlowStop stop;

    @BeforeEach
    void setUp() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        scheduler = FlowJobScheduler.create(dataSource(), new EnumMap<>(FlowJobKind.class));
        activation = new FlowActivation(
                dsl,
                new FlowConfigRepository(),
                scheduler,
                Connectors.of(Map.of(
                        "own-system", InMemoryConnector.builder().build(),
                        "jira", InMemoryConnector.builder().build())),
                Duration.ofMinutes(1),
                Duration.ofMinutes(1));
        stop = new PlatformFlowStop(states, activation::deactivate, journal);
    }

    @AfterEach
    void clearSchedules() {
        scheduler.close();
        dsl.execute("delete from scheduled_tasks");
    }

    @Test
    void aStoppedFlowIsBothStoppedAndUnscheduled() {
        UUID flowId = activeFlow();

        stop.stop(flowId, "one cause on too many records", dsl);

        assertThat(states.find(dsl, flowId)).contains(FlowState.STOPPED);
        assertThat(java.util.Arrays.stream(FlowJobKind.values())
                .filter(kind -> scheduler.nextExecution(flowId, kind).isPresent())
                .toList())
                .as("desired STOPPED with jobs still scheduled is the discrepancy the platform"
                        + " presents as a fault; it must not produce one itself (FAPI-5)")
                .isEmpty();
    }

    /**
     * OPS-12.1: {@code flow.state} carries the <em>desired</em> state, that is
     * the operator's intention, so after a platform stop "I stopped it" and "it
     * stopped itself" are indistinguishable in that column. An operator who
     * cannot tell presses start and is stopped again, with no explanation.
     */
    @Test
    void thePlatformsStopIsInTheJournalWithItsReasonAndIsNotAnOperatorsStop() {
        UUID flowId = activeFlow();

        stop.stop(flowId, "FIELD_MISSING on 900 pairs", dsl);

        assertThat(journal.of(dsl, flowId, 10))
                .filteredOn(entry -> entry.action() == JournalAction.FLOW_STOPPED_BY_PLATFORM)
                .singleElement()
                .satisfies(entry -> {
                    assertThat(entry.reason()).contains("FIELD_MISSING").contains("900");
                    assertThat(entry.byAPerson())
                            .as("nobody did this, and the field says so rather than naming"
                                    + " the one account the surface happens to have")
                            .isFalse();
                });
        assertThat(journal.of(dsl, flowId, 10))
                .extracting(JournalEntry::action)
                .doesNotContain(JournalAction.FLOW_STOPPED);
    }

    /**
     * Two jobs of one flow can each decide to stop it — the backfill and the
     * poll tick hold the lock in turn — and the second finding it stopped means
     * the first got there, not that anything went wrong.
     */
    @Test
    void stoppingAnAlreadyStoppedFlowIsNotAFailureAndIsNotASecondEntry() {
        UUID flowId = activeFlow();

        stop.stop(flowId, "one cause on too many records", dsl);
        stop.stop(flowId, "one cause on too many records", dsl);

        assertThat(journal.of(dsl, flowId, 10))
                .filteredOn(entry -> entry.action() == JournalAction.FLOW_STOPPED_BY_PLATFORM)
                .hasSize(1);
    }

    private UUID activeFlow() {
        UUID flowId = newFlow();
        new FlowConfigRepository().save(dsl, flowId, document(), 0);
        states.transitionTo(dsl, flowId, FlowState.ACTIVE);
        activation.activate(flowId);
        return flowId;
    }

    private static com.fasterxml.jackson.databind.JsonNode document() {
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().readTree(DOCUMENT);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
