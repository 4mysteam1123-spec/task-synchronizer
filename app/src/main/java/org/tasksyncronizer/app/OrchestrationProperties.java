package org.tasksyncronizer.app;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * Node-level scheduler settings. Nothing here is per-flow: a flow's own
 * interval lives in its scheduled row (D33), so these values are identical on
 * every instance of the JAR and say nothing about which flows exist.
 *
 * @param pollingInterval how often this node looks for due flow jobs
 * @param threads         how many flow jobs this node runs at once
 * @param heartbeatInterval how often a node running a job stamps its row as alive
 * @param missedHeartbeatsLimit how many heartbeats a row may miss before any node
 *                        runs its job again. Their product is how long a flow
 *                        stays unpolled after the node running its job dies
 *                        (#86) — two minutes by default, where the library's
 *                        own defaults left it half an hour
 */
@ConfigurationProperties("tasksyncronizer.orchestration")
record OrchestrationProperties(
        @DefaultValue("10s") Duration pollingInterval,
        @DefaultValue("10") int threads,
        @DefaultValue("30s") Duration heartbeatInterval,
        @DefaultValue("4") int missedHeartbeatsLimit) {
}
