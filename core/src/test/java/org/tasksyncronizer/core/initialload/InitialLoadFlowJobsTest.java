package org.tasksyncronizer.core.initialload;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.orchestration.FlowJobHandlerRegistration;
import org.tasksyncronizer.core.orchestration.FlowJobKind;
import org.tasksyncronizer.core.orchestration.FlowLock;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tasks 2.2–2.4 and 2.6: the backfill as a job of the platform's one scheduler
 * — registered under its own kind, holding the flow's advisory lock for a
 * batch and no longer, and bounded so the flow's other jobs keep getting the
 * lock while a long load runs (D34, §7.7).
 */
class InitialLoadFlowJobsTest extends AbstractInitialLoadPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final LoadProgressRepository progress = new LoadProgressRepository();
    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final FlowLock lock = new FlowLock(dataSource());
    private final SteppingClock clock = new SteppingClock(Instant.parse("2026-08-19T10:00:00Z"));
    private final List<LoadedRecord> loaded = new ArrayList<>();

    @Test
    void theBatchIsRegisteredUnderItsOwnJobKind() {
        List<FlowJobHandlerRegistration> registrations = InitialLoadFlowJobs.registrations(
                configs, Connectors.of(java.util.Map.of()), progress,
                LoadedRecordSink.ignoring(),
                InitialLoadBatchBudget.of(500, Duration.ofMinutes(2)), clock, ReplayResumer.none());

        assertThat(registrations)
                .extracting(FlowJobHandlerRegistration::kind)
                .as("a new kind of scheduled work is a handler on the one scheduler, never a scheduler of its own")
                .containsExactly(FlowJobKind.INITIAL_LOAD);
    }

    @Test
    void aBatchStopsWhenItHasHeldTheLockLongEnoughEvenWithRecordBudgetLeft() {
        UUID flowId = flowSyncingWith("jira");
        PagedFakeConnector external = PagedFakeConnector.holding(100, 1);

        // Each record "costs" a minute of the batch's time.
        handler(external, InitialLoadBatchBudget.of(100, Duration.ofMinutes(3)),
                (record, locked) -> {
                    loaded.add(record);
                    clock.advance(Duration.ofMinutes(1));
                    return false;
                }).run(flowId, dsl());

        assertThat(loaded)
                .as("the record budget alone cannot bound a batch whose source is slow")
                .hasSizeLessThanOrEqualTo(4);
        assertThat(progress.find(dsl(), flowId, "task", SideLabel.B, InitialLoadBatchHandler.DEFAULT_SCOPE))
                .hasValueSatisfying(recorded -> assertThat(recorded.cursor()).isPresent());
    }

    @Test
    void aLongLoadReleasesTheFlowsLockBetweenBatchesSoOtherJobsGetIt() {
        UUID flowId = flowSyncingWith("jira");
        PagedFakeConnector external = PagedFakeConnector.holding(100, 1);
        AtomicBoolean anotherJobRan = new AtomicBoolean();

        boolean batchRan = lock.tryRunExclusively(flowId, locked ->
                handler(external, InitialLoadBatchBudget.of(2, Duration.ofHours(1)),
                        (record, context) -> loaded.add(record)).run(flowId, locked));

        boolean otherJobGotTheLock = lock.tryRunExclusively(flowId, locked -> anotherJobRan.set(true));

        assertThat(batchRan).isTrue();
        assertThat(otherJobGotTheLock)
                .as("the load is nowhere near finished, and the flow's poll cycle still runs")
                .isTrue();
        assertThat(anotherJobRan).isTrue();
        assertThat(progress.find(dsl(), flowId, "task", SideLabel.B, InitialLoadBatchHandler.DEFAULT_SCOPE))
                .hasValueSatisfying(recorded -> assertThat(recorded.cursor()).isPresent());
    }

    @Test
    void aSecondNodeRunningTheSameFlowsBatchDefersInsteadOfInterleaving() {
        UUID flowId = flowSyncingWith("jira");
        PagedFakeConnector external = PagedFakeConnector.holding(4, 2);
        AtomicBoolean secondNodeRan = new AtomicBoolean();

        boolean firstNodeRan = lock.tryRunExclusively(flowId, nodeA -> {
            handler(external, InitialLoadBatchBudget.of(2, Duration.ofHours(1)),
                    (record, context) -> loaded.add(record)).run(flowId, nodeA);

            boolean otherNode = lock.tryRunExclusively(flowId, nodeB ->
                    handler(external, InitialLoadBatchBudget.of(2, Duration.ofHours(1)),
                            (record, context) -> {
                                secondNodeRan.set(true);
                                loaded.add(record);
                                return false;
                            }).run(flowId, nodeB));

            assertThat(otherNode).as("the second node skips its cycle rather than writing").isFalse();
        });

        assertThat(firstNodeRan).isTrue();
        assertThat(secondNodeRan).isFalse();
        assertThat(loaded).hasSize(2);
    }

    private InitialLoadBatchHandler handler(Connector external, InitialLoadBatchBudget budget, LoadedRecordSink sink) {
        return new InitialLoadBatchHandler(
                configs,
                Connectors.of(java.util.Map.of("jira", external)),
                progress,
                sink,
                budget,
                clock);
    }

    private UUID flowSyncingWith(String connector) {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, document("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "%s"}},
                 "selections": {"task": {}}}""".formatted(connector)), 0);
        return flowId;
    }

    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
