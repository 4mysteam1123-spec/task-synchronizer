package org.tasksyncronizer.core.orchestration;

import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/**
 * D33 / F12: the schedule lives in task data, so adding, changing and
 * removing a flow's scheduled work are data operations against a running
 * service — never a code change or a restart. F1: an activated flow is
 * scheduled perpetually; the scheduler has no notion of a flow being "done".
 */
class FlowJobSchedulerTest extends AbstractOrchestrationPostgresTest {

    private static final Duration TEST_POLLING_INTERVAL = Duration.ofMillis(50);
    private static final Duration NEVER_WITHIN_THIS_TEST = Duration.ofHours(1);
    private static final Duration TEST_HEARTBEAT_INTERVAL = Duration.ofMillis(200);

    private DSLContext dsl;
    private FlowRepository flows;
    private Map<FlowJobKind, RecordingHandler> handlers;
    private FlowJobScheduler scheduler;

    @BeforeEach
    void startScheduler() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        flows = new FlowRepository(dsl);
        handlers = new EnumMap<>(FlowJobKind.class);

        Map<FlowJobKind, FlowJobHandler> registry = new EnumMap<>(FlowJobKind.class);
        for (FlowJobKind kind : FlowJobKind.values()) {
            RecordingHandler handler = new RecordingHandler();
            handlers.put(kind, handler);
            registry.put(kind, handler);
        }

