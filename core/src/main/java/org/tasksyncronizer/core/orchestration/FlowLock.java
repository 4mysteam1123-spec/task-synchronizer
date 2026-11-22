package org.tasksyncronizer.core.orchestration;

import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;

/**
 * Per-flow processing exclusivity across concurrently running instances
 * (D34, N11): every job that mutates a flow's {@code entity_pair} rows —
 * poll/merge tick, initial load, revision replay, cross-flow-lookup recompute
 * tick — runs through here, holding that flow's Postgres advisory lock for
 * the job's duration.
 *
 * <p>Three properties this design gets from the database rather than from
 * application logic:
 * <ul>
 *   <li><b>No liveness protocol.</b> The lock is session-scoped, so it is
 *       released whenever the connection goes away — clean shutdown, crash,
 *       or network partition alike. There is deliberately no TTL and no
 *       heartbeat anywhere in this class: a lease scheme would need both, and
 *       would leave a window in which a dead node's lock is known-stale but
 *       not yet reclaimable.</li>
 *   <li><b>No per-pair locking.</b> A flow's pairs are only ever mutated
 *       during that flow's processing, so flow-level exclusivity is
 *       sufficient; {@code SELECT ... FOR UPDATE} on individual pairs would
 *       be redundant machinery (D34). Concurrency <em>within</em> the
 *       lock-holding node is in-process and stays this node's business.</li>
 *   <li><b>No collision between flows.</b> The key comes from {@code
 *       flow.lock_key}, a sequence-backed unique column, never from hashing
 *       {@code flow_id} (D120).</li>
 * </ul>
 *
 * <p>A node that does not get the lock skips the cycle ({@code false}) rather
 * than waiting for it: the work is recurring, so the next tick will pick it
 * up, and blocking would tie up a scheduler thread behind another node's job.
 *
 * <p>Note that Postgres session advisory locks are counted, so nesting a
 * second {@code tryRunExclusively} for the same flow inside a running job
 * would take a <em>different</em> pooled connection and simply lose the race
 * against itself. Job bodies therefore never re-enter this wrapper.
 */
public final class FlowLock {

    private static final Logger LOG = LoggerFactory.getLogger(FlowLock.class);

    private final DataSource dataSource;

    public FlowLock(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /**
     * Runs {@code work} while holding {@code flowId}'s advisory lock.
     *
     * @return {@code true} if the lock was acquired and the work ran,
     *         {@code false} if another node holds the flow and this cycle was
     *         skipped
     * @throws UnknownFlowException if the flow has no {@code flow} row, and so
     *         no lock key to be exclusive on
     */
    public boolean tryRunExclusively(UUID flowId, FlowWork work) {
        return tryRunReleasably(flowId, (locked, window) -> work.run(locked));
    }

    /**
     * The same, for the one kind of job that is allowed to put the lock down
     * while it works an external system and take it up again (D145, ORCH-3).
     *
     * <p>The window it is handed releases and re-acquires <b>on this same
     * connection</b>, which is what makes the re-acquisition meaningful: a
     * Postgres session advisory lock belongs to its session, so a second
     * connection taking «the same» lock would be a different holder and the
     * work would resume outside the exclusivity it thinks it has.
     *
     * <p>Re-acquisition blocks. See {@link FlowLockWindow#outsideTheLock}.
     */
    public boolean tryRunReleasably(UUID flowId, ReleasableFlowWork work) {
        try (Connection connection = dataSource.getConnection()) {
            DSLContext locked = DSL.using(connection, SQLDialect.POSTGRES);
            long lockKey = new FlowRepository(locked).findLockKey(flowId)
                    .orElseThrow(() -> new UnknownFlowException(flowId));

            if (!acquire(locked, lockKey)) {
                // Said by the job's own boundary (FlowJobLogging) and not here:
                // that line carries how long the attempt took, and two DEBUG
                // lines about one skip from two loggers is the noise this
                // capability's audit set out to remove.
                return false;
            }
            try {
                work.run(locked, window(locked, lockKey, flowId));
            } catch (RuntimeException | Error failure) {
                // Release still has to happen, but it must not become the
                // exception the caller sees: a job that broke its connection
                // will usually fail the unlock too, and the job's own failure
                // is the one worth having in the logs.
                try {
                    release(locked, lockKey, flowId);
                } catch (RuntimeException | Error releaseFailure) {
                    failure.addSuppressed(releaseFailure);
                }
                throw failure;
            }
            release(locked, lockKey, flowId);
            return true;
        } catch (SQLException e) {
            throw new FlowLockException("Could not obtain a connection to lock flow " + flowId, e);
        }
    }

    /**
     * What a lock-releasing job kind is handed (ORCH-3): unlock, work, lock
     * again — and lock again even when the work threw, because the caller's
     * {@code finally} still has bookkeeping to do under the lock and the
     * release below still has a lock to release.
     */
    private static FlowLockWindow window(DSLContext locked, long lockKey, UUID flowId) {
        return new FlowLockWindow() {
            @Override
            public <T> T outsideTheLock(java.util.function.Supplier<T> work) {
                release(locked, lockKey, flowId);
                try {
                    return work.get();
                } finally {
                    // Blocking, not try-and-give-up: the job has to record what
                    // it did to somebody else's system, and a tick that gave up
                    // here would leave uploaded bytes with no reference for
                    // them. That is recoverable by content on the next tick
                    // (LINK-29.2) and paying for it routinely would be a
                    // choice.
                    locked.execute("select pg_advisory_lock(?)", lockKey);
                }
            }
        };
    }

    private static boolean acquire(DSLContext locked, long lockKey) {
        return locked.fetchSingle("select pg_try_advisory_lock(?)", lockKey)
                .get(0, Boolean.class);
    }

    private static void release(DSLContext locked, long lockKey, UUID flowId) {
        // Closing the connection would release the lock anyway; unlocking
        // explicitly keeps a pooled connection from carrying the lock into
        // whatever borrows it next.
        boolean released = locked.fetchSingle("select pg_advisory_unlock(?)", lockKey)
                .get(0, Boolean.class);
        if (!released) {
            LOG.warn("Advisory lock for flow {} was already gone when its job finished", flowId);
        }
    }
}
