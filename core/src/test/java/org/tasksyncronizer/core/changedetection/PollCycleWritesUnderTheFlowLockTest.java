package org.tasksyncronizer.core.changedetection;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.PageCursor;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.guardrail.ProductionSources;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;
import org.tasksyncronizer.core.initialload.LoadProgressRepository;
import org.tasksyncronizer.core.orchestration.FlowLock;
import org.tasksyncronizer.core.pair.DeferredOperations;
import org.tasksyncronizer.core.pair.PairLifecycle;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tasks 8.2 and 8.3: every write the cycle makes travels the connection holding
 * the flow's advisory lock, and touches that flow's rows only (CD-6, D34).
 *
 * <p>Two claims, and they need two kinds of test. That the cycle writes what it
 * writes for the right flow is observable at runtime. That it never <em>obtains</em>
 * a connection of its own is not: a write issued over a second connection
 * succeeds, looks identical in the table afterwards, and shows up only as rare
 * cross-node interleaving that nobody can reproduce (D34's own words). The
 * second claim is therefore a property of the source tree, checked by reading
 * it.
 */
class PollCycleWritesUnderTheFlowLockTest extends AbstractChangeDetectionPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final Instant NOON = Instant.parse("2026-09-04T12:00:00Z");

    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final WatermarkRepository watermarks = new WatermarkRepository();

    /** CD-6.1: the cycle runs inside a handler invocation and writes through its context. */
    @Test
    void theCycleWritesItsWatermarkThroughTheLockedConnection() {
        UUID flowId = backfilledFlow();
        PollingFakeConnector external = PollingFakeConnector.empty().holding("EXT-1", NOON);
        FlowLock lock = new FlowLock(dataSource());

        boolean ran = lock.tryRunExclusively(flowId,
                locked -> cycle(external).run(flowId, locked));

        assertThat(ran).isTrue();
        assertThat(watermarks.find(dsl(), flowId, TASK, SideLabel.B, PollMergeCycle.DEFAULT_SCOPE))
                .as("committed by the connection that held the lock, and visible afterwards")
                .isPresent();
    }

    /** CD-6.1: only this flow's rows. */
    @Test
    void aCycleForOneFlowLeavesAnotherFlowsWatermarksAlone() {
        UUID polled = backfilledFlow();
        UUID untouched = backfilledFlow();
        PollingFakeConnector external = PollingFakeConnector.empty().holding("EXT-1", NOON);

        cycle(external).run(polled, dsl());

        assertThat(watermarks.find(dsl(), untouched, TASK, SideLabel.B, PollMergeCycle.DEFAULT_SCOPE))
                .as("a flow's advisory lock covers that flow's rows; writing another flow's rows "
                        + "under it is a write outside any lock at all")
                .isEmpty();
    }

    /**
     * CD-6.2. A second node's tick for the same flow defers rather than running
     * beside the first — which is what makes "the context the handler was
     * handed" a meaningful phrase.
     */
    @Test
    void ofTwoNodesRunningTheSameFlowsCycleExactlyOneProceeds() {
        UUID flowId = backfilledFlow();
        PollingFakeConnector external = PollingFakeConnector.empty().holding("EXT-1", NOON);
        FlowLock lock = new FlowLock(dataSource());

        boolean firstRan = lock.tryRunExclusively(flowId, nodeA -> {
            cycle(external).run(flowId, nodeA);
            // A second pooled connection is what another node looks like from
            // the database's point of view.
            boolean secondRan = lock.tryRunExclusively(flowId,
                    nodeB -> cycle(external).run(flowId, nodeB));
            assertThat(secondRan).as("the second node defers cleanly rather than failing").isFalse();
        });

        assertThat(firstRan).isTrue();
    }

    /**
     * CD-6.2 as a property of the tree: this capability obtains no connection.
     *
     * <p>What it must never acquire is a {@code DataSource} or a
     * {@code DSLContext} of its own — {@code DSL.using(...)} over anything but a
     * {@link org.jooq.Configuration} handed to it, or a field of either type.
     * Every repository it uses takes the caller's context per call for exactly
     * this reason, and a single {@code DSL.using(dataSource)} here would put
     * every watermark write outside the flow's lock while changing nothing
     * visible.
     */
    @Test
    void nothingInThisCapabilityObtainsAConnectionOfItsOwn() {
        List<Path> offenders = ProductionSources.matching(
                ProductionSources.all().filter(path -> path.toString().replace('\\', '/')
                        .contains("/core/src/main/java/org/tasksyncronizer/core/changedetection/")),
                Pattern.compile("\\bDataSource\\b"),
                Pattern.compile("DSL\\s*\\.\\s*using\\s*\\("),
                Pattern.compile("\\bgetConnection\\s*\\("));

        assertThat(offenders)
                .as("the context a FlowJobHandler is handed is the connection holding the flow's "
                        + "advisory lock; a write over any other connection is outside it (D34)")
                .isEmpty();
    }

    // --- wiring -----------------------------------------------------------

    private PollMergeCycle cycle(PollingFakeConnector external) {
        Connectors connectors = Connectors.of(
                Map.of("own-system", PollingFakeConnector.empty(), "jira", external));
        Clock clock = Clock.fixed(NOON.plusSeconds(10_000), ZoneOffset.UTC);
        return new PollMergeCycle(
                configs,
                connectors,
                watermarks,
                new LoadProgressRepository(),
                new org.tasksyncronizer.core.pair.EntityPairRepository(),
                (record, context) -> false,
                PollBudget.of(100, Duration.ofHours(1)),
                new SkippedPairSweep(connectors,
                        new PairLifecycle(clock, DeferredOperations.unavailable()),
                        IncidentIntake.logging(), clock),
                ChangeDetectionMetrics.none(),
                clock);
    }

    private UUID backfilledFlow() {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, read("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {}}}"""), 0);
        new LoadProgressRepository().commit(dsl(), flowId, TASK, SideLabel.B,
                PollMergeCycle.DEFAULT_SCOPE, ScopeDescriptor.everything(), Optional.<PageCursor>empty());
        return flowId;
    }

    private static JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
