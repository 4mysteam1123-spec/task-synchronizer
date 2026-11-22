package org.tasksyncronizer.core.pair;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.orchestration.FlowJobHandler;
import org.tasksyncronizer.core.orchestration.FlowJobHandlerRegistration;
import org.tasksyncronizer.core.orchestration.FlowJobKind;
import org.tasksyncronizer.core.orchestration.FlowLock;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tasks 3.5a, 7.1 and tests 6.6, 6.8: the two flow jobs this capability
 * registers, both running under the flow's advisory lock like every other job
 * that mutates {@code entity_pair} (D34) rather than from a timer of their own.
 */
class PairFlowJobsTest extends AbstractPairPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** What a deployment without change-detection runs: the state work alone. */
    private static final PollMergeCycleBody NO_CYCLE_BODY = (flowId, lockedContext) -> { };

    private final MutableClock clock = new MutableClock(Instant.parse("2026-08-19T10:00:00Z"));
    private final InMemoryDeferredOperations operations = new InMemoryDeferredOperations();
    private final PairLifecycle lifecycle = new PairLifecycle(clock, operations);
    private final EntityPairRepository pairs = new EntityPairRepository();
    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final FlowLock lock = new FlowLock(dataSource());

    @Test
    void bothJobKindsAreRegisteredWithTheirHandlers() {
        List<FlowJobHandlerRegistration> registrations =
                PairFlowJobs.registrations(lifecycle, NO_CYCLE_BODY, configs, IncidentIntake.logging());

        assertThat(registrations)
                .extracting(FlowJobHandlerRegistration::kind)
                .containsExactlyInAnyOrder(
                        FlowJobKind.POLL_MERGE_TICK, FlowJobKind.DEFERRED_TTL_EXPIRY);
    }

    @Test
    void aDependencyThatAppearedInsideTheOwningFlowsOwnTickIsAppliedInThatSameTick() {
        UUID flowId = newFlow();
        EntityPair pair = deferredPair(flowId);
        DeferredOperation waiting = operations.unresolvedFor(dsl(), pair.id()).getFirst();

        // The cycle body is change-detection's to fill in; here it stands for
        // the flow's own work noticing that the dependency arrived.
        FlowJobHandler tick = PairFlowJobs.pollMergeTick(lifecycle,
                (flow, locked) -> lifecycle.dependencyAvailable(locked, waiting.id())).handler();

        assertThat(lock.tryRunExclusively(flowId, locked -> tick.run(flowId, locked))).isTrue();

        assertThat(pairs.find(dsl(), pair.id()).orElseThrow().state())
                .as("resumed within the same tick, without waiting for a further scheduled cycle")
                .isEqualTo(PairState.SYNCED);
    }

    @Test
    void aDependencyRecordedOutsideTheTickIsAppliedByTheNextOne() {
        UUID flowId = newFlow();
        EntityPair pair = deferredPair(flowId);
        FlowJobHandler tick = PairFlowJobs.pollMergeTick(lifecycle, NO_CYCLE_BODY).handler();

        lock.tryRunExclusively(flowId, locked -> tick.run(flowId, locked));
        assertThat(pairs.find(dsl(), pair.id()).orElseThrow().state()).isEqualTo(PairState.DEFERRED);

        lifecycle.dependencyAvailable(dsl(), operations.unresolvedFor(dsl(), pair.id()).getFirst().id());
        lock.tryRunExclusively(flowId, locked -> tick.run(flowId, locked));

        assertThat(pairs.find(dsl(), pair.id()).orElseThrow().state()).isEqualTo(PairState.SYNCED);
    }

    @Test
    void theExpirySweepMovesAnOverdueDeferredPairToErrorUnderTheFlowsLock() {
        UUID flowId = newFlow();
        configure(flowId, """
                {"ttl": "PT2H", "sweepInterval": "PT5M"}
                """);
        EntityPair pair = deferredPair(flowId);
        clock.advance(Duration.ofHours(3));

        FlowJobHandler sweep = PairFlowJobs.deferredTtlExpiry(lifecycle, configs, IncidentIntake.logging()).handler();
        assertThat(lock.tryRunExclusively(flowId, locked -> sweep.run(flowId, locked))).isTrue();

        assertThat(pairs.find(dsl(), pair.id()).orElseThrow().state()).isEqualTo(PairState.ERROR);
    }

    @Test
    void theSweepReadsTheTtlFromTheFlowsOwnConfigurationSection() {
        UUID generous = newFlow();
        UUID strict = newFlow();
        configure(generous, """
                {"ttl": "PT48H"}
                """);
        configure(strict, """
                {"ttl": "PT1H"}
                """);
        EntityPair patient = deferredPair(generous);
        EntityPair impatient = deferredPair(strict);
        clock.advance(Duration.ofHours(3));

        FlowJobHandler sweep = PairFlowJobs.deferredTtlExpiry(lifecycle, configs, IncidentIntake.logging()).handler();
        lock.tryRunExclusively(generous, locked -> sweep.run(generous, locked));
        lock.tryRunExclusively(strict, locked -> sweep.run(strict, locked));

        assertThat(pairs.find(dsl(), patient.id()).orElseThrow().state()).isEqualTo(PairState.DEFERRED);
        assertThat(pairs.find(dsl(), impatient.id()).orElseThrow().state()).isEqualTo(PairState.ERROR);
    }

    @Test
    void aFlowThatDeclaresNoSectionIsSweptOnTheDefaultTtl() {
        UUID flowId = newFlow();
        EntityPair pair = deferredPair(flowId);
        clock.advance(DeferredWorkSettings.DEFAULTS.ttl().plusMinutes(1));

        FlowJobHandler sweep = PairFlowJobs.deferredTtlExpiry(lifecycle, configs, IncidentIntake.logging()).handler();
        lock.tryRunExclusively(flowId, locked -> sweep.run(flowId, locked));

        assertThat(pairs.find(dsl(), pair.id()).orElseThrow().state())
                .as("a wait nothing ever bounds is the worse failure")
                .isEqualTo(PairState.ERROR);
    }

    private EntityPair deferredPair(UUID flowId) {
        EntityPair pair = lifecycle.createPending(dsl(),
                new EntityPairIdentity(flowId, "task", UUID.randomUUID().toString(), null));
        lifecycle.transition(dsl(), pair.id(), PairState.SYNCED);
        return lifecycle.defer(dsl(), pair.id(), "a dependency");
    }

    private void configure(UUID flowId, String deferredWork) {
        JsonNode document = json("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {}},
                  "%s": %s
                }
                """.formatted(PairLifecycleSections.DEFERRED_WORK_KEY, deferredWork));
        configs.save(dsl(), flowId, document, 0L);
    }

    private static JsonNode json(String text) {
        try {
            return MAPPER.readTree(text);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