        scheduler = FlowJobScheduler.create(dataSource(), registry,
                new FlowJobSchedulerSettings(TEST_POLLING_INTERVAL, 4, TEST_HEARTBEAT_INTERVAL, 4));
        scheduler.start();
    }

    @AfterEach
    void stopSchedulerAndClearSchedules() {
        scheduler.close();
        // The container is shared by every test in this class, and so is the
        // task table: a schedule left behind would keep firing into the next
        // test's handlers.
        dsl.execute("delete from scheduled_tasks");
    }

    @Test
    void aJobScheduledWhileTheServiceRunsStartsExecuting() {
        UUID flowId = newFlow();

        scheduler.schedule(flowId, FlowJobKind.POLL_MERGE_TICK, Duration.ofMillis(100));

        awaitAtLeast(FlowJobKind.POLL_MERGE_TICK, 1);
        assertThat(handlers.get(FlowJobKind.POLL_MERGE_TICK).flowIds).contains(flowId);
    }

    @Test
    void theScheduleItselfIsStoredAsData() {
        UUID flowId = newFlow();

        scheduler.schedule(flowId, FlowJobKind.INITIAL_LOAD, Duration.ofMinutes(7));

        // D33: what to run, for which flow, how often — all in the row. No
        // per-flow trigger is declared anywhere in code.
        assertThat(taskDataOf(flowId, FlowJobKind.INITIAL_LOAD))
                .contains(flowId.toString())
                .contains("INITIAL_LOAD")
                .contains("PT7M");
    }

    @Test
    void everyJobKindIsScheduledSeparatelyForTheSameFlow() {
        UUID flowId = newFlow();

        for (FlowJobKind kind : FlowJobKind.values()) {
            scheduler.schedule(flowId, kind, Duration.ofMillis(100));
        }

        for (FlowJobKind kind : FlowJobKind.values()) {
            awaitAtLeast(kind, 1);
        }
    }

    @Test
    void aJobBodyRunsHoldingItsFlowLock() {
        UUID flowId = UUID.randomUUID();
        long lockKey = flows.create(flowId);
        RecordingHandler handler = handlers.get(FlowJobKind.POLL_MERGE_TICK);
        handler.assertLockHeldFor(lockKey);

        scheduler.schedule(flowId, FlowJobKind.POLL_MERGE_TICK, Duration.ofMillis(100));

        awaitAtLeast(FlowJobKind.POLL_MERGE_TICK, 1);
        assertThat(handler.lockWasHeld)
                .as("every flow-mutating job runs under its flow's advisory lock (D34)")
                .isTrue();
    }

    @Test
    void anIntervalIsChangedAtRuntimeWithoutARestart() {
        UUID flowId = newFlow();
        // A fixed delay runs once immediately and only then waits, so this
        // schedule yields exactly one tick within the test's lifetime.
        scheduler.schedule(flowId, FlowJobKind.POLL_MERGE_TICK, NEVER_WITHIN_THIS_TEST);
        awaitAtLeast(FlowJobKind.POLL_MERGE_TICK, 1);

        scheduler.schedule(flowId, FlowJobKind.POLL_MERGE_TICK, Duration.ofMillis(100));

        // Ticks beyond the first can only come from the new interval — the old
        // one would not come due again for an hour.
        awaitAtLeast(FlowJobKind.POLL_MERGE_TICK, 3);
        assertThat(taskDataOf(flowId, FlowJobKind.POLL_MERGE_TICK)).contains("PT0.1S");
    }

    @Test
    void unschedulingAFlowRemovesItsRowAndStopsItsJob() {
        UUID flowId = newFlow();
        scheduler.schedule(flowId, FlowJobKind.POLL_MERGE_TICK, Duration.ofMillis(100));
        awaitAtLeast(FlowJobKind.POLL_MERGE_TICK, 1);

        scheduler.unschedule(flowId, FlowJobKind.POLL_MERGE_TICK);

        assertThat(scheduler.nextExecution(flowId, FlowJobKind.POLL_MERGE_TICK)).isEmpty();
        assertThat(scheduledRowCount(flowId, FlowJobKind.POLL_MERGE_TICK)).isZero();
        int afterUnschedule = handlers.get(FlowJobKind.POLL_MERGE_TICK).invocations.get();
        // Timing, deliberately: the assertion is that nothing *else* happens,
        // and the interval is what "else" would have taken. Several intervals
        // and polling cycles pass here.
        sleep(Duration.ofMillis(500));
        assertThat(handlers.get(FlowJobKind.POLL_MERGE_TICK).invocations)
                .hasValue(afterUnschedule);
    }

    @Test
    void anIntervalIsChangedWhileTheFlowsJobIsMidExecution() {
        UUID flowId = newFlow();
        RecordingHandler handler = handlers.get(FlowJobKind.POLL_MERGE_TICK);
        handler.blockUntilReleased();
        scheduler.schedule(flowId, FlowJobKind.POLL_MERGE_TICK, Duration.ofMillis(100));
        awaitAtLeast(FlowJobKind.POLL_MERGE_TICK, 1);

        // An operator's edit must not depend on catching the flow between
        // ticks (F12) — the row is picked and running right now.
        scheduler.schedule(flowId, FlowJobKind.POLL_MERGE_TICK, Duration.ofMinutes(11));

        assertThat(taskDataOf(flowId, FlowJobKind.POLL_MERGE_TICK)).contains("PT11M");
        handler.release();
    }

    @Test
    void aFlowIsUnscheduledWhileItsJobIsMidExecution() {
        UUID flowId = newFlow();
        RecordingHandler handler = handlers.get(FlowJobKind.POLL_MERGE_TICK);
        handler.blockUntilReleased();
        scheduler.schedule(flowId, FlowJobKind.POLL_MERGE_TICK, Duration.ofMillis(100));
        awaitAtLeast(FlowJobKind.POLL_MERGE_TICK, 1);

        scheduler.unschedule(flowId, FlowJobKind.POLL_MERGE_TICK);

        assertThat(scheduledRowCount(flowId, FlowJobKind.POLL_MERGE_TICK))
                .as("deactivating a flow must not require waiting for its tick to finish")
                .isZero();
        handler.release();
    }

    /**
     * #86. A node killed mid-job leaves its row picked, and nothing but the
     * heartbeat timeout ever gives it back: the node that comes up again under
     * the same name does not reclaim it. With the library's defaults that was
     * half an hour of a flow reported active and scheduled while nothing
     * polled it. Re-running the job is safe — the watermark only moves forward
     * and is written after a whole tick, and the dead node's advisory lock went
     * with its connection (ORCH-4).
     */
    @Test
    void aJobLeftPickedByADeadNodeIsRunAgainOnceItsHeartbeatIsStale() {
        UUID flowId = newFlow();
        scheduler.schedule(flowId, FlowJobKind.POLL_MERGE_TICK, NEVER_WITHIN_THIS_TEST);
        awaitAtLeast(FlowJobKind.POLL_MERGE_TICK, 1);

        dsl.execute("""
                update scheduled_tasks
                   set picked = true, picked_by = 'a-node-killed-mid-tick', version = version + 1,
                       last_heartbeat = now() - interval '10 minutes',
                       execution_time = now() - interval '10 minutes'
                 where task_instance = ?""", flowId + ":" + FlowJobKind.POLL_MERGE_TICK.name());

        awaitAtLeast(FlowJobKind.POLL_MERGE_TICK, 2);
    }

    @Test
    void aHeartbeatLimitBelowTheLibrarysFloorIsRefused() {
        assertThatThrownBy(() -> new FlowJobSchedulerSettings(
                TEST_POLLING_INTERVAL, 4, TEST_HEARTBEAT_INTERVAL, 3))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("missedHeartbeatsLimit");
    }

    @Test
    void unschedulingSomethingThatIsNotScheduledIsANoOp() {
        UUID flowId = newFlow();

        scheduler.unschedule(flowId, FlowJobKind.CROSS_FLOW_RECOMPUTE);

        assertThat(scheduler.nextExecution(flowId, FlowJobKind.CROSS_FLOW_RECOMPUTE)).isEmpty();
    }

    @Test
    void anActivatedFlowKeepsTickingWithNoCompletionState() {
        UUID flowId = newFlow();
        scheduler.schedule(flowId, FlowJobKind.POLL_MERGE_TICK, Duration.ofMillis(20));

        awaitAtLeast(FlowJobKind.POLL_MERGE_TICK, 10);

        // F1: many successful ticks in a row are not evidence of being
        // finished — the row is still there, still due, still unfailed.
        assertThat(scheduler.nextExecution(flowId, FlowJobKind.POLL_MERGE_TICK))
                .as("a flow that has synchronized successfully many times is still scheduled")
                .isPresent();
        assertThat(consecutiveFailuresOf(flowId, FlowJobKind.POLL_MERGE_TICK)).isZero();
    }

    @Test
    void aFailingJobStaysOnTheSchedule() {
        UUID flowId = newFlow();
        RecordingHandler handler = handlers.get(FlowJobKind.REVISION_REPLAY);
        handler.failEveryTime();
        scheduler.schedule(flowId, FlowJobKind.REVISION_REPLAY, Duration.ofMillis(50));

        awaitAtLeast(FlowJobKind.REVISION_REPLAY, 2);

        assertThat(scheduler.nextExecution(flowId, FlowJobKind.REVISION_REPLAY))
                .as("a failing flow is retried, never silently unscheduled")
                .isPresent();
    }

    /**
     * #90. A tick that fails every interval moves no watermark — exactly like a
     * source with nothing new — so the one thing that tells them apart is the
     * scheduler's own count, read through its API rather than out of its table.
     */
    @Test
    void aFailingJobsScheduleSaysHowManyTimesInARowItFailed() {
        UUID flowId = newFlow();
        handlers.get(FlowJobKind.REVISION_REPLAY).failEveryTime();
        scheduler.schedule(flowId, FlowJobKind.REVISION_REPLAY, Duration.ofMillis(50));

        await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(scheduler.scheduled(flowId, FlowJobKind.REVISION_REPLAY))
                        .hasValueSatisfying(job -> {
                            assertThat(job.failuresInARow()).isGreaterThanOrEqualTo(2);
                            assertThat(job.lastFailureAt()).isNotNull();
                        }));
    }

    @Test
    void aSucceedingJobsScheduleCarriesNoFailure() {
        UUID flowId = newFlow();
        scheduler.schedule(flowId, FlowJobKind.POLL_MERGE_TICK, NEVER_WITHIN_THIS_TEST);
        awaitAtLeast(FlowJobKind.POLL_MERGE_TICK, 1);

        await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(scheduler.scheduled(flowId, FlowJobKind.POLL_MERGE_TICK))
                        .hasValueSatisfying(job -> {
                            assertThat(job.nextExecution()).isAfter(java.time.Instant.now());
                            assertThat(job.failuresInARow()).isZero();
                            assertThat(job.lastFailureAt()).isNull();
                        }));
        assertThat(scheduler.scheduled(flowId, FlowJobKind.INITIAL_LOAD)).isEmpty();
    }

    @Test
    void aNonPositiveIntervalIsRejectedRatherThanScheduledAsPermanentlyDue() {
        UUID flowId = newFlow();

        // FixedDelay.of(Duration) accepts these, and a schedule that is always
        // due makes the poller re-run the flow as fast as it can claim it.
        for (Duration invalid : List.of(Duration.ZERO, Duration.ofSeconds(-1))) {
            assertThatThrownBy(() -> scheduler.schedule(flowId, FlowJobKind.POLL_MERGE_TICK, invalid))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("interval must be positive");
        }

        assertThat(scheduler.nextExecution(flowId, FlowJobKind.POLL_MERGE_TICK))
                .as("a rejected interval must not leave a scheduled row behind")
                .isEmpty();
    }

    @Test
    void aSchedulerCanBeBuiltBeforeAnyCapabilityRegistersAHandler() {
        // Map.of() is not an EnumMap, and the EnumMap(Map) copy constructor
        // cannot infer its key type from an empty one. Zero handlers is the
        // normal state of a node that has no capability owning scheduled work.
        try (FlowJobScheduler noHandlers = FlowJobScheduler.create(dataSource(), Map.of(),
                new FlowJobSchedulerSettings(TEST_POLLING_INTERVAL, 1))) {

            assertThat(noHandlers.nextExecution(UUID.randomUUID(), FlowJobKind.POLL_MERGE_TICK))
                    .isEmpty();
        }
    }

    private UUID newFlow() {
        UUID flowId = UUID.randomUUID();
        flows.create(flowId);
        return flowId;
    }

    private void awaitAtLeast(FlowJobKind kind, int invocations) {
        await().atMost(Duration.ofSeconds(20))
                .pollInterval(Duration.ofMillis(20))
                .until(() -> handlers.get(kind).invocations.get() >= invocations);
    }

    private String taskDataOf(UUID flowId, FlowJobKind kind) {
        return dsl.fetchSingle(
                        "select convert_from(task_data, 'UTF8') as data from scheduled_tasks"
                                + " where task_instance = ?", FlowJobScheduler.instanceIdOf(flowId, kind))
                .get("data", String.class);
    }

    private int scheduledRowCount(UUID flowId, FlowJobKind kind) {
        return dsl.fetchSingle("select count(*) from scheduled_tasks where task_instance = ?",
                        FlowJobScheduler.instanceIdOf(flowId, kind))
                .get(0, Integer.class);
    }

    private int consecutiveFailuresOf(UUID flowId, FlowJobKind kind) {
        return dsl.fetchSingle(
                        "select coalesce(consecutive_failures, 0) as failures from scheduled_tasks"
                                + " where task_instance = ?", FlowJobScheduler.instanceIdOf(flowId, kind))
                .get("failures", Integer.class);
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            if (!latch.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("blocked job was never released");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static final class RecordingHandler implements FlowJobHandler {

        private final AtomicInteger invocations = new AtomicInteger();
        private final ConcurrentLinkedQueue<UUID> flowIds = new ConcurrentLinkedQueue<>();
        private final CountDownLatch released = new CountDownLatch(1);
        private volatile Long expectedLockKey;
        private volatile boolean lockWasHeld;
        private volatile boolean fail;
        private volatile boolean block;

        void assertLockHeldFor(long lockKey) {
            this.expectedLockKey = lockKey;
        }

        void failEveryTime() {
            this.fail = true;
        }

        /** Keeps the job's execution picked and running until {@link #release}. */
        void blockUntilReleased() {
            this.block = true;
        }

        void release() {
            released.countDown();
        }

        @Override
        public void run(UUID flowId, DSLContext lockedContext) {
            flowIds.add(flowId);
            if (expectedLockKey != null) {
                lockWasHeld = lockedContext.fetchSingle(
                                "select count(*) > 0 as held from pg_locks where locktype = 'advisory'"
                                        + " and objid = ? and pid = pg_backend_pid()", expectedLockKey)
                        .get("held", Boolean.class);
            }
            invocations.incrementAndGet();
            if (fail) {
                throw new IllegalStateException("simulated job failure");
            }
            if (block) {
                awaitLatch(released);
            }
        }
    }
}
