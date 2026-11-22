package org.tasksyncronizer.core.operatorconsole;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * What the console publishes to the deployment's existing observability
 * pipeline (OPS-15, D58, N9).
 *
 * <p><b>No new delivery channel.</b> Alerts travel the monitoring the platform
 * already has; this capability contributes the numbers an alert is written
 * against and nothing else. A second channel would be a second place to
 * configure, to silence and to forget.
 *
 * <p>Counted at the moment a cause fires, not derived from the table. The row
 * collapses repeats into one, which is what makes the table readable — and
 * exactly why a rate has to be measured where the firing happens: "one row"
 * says nothing about whether a fix took, while a rate that drops to zero says
 * it plainly.
 */
public interface IncidentMetrics {

    /**
     * One firing of one cause — including a repeat that only moved a counter.
     *
     * <p>The classifier is a tag and the cause detail is not: a detail carries
     * identifiers, and an identifier as a tag is unbounded cardinality in a
     * metrics store (one series per record).
     */
    void raised(UUID flowId, IncidentClassifier classifier);

    /**
     * How many distinct pairs the flow's worst open cause holds — the number the
     * threshold is compared against (OPS-11).
     *
     * <p>Published as a value pushed on each evaluation rather than as a gauge
     * over a supplier that reaches into the database, because the source is a
     * query under the flow's advisory lock: a registry scraping it on its own
     * schedule would run that query from a thread holding no lock, at a rate
     * nobody chose. The gauge itself is registered once per flow over a holder
     * this then writes into — see the implementation.
     */
    void worstOpenCause(UUID flowId, int pairs);

    /** For a deployment with no meter registry — the console runs, unreported. */
    static IncidentMetrics none() {
        return new IncidentMetrics() {

            @Override
            public void raised(UUID flowId, IncidentClassifier classifier) {
            }

            @Override
            public void worstOpenCause(UUID flowId, int pairs) {
            }
        };
    }

    static IncidentMetrics micrometer(MeterRegistry registry) {
        return new IncidentMetrics() {

            private final Map<UUID, AtomicInteger> worst = new ConcurrentHashMap<>();

            @Override
            public void raised(UUID flowId, IncidentClassifier classifier) {
                registry.counter("sync_incident.raised",
                        "flow", flowId.toString(), "classifier", classifier.name()).increment();
            }

            /**
             * Registered once per flow and then only updated. A gauge holds its
             * source and re-reads it at scrape time, so the number has to live
             * in something this can write into: {@code registry.gauge(name,
             * tags, number)} keeps a <em>weak</em> reference to the boxed value
             * and the registry de-duplicates by meter id, so every later call
             * would be dropped and the graph would sit for ever on the first
             * number published — or read NaN once that Integer was collected.
             * The cause climbing towards the threshold while the graph shows
             * three is precisely the picture this metric exists to prevent
             * (N9). The same shape as {@code ChangeDetectionMetrics}'.
             */
            @Override
            public void worstOpenCause(UUID flowId, int pairs) {
                worst.computeIfAbsent(flowId, key -> {
                    AtomicInteger holder = new AtomicInteger();
                    Gauge.builder("sync_incident.worst_cause_pairs", holder, AtomicInteger::get)
                            .tags("flow", key.toString())
                            .register(registry);
                    return holder;
                }).set(pairs);
            }
        };
    }
}
