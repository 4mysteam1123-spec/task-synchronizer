package org.tasksyncronizer.core.initialload;

import io.micrometer.core.instrument.MeterRegistry;

import java.util.UUID;

/**
 * What a load reports about its own progress (D89).
 *
 * <p>Counted in <em>writes to the target system</em>, not in entities. The two
 * differ by the depth of the source's history — the risk §11 names — and an
 * operator sizing a maintenance window from a per-entity figure under-counts a
 * deeply-versioned dataset by an order of magnitude.
 *
 * <p>Deliberately not a rate limiter or a pacer. Adapting to load is the
 * connector's throttle, backoff and circuit breaker (D19), and initial load is
 * only permitted the one adaptation D61 already gives it there; a second
 * mechanism here would back off against a limit it cannot see.
 */
public interface LoadMetrics {

    /** One write issued to the target system: a create, or one revision's update. */
    void write(UUID flowId, String selection);

    /** One source record read by a batch. */
    void recordRead(UUID flowId, String selection);

    /** For a deployment with no meter registry — the load runs, unreported. */
    static LoadMetrics none() {
        return new LoadMetrics() {

            @Override
            public void write(UUID flowId, String selection) {
            }

            @Override
            public void recordRead(UUID flowId, String selection) {
            }
        };
    }

    static LoadMetrics micrometer(MeterRegistry registry) {
        return new LoadMetrics() {

            @Override
            public void write(UUID flowId, String selection) {
                registry.counter("initial_load.writes",
                        "flow", flowId.toString(), "selection", selection).increment();
            }

            @Override
            public void recordRead(UUID flowId, String selection) {
                registry.counter("initial_load.records_read",
                        "flow", flowId.toString(), "selection", selection).increment();
            }
        };
    }
}
