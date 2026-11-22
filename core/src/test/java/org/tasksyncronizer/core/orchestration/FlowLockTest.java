package org.tasksyncronizer.core.orchestration;

import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/**
 * D34: per-flow exclusivity across nodes, enforced by a Postgres advisory
 * lock tied to the acquiring connection — no TTL, no heartbeat.
 */
class FlowLockTest extends AbstractOrchestrationPostgresTest {

    private DSLContext dsl;
    private FlowRepository flows;
    private FlowLock lock;

    @BeforeEach
    void setUp() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        flows = new FlowRepository(dsl);
        lock = new FlowLock(dataSource());
    }

    @Test
    void workRunsWhenTheFlowIsFree() {
        UUID flowId = UUID.randomUUID();
        flows.create(flowId);
        AtomicBoolean ran = new AtomicBoolean();

        boolean acquired = lock.tryRunExclusively(flowId, locked -> ran.set(true));

        assertThat(acquired).isTrue();
        assertThat(ran).isTrue();
    }

    @Test
    void anotherSessionCannotTakeTheLockWhileWorkIsRunning() {
        UUID flowId = UUID.randomUUID();
        long lockKey = flows.create(flowId);
        AtomicBoolean lockedOut = new AtomicBoolean();

        lock.tryRunExclusively(flowId, locked ->
                // A separate pooled connection — i.e. what a second node
                // looks like from the database's point of view.
                lockedOut.set(!tryAdvisoryLockOnItsOwnConnection(lockKey)));

        assertThat(lockedOut).as("advisory lock is session-scoped, not shared").isTrue();
    }

    @Test
    void theLockIsReleasedOnceWorkCompletes() {
        UUID flowId = UUID.randomUUID();
        long lockKey = flows.create(flowId);

        lock.tryRunExclusively(flowId, locked -> { });

        assertThat(tryAdvisoryLockOnItsOwnConnection(lockKey))
                .as("lock must not outlive the job that took it")
                .isTrue();
    }

    @Test
    void theLockIsReleasedWhenWorkFails() {
        UUID flowId = UUID.randomUUID();
        long lockKey = flows.create(flowId);

        assertThatThrownBy(() -> lock.tryRunExclusively(flowId, locked -> {
            throw new IllegalStateException("job blew up");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(tryAdvisoryLockOnItsOwnConnection(lockKey))
                .as("a failed job must not leave the flow permanently locked")
                .isTrue();
    }

    @Test
    void aFailingReleaseDoesNotReplaceTheJobsOwnFailure() {
        UUID flowId = UUID.randomUUID();
        flows.create(flowId);

        // A job that breaks its own connection and then fails: the unlock
        // afterwards cannot succeed either, and the release failure must not
        // become the exception the caller sees — the job's is the one that
        // explains what went wrong.
        assertThatThrownBy(() -> lock.tryRunExclusively(flowId, locked -> {
            int pid = locked.fetchSingle("select pg_backend_pid()").get(0, Integer.class);
            dsl.execute("select pg_terminate_backend(?)", pid);
            throw new IllegalStateException("job blew up");
        }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("job blew up")
                .satisfies(thrown -> assertThat(thrown.getSuppressed())
                        .as("the release failure is kept, not swallowed")
                        .isNotEmpty());
    }

    @Test
    void workSeesTheConnectionThatHoldsTheLock() {
        UUID flowId = UUID.randomUUID();
        long lockKey = flows.create(flowId);
        List<Boolean> heldByWorkSession = new ArrayList<>();

        lock.tryRunExclusively(flowId, locked -> heldByWorkSession.add(
                locked.fetchSingle("select count(*) > 0 as held from pg_locks"
                        + " where locktype = 'advisory' and objid = ?"
                        + " and pid = pg_backend_pid()", lockKey).get(0, Boolean.class)));

        assertThat(heldByWorkSession)
                .as("the flow's rows must be written over the same connection that holds its lock")
                .containsExactly(true);
    }

    @Test
    void aTerminatedBackendReleasesTheLockWithoutAnyTtl() throws Exception {
        UUID flowId = UUID.randomUUID();
        long lockKey = flows.create(flowId);

        // Deliberately outside the pool: the connection is about to be killed,
        // and a corpse handed back to Hikari would resurface in another test.
        try (Connection victim = unpooledConnection()) {
            DSLContext victimDsl = DSL.using(victim, SQLDialect.POSTGRES);
            int pid = victimDsl.fetchSingle("select pg_backend_pid()").get(0, Integer.class);
            assertThat(victimDsl.fetchSingle("select pg_try_advisory_lock(?)", lockKey)
                    .get(0, Boolean.class)).isTrue();
            assertThat(lock.tryRunExclusively(flowId, locked -> { }))
                    .as("flow is locked by the about-to-crash node")
                    .isFalse();

            // Kill the backend rather than closing the connection: a crashed
            // node does not get to run cleanup, and the lock still has to go.
            dsl.execute("select pg_terminate_backend(?)", pid);
        }

        // No TTL to wait out — the lock is gone as soon as Postgres finishes
        // tearing down the backend, so poll for exactly that.
        await().atMost(Duration.ofSeconds(10))
                .pollInterval(Duration.ofMillis(20))
                .until(() -> lock.tryRunExclusively(flowId, locked -> { }));
    }

    @Test
    void twoNodesRacingForOneFlowGiveExactlyOneWinner() throws Exception {
        UUID flowId = UUID.randomUUID();
        flows.create(flowId);
        CountDownLatch winnerInsideWork = new CountDownLatch(1);
        CountDownLatch loserFinished = new CountDownLatch(1);
        ExecutorService nodes = Executors.newFixedThreadPool(2);

        try {
            CompletableFuture<Boolean> nodeA = CompletableFuture.supplyAsync(
                    () -> lock.tryRunExclusively(flowId, locked -> {
                        winnerInsideWork.countDown();
                        awaitLatch(loserFinished);
                    }), nodes);

            assertThat(winnerInsideWork.await(10, TimeUnit.SECONDS))
                    .as("first node should get in")
                    .isTrue();

            AtomicBoolean loserRanWork = new AtomicBoolean();
            CompletableFuture<Boolean> nodeB = CompletableFuture.supplyAsync(
                    () -> lock.tryRunExclusively(flowId, locked -> loserRanWork.set(true)), nodes);

            assertThat(nodeB.get(10, TimeUnit.SECONDS))
                    .as("second node must skip the cycle, not block on it")
                    .isFalse();
            assertThat(loserRanWork)
                    .as("the node that lost the race must not touch the flow's rows")
                    .isFalse();

            loserFinished.countDown();
            assertThat(nodeA.get(10, TimeUnit.SECONDS)).isTrue();
        } finally {
            loserFinished.countDown();
            nodes.shutdownNow();
        }
    }

    @Test
    void differentFlowsRunConcurrently() throws Exception {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        flows.create(first);
        flows.create(second);
        CountDownLatch firstInsideWork = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService nodes = Executors.newFixedThreadPool(2);

        try {
            CompletableFuture<Boolean> firstJob = CompletableFuture.supplyAsync(
                    () -> lock.tryRunExclusively(first, locked -> {
                        firstInsideWork.countDown();
                        awaitLatch(release);
                    }), nodes);
            assertThat(firstInsideWork.await(10, TimeUnit.SECONDS)).isTrue();

            assertThat(lock.tryRunExclusively(second, locked -> { }))
                    .as("exclusivity is per flow (D34), not per service")
                    .isTrue();

            release.countDown();
            assertThat(firstJob.get(10, TimeUnit.SECONDS)).isTrue();
        } finally {
            release.countDown();
            nodes.shutdownNow();
        }
    }

    @Test
    void aJobForAnUnknownFlowIsRejected() {
        UUID neverCreated = UUID.randomUUID();

        assertThatThrownBy(() -> lock.tryRunExclusively(neverCreated, locked -> { }))
                .isInstanceOf(UnknownFlowException.class)
                .hasMessageContaining(neverCreated.toString());
    }

    private boolean tryAdvisoryLockOnItsOwnConnection(long lockKey) {
        try (Connection connection = dataSource().getConnection()) {
            DSLContext other = DSL.using(connection, SQLDialect.POSTGRES);
            boolean acquired = other.fetchSingle("select pg_try_advisory_lock(?)", lockKey)
                    .get(0, Boolean.class);
            if (acquired) {
                other.execute("select pg_advisory_unlock(?)", lockKey);
            }
            return acquired;
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("latch was never released");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
