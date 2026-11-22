package org.tasksyncronizer.core.changedetection;

import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.TimeGauge;

import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * What steady-state polling reports about how far behind it is (D39, D43, N7).
 *
 * <p>Two measurements, because they catch two different failures and one cannot
 * stand in for the other. {@link #detectionLag} says how deep inside the overlap
 * window records are arriving — a distribution piling up at Δ means the real
 * visibility lag has grown past the window, so records beyond it are being lost
 * <em>silently</em> (D39). {@link #watermarkObserved} feeds a gauge of the
 * watermark's own age, which catches the blunter failure the first cannot see at
 * all: polling that stopped altogether reports no lags, and a metric nobody is
 * publishing looks exactly like a metric reporting nothing wrong (D43).
 */
public interface ChangeDetectionMetrics {

    /**
     * How far behind the previous cycle's newest observation a genuinely new
     * record sat (D39).
     *
     * <p>Reckoned against the watermark <em>as it stood when the cycle started</em>,
     * not against the clock: that is what bounds the distribution at Δ and makes
     * the right-hand edge readable. "Genuinely new" means a record no
     * {@code entity_pair} row of this flow names — re-deliveries inside the
     * overlap window are the ordinary case (D4) and counting them would fill the
     * distribution with records whose lag says nothing about the source.
     */
    void detectionLag(UUID flowId, String selection, SideLabel side, Duration lag);

    /**
     * The watermark a cycle just committed, for the staleness gauge (D43).
     *
     * <p>Published as an <em>instant</em> rather than as an age, so the gauge is
     * computed at scrape time. An age recorded here would freeze the moment the
     * cycle stopped running, and a frozen staleness gauge is precisely the
     * reading that would say nothing is wrong.
     */
    void watermarkObserved(UUID flowId, String selection, SideLabel side, String scope, Instant watermark);

    /**
     * The propagation delay this flow declared it is aiming at (N7, CD-17).
     *
     * <p>Published beside the staleness gauge and tagged the same way, so
     * "is this flow meeting its target" is one expression over two series rather
     * than a number an operator has to remember. The target changes no polling
     * behavior: the lever that achieves it is the deployment's poll interval.
     */
    void propagationTarget(UUID flowId, Duration target);

    /**
     * Drops every instrument this flow published, because it has stopped doing
     * work (CD-16.3).
     *
     * <p>The staleness gauge is the reason this exists, and removing it is not
     * tidiness. A gauge re-reads its holder at every scrape, so a flow an
     * operator deliberately stopped would go on publishing an age that grows
     * for ever — and the alert {@code docs/deployment.md} asks for on exactly
     * that shape ("growing steadily for one flow's row means polling has
     * stopped") would burn permanently, saying about a flow that is doing what
     * it was told the same thing it says about a flow that broke.
     *
     * <p><b>What it does not reach.</b> A meter registry is one process's, and
     * a flow is stopped through whichever node served the request, so on a
     * multi-node deployment the other nodes keep publishing the last value they
     * held until they are restarted. Written down rather than papered over: the
     * residue is bounded by a restart, and the alternative — every node polling
     * the database at scrape time to ask whether a flow is still active — pays
     * a query per series to fix a stale reading.
     */
    void forget(UUID flowId);

    /** For a deployment with no meter registry — the cycle runs, unreported. */
    static ChangeDetectionMetrics none() {
        return new ChangeDetectionMetrics() {

            @Override
            public void detectionLag(UUID flowId, String selection, SideLabel side, Duration lag) {
            }

            @Override
            public void watermarkObserved(
                    UUID flowId, String selection, SideLabel side, String scope, Instant watermark) {
            }

            @Override
            public void propagationTarget(UUID flowId, Duration target) {
            }

            @Override
            public void forget(UUID flowId) {
            }
        };
    }

    static ChangeDetectionMetrics micrometer(MeterRegistry registry) {
        return micrometer(registry, Clock.systemUTC());
    }

    /**
     * @param clock what the staleness gauge measures {@code now} by. Injected so
     *             the gauge is testable; the watermark itself never comes from
     *             here (D37), only the reading of how old it is
     */
    static ChangeDetectionMetrics micrometer(MeterRegistry registry, Clock clock) {
        Map<Tags, AtomicReference<Instant>> watermarks = new ConcurrentHashMap<>();
        Map<UUID, AtomicReference<Duration>> targets = new ConcurrentHashMap<>();

        return new ChangeDetectionMetrics() {

            @Override
            public void detectionLag(UUID flowId, String selection, SideLabel side, Duration lag) {
                // Milliseconds, not the Duration overload, which converts to
                // nanoseconds and raises above +/-292 years. The lag is the gap
                // between a record's own updated_at and the watermark, so its
                // size is the external system's to decide: a sentinel timestamp
                // (.NET's 0001-01-01, which is what an unset DateTime
                // serializes to, and TFS is of that shape) makes it two
                // millennia. Micrometer converts the amount itself and
                // saturates rather than raising, so an absurd reading lands in
                // the top bucket instead of killing the tick that recorded it.
                registry.timer("change_detection.detection_lag",
                                "flow", flowId.toString(), "selection", selection, "side", side.name())
                        .record(lag.toMillis(), TimeUnit.MILLISECONDS);
            }

            @Override
            public void watermarkObserved(
                    UUID flowId, String selection, SideLabel side, String scope, Instant watermark) {

                Tags tags = Tags.of("flow", flowId.toString(), "selection", selection,
                        "side", side.name(), "scope", scope);
                // Registered once per key and then only updated. A gauge holds
                // its source and re-reads it at scrape time, which is the whole
                // point here: the age keeps growing while nothing is polling.
                watermarks.computeIfAbsent(tags, key -> {
                    AtomicReference<Instant> holder = new AtomicReference<>(watermark);
                    TimeGauge.builder("change_detection.watermark_age", holder, TimeUnit.SECONDS,
                                    value -> secondsBetween(value.get(), clock.instant()))
                            .tags(key)
                            .register(registry);
                    return holder;
                }).set(watermark);
            }

            @Override
            public void propagationTarget(UUID flowId, Duration target) {
                targets.computeIfAbsent(flowId, key -> {
                    AtomicReference<Duration> holder = new AtomicReference<>(target);
                    TimeGauge.builder("change_detection.propagation_target", holder, TimeUnit.SECONDS,
                                    value -> seconds(value.get()))
                            .tags("flow", key.toString())
                            .register(registry);
                    return holder;
                }).set(target);
            }

            @Override
            public void forget(UUID flowId) {
                String flow = flowId.toString();
                watermarks.keySet().removeIf(tags -> {
                    if (!flow.equals(tags.stream()
                            .filter(tag -> "flow".equals(tag.getKey()))
                            .map(io.micrometer.core.instrument.Tag::getValue)
                            .findFirst().orElse(null))) {
                        return false;
                    }
                    remove(registry, "change_detection.watermark_age", tags);
                    return true;
                });
                if (targets.remove(flowId) != null) {
                    remove(registry, "change_detection.propagation_target", Tags.of("flow", flow));
                }
            }
        };
    }

    private static void remove(MeterRegistry registry, String name, Tags tags) {
        Meter meter = registry.find(name).tags(tags).meter();
        if (meter != null) {
            registry.remove(meter);
        }
    }

    private static double secondsBetween(Instant watermark, Instant now) {
        return seconds(Duration.between(watermark, now));
    }

    /**
     * A duration as seconds, without going through nanoseconds.
     *
     * <p>{@link Duration#toNanos()} raises {@code ArithmeticException} beyond
     * &plusmn;292 years, and a gauge's value function raises <em>at scrape
     * time</em>, on the scraping thread, every scrape — so one absurd instant
     * would take the whole endpoint down rather than publish one absurd number.
     * Absurd instants are not hypothetical: {@code 0001-01-01T00:00:00Z} is
     * what an unset .NET {@code DateTime} serializes to, and a side whose only
     * observed record carried one makes that the watermark.
     */
    private static double seconds(Duration duration) {
        return duration.getSeconds() + duration.getNano() / 1_000_000_000.0;
    }
}
