package org.tasksyncronizer.core.orchestration;

import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.TransientConnectorException;

import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Task 5.3, the outer half of D35's two retry tiers: the one that has to
 * survive the process.
 *
 * <p>In-process retry (Resilience4j, {@code ExternalApiGuard}) covers what
 * resolves in seconds. It cannot cover a node dying mid-tick, because the
 * budget, the backoff timer, and the stack it lives on all die with it. That
 * case is db-scheduler's: the work is a durable row, so another node — or the
 * same node after a restart — picks it up. What this test establishes is that
 * the second tier really is covered by the scheduler already in place, rather
 * than being something this capability has to build.
 */
class ConnectorRetryAcrossRestartTest extends AbstractOrchestrationPostgresTest {

    private static final Duration POLLING_INTERVAL = Duration.ofMillis(50);

    private DSLContext dsl;
    private FlowRepository flows;

    @BeforeEach
    void prepare() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        flows = new FlowRepository(dsl);
    }

    @AfterEach
    void clearSchedules() {
        dsl.execute("delete from scheduled_tasks");
    }

    /**
     * A connector call whose in-process budget is exhausted throws out of the
     * handler. Nothing marks the flow failed and nothing needs an operator: the
     * next tick runs it again.
     */
    @Test
    void aTickThatExhaustsInProcessRetriesIsRunAgainOnTheNextTick() {
        UUID flowId = newFlow();
        AtomicInteger ticks = new AtomicInteger();
        AtomicBoolean externalSystemRecovered = new AtomicBoolean();

        FlowJobHandler handler = (id, locked) -> {
            ticks.incrementAndGet();
            if (!externalSystemRecovered.get()) {
                throw new TransientConnectorException("external system unreachable; in-process budget spent");
            }
        };

        try (FlowJobScheduler scheduler = schedulerWith(FlowJobKind.POLL_MERGE_TICK, handler)) {
            scheduler.start();
            scheduler.schedule(flowId, FlowJobKind.POLL_MERGE_TICK, Duration.ofMillis(100));

            await().atMost(Duration.ofSeconds(20)).until(() -> ticks.get() >= 2);
            externalSystemRecovered.set(true);

            int ticksBeforeRecovery = ticks.get();
            await().atMost(Duration.ofSeconds(20)).until(() -> ticks.get() > ticksBeforeRecovery);
        }

        assertThat(ticks.get()).as("no manual intervention was needed at any point").isGreaterThan(2);
    }

    /**
     * The scheduler tier's defining property: the work is a row, not a runtime
     * object, so it outlives the node that scheduled it. The first node
     * schedules the flow and disappears; the second never calls
     * {@code schedule} and still runs the flow's job.
     *
     * <p>This is deliberately <em>not</em> a claim about reclaiming an
     * execution a node was hard-killed in the middle of. That path is
     * db-scheduler's heartbeat-based dead-execution detection, whose timing is
     * governed by scheduler configuration this capability does not set; it is
     * the scheduler's own guarantee to keep, and testing it here would be
     * testing db-scheduler rather than the split of responsibility D35
     * describes.
     */
    @Test
    void aScheduleOutlivesTheNodeThatCreatedItAndKeepsRunningElsewhere() throws Exception {
        UUID flowId = newFlow();
        CountDownLatch firstNodeRan = new CountDownLatch(1);
        AtomicInteger secondNodeRuns = new AtomicInteger();

        FlowJobScheduler firstNode = schedulerWith(
                FlowJobKind.POLL_MERGE_TICK, (id, locked) -> firstNodeRan.countDown());
        firstNode.start();
        firstNode.schedule(flowId, FlowJobKind.POLL_MERGE_TICK, Duration.ofMillis(200));
        assertThat(firstNodeRan.await(20, TimeUnit.SECONDS)).isTrue();
        firstNode.close();

        try (FlowJobScheduler secondNode = schedulerWith(
                FlowJobKind.POLL_MERGE_TICK, (id, locked) -> secondNodeRuns.incrementAndGet())) {
            // Note what is absent: this node never schedules anything.
            secondNode.start();

            await().atMost(Duration.ofSeconds(30)).until(() -> secondNodeRuns.get() >= 1);
        }

        assertThat(secondNodeRuns.get())
                .as("the flow kept ticking on another node with nobody rescheduling it")
                .isGreaterThanOrEqualTo(1);
    }

    private FlowJobScheduler schedulerWith(FlowJobKind kind, FlowJobHandler handler) {
        Map<FlowJobKind, FlowJobHandler> registry = new EnumMap<>(FlowJobKind.class);
        registry.put(kind, handler);
        return FlowJobScheduler.create(
                dataSource(), registry, new FlowJobSchedulerSettings(POLLING_INTERVAL, 2));
    }

    private UUID newFlow() {
        UUID flowId = UUID.randomUUID();
        flows.create(flowId);
        return flowId;
    }
}
