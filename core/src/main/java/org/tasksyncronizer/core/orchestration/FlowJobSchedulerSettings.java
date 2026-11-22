package org.tasksyncronizer.core.orchestration;

import java.time.Duration;

/**
 * Node-level scheduler settings — how often this instance looks for due work
 * and how many jobs it runs at once.
 *
 * <p>Note what is <em>not</em> here: anything per-flow. A flow's interval is
 * part of its scheduled row (D33), so these settings are the same on every
 * node and say nothing about which flows exist.
 *
 * @param pollingInterval how often the node checks the task table for due
 *                        executions; also the upper bound on how long a
 *                        schedule change takes to be noticed by another node
 * @param threads         how many flow jobs this node runs concurrently
 * @param heartbeatInterval how often a node running a job stamps its row as
 *                        still alive
 * @param missedHeartbeatsLimit how many heartbeats a row may miss before any
 *                        node treats its execution as dead and runs it again.
 *                        Together with the interval this is how long a flow
 *                        stays unpolled after the node running its job dies
 *                        (#86): the library's own defaults, five minutes times
 *                        six, left a flow silently unpolled for half an hour
 *                        while every surface reported it active and scheduled.
 *                        The advisory lock needs no such timeout (ORCH-4); the
 *                        scheduler's row does
 */
public record FlowJobSchedulerSettings(
        Duration pollingInterval, int threads, Duration heartbeatInterval, int missedHeartbeatsLimit) {

    public static final Duration DEFAULT_HEARTBEAT_INTERVAL = Duration.ofSeconds(30);
    public static final int DEFAULT_MISSED_HEARTBEATS_LIMIT = 4;

    public static final FlowJobSchedulerSettings DEFAULTS =
            new FlowJobSchedulerSettings(Duration.ofSeconds(10), 10);

    /** Polling and threads chosen, heartbeat left at this platform's defaults. */
    public FlowJobSchedulerSettings(Duration pollingInterval, int threads) {
        this(pollingInterval, threads, DEFAULT_HEARTBEAT_INTERVAL, DEFAULT_MISSED_HEARTBEATS_LIMIT);
    }

    public FlowJobSchedulerSettings {
        if (pollingInterval == null || pollingInterval.isZero() || pollingInterval.isNegative()) {
            throw new IllegalArgumentException("pollingInterval must be positive: " + pollingInterval);
        }
        if (threads < 1) {
            throw new IllegalArgumentException("threads must be at least 1: " + threads);
        }
        if (heartbeatInterval == null || heartbeatInterval.isZero() || heartbeatInterval.isNegative()) {
            throw new IllegalArgumentException("heartbeatInterval must be positive: " + heartbeatInterval);
        }
        if (missedHeartbeatsLimit < 4) {
            // db-scheduler's own floor: fewer, and a node pausing for a garbage
            // collection is declared dead while it is still running the job.
            throw new IllegalArgumentException(
                    "missedHeartbeatsLimit must be at least 4: " + missedHeartbeatsLimit);
        }
    }
}
