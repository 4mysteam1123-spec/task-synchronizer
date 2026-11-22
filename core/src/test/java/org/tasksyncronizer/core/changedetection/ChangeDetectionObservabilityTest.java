package org.tasksyncronizer.core.changedetection;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.PageCursor;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;
import org.tasksyncronizer.core.initialload.LoadProgressRepository;
import org.tasksyncronizer.core.pair.DeferredOperations;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tasks 6.1, 6.2 and 6.2a: what an operator can see (CD-12, CD-17, D39, D43).
 *
 * <p>Two measurements catching two failures. The lag distribution says whether Δ
 * is still wide enough for a source whose visibility lag has grown — a failure
 * that is otherwise entirely silent, because a record missed by a narrow window
 * never reaches the engine at all. The watermark's age says whether polling is
 * happening — a failure the first cannot see, since a cycle that stopped
 * publishes no lags and "no lags" reads exactly like "nothing is wrong".
 */
class ChangeDetectionObservabilityTest extends AbstractChangeDetectionPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final Instant NOON = Instant.parse("2026-09-04T12:00:00Z");

    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final WatermarkRepository watermarks = new WatermarkRepository();
    private final MeterRegistry registry = new SimpleMeterRegistry();

    /**
     * D39. A record reached only because the query started Δ earlier is the
     * population the window exists for; its distance behind the watermark is
     * what says whether the window still covers the source's real lag.
     */
    @Test
    void aNewRecordFoundInsideTheOverlapWindowPublishesItsLag() {
        UUID flowId = backfilledFlow();
        PollingFakeConnector external = PollingFakeConnector.empty()
                .holding("EXT-1", NOON.plusSeconds(600));
        cycle(external, NOON.plusSeconds(10_000)).run(flowId, dsl());
        // The first cycle dealt with EXT-1, so it has a pair — which is what the
        // real sink would have left behind and what makes the second cycle's
        // re-delivery of it a re-delivery rather than a discovery.
        pair(flowId, "EXT-1");

        // Committed late by the source and only now visible: five minutes behind
        // the watermark the first cycle observed.
        external.holding("EXT-2", NOON.plusSeconds(300));
        cycle(external, NOON.plusSeconds(20_000)).run(flowId, dsl());

        assertThat(registry.find("change_detection.detection_lag").timer())
                .isNotNull()
                .satisfies(timer -> {
                    assertThat(timer.count()).isEqualTo(1);
                    assertThat(timer.max(TimeUnit.SECONDS))
                            .as("EXT-2 was modified 300s before the watermark the last cycle left")
                            .isEqualTo(300.0);
                });
    }

    /**
     * The overlap window re-delivers processed records on every cycle by design
     * (D4). Counting them would fill the distribution with the same records at a
     * lag that only grows as the watermark moves, and the reading CD-12.1 asks
     * for — "is the distribution reaching Δ" — would become meaningless.
     */
    @Test
    void aRecordRedeliveredInsideTheWindowDoesNotEnterTheDistribution() {
        UUID flowId = backfilledFlow();
        PollingFakeConnector external = PollingFakeConnector.empty()
                .holding("EXT-1", NOON.plusSeconds(600));
        // A pair for it: the engine has already dealt with this record.
        pair(flowId, "EXT-1");

        cycle(external, NOON.plusSeconds(10_000)).run(flowId, dsl());
        cycle(external, NOON.plusSeconds(20_000)).run(flowId, dsl());

        assertThat(registry.find("change_detection.detection_lag").timer())
                .satisfiesAnyOf(
                        timer -> assertThat(timer).isNull(),
                        timer -> assertThat(timer.count()).isZero());
    }

    /**
     * D43 / CD-12.2. Published as an instant and read at scrape time, so the age
     * keeps growing while nothing polls — the reading that catches a cycle that
     * stopped. Recorded as an age here instead, it would freeze at whatever it
     * was when polling stopped, which is the one value that would say nothing is
     * wrong.
     */
    @Test
    void theWatermarksAgeIsPublishedAsAGaugeThatKeepsGrowingWhenNothingPolls() {
        UUID flowId = backfilledFlow();
        PollingFakeConnector external = PollingFakeConnector.empty().holding("EXT-1", NOON);
        java.util.concurrent.atomic.AtomicReference<Instant> now =
                new java.util.concurrent.atomic.AtomicReference<>(NOON.plusSeconds(60));
        ChangeDetectionMetrics metrics = ChangeDetectionMetrics.micrometer(registry, movingClock(now));

        cycle(external, NOON.plusSeconds(60), metrics).run(flowId, dsl());

        assertThat(registry.find("change_detection.watermark_age").gauge())
                .isNotNull()
                .satisfies(gauge -> assertThat(gauge.value()).isEqualTo(60.0));

        now.set(NOON.plusSeconds(3600));
        assertThat(registry.find("change_detection.watermark_age").gauge().value())
                .as("nothing polled in between; the age is what grew, and that is the signal")
                .isEqualTo(3600.0);
    }

    @Test
    @DisplayName("CD-20.3: устаревание вотермарки неопрашиваемой стороны не публикуется")
    void theStalenessOfAnUnpolledSidesWatermarkIsNotPublished() {
        UUID flowId = backfilledFlowWithTheOwnSideUnpolled();
        // The row a side keeps from before it stopped being polled (CD-20.2):
        // frozen, and published it would read as a flow hopelessly behind.
        watermarks.advance(dsl(), flowId, TASK, SideLabel.A, PollMergeCycle.DEFAULT_SCOPE,
                ScopeDescriptor.everything(), NOON.minus(Duration.ofDays(30)), NOON.minus(Duration.ofDays(30)));
        PollingFakeConnector external = PollingFakeConnector.empty().holding("EXT-1", NOON);

        cycle(external, NOON.plusSeconds(60)).run(flowId, dsl());

        assertThat(registry.find("change_detection.watermark_age").tag("side", "B").gauge())
                .as("опрашиваемая сторона публикует своё, как прежде — иначе проверка ниже"
                        + " проходила бы оттого, что не публикуется ничего")
                .isNotNull();
        assertThat(registry.find("change_detection.watermark_age").tag("side", "A").gauge())
                .as("снятый в одном месте сигнал не должен звонить из другого: возраст приостановленного"
                        + " перечисления — не отставание")
                .isNull();
    }

    /**
     * Task 6.2a / CD-17. The target changes no polling behavior — the lever is
     * the deployment's poll interval — so what it must do is be *visible*
     * beside the age, tagged the same way, so that "is this flow meeting its
     * target" is one expression rather than a number an operator has to
     * remember.
     */
    @Test
    void theFlowsDeclaredPropagationTargetIsPublishedBesideTheAge() {
        UUID flowId = backfilledFlow("""
                "propagationLag": {"target": "PT5M"},""");
        PollingFakeConnector external = PollingFakeConnector.empty().holding("EXT-1", NOON);

        cycle(external, NOON.plusSeconds(60)).run(flowId, dsl());

        assertThat(registry.find("change_detection.propagation_target").gauge())
                .isNotNull()
                .satisfies(gauge -> assertThat(gauge.value()).isEqualTo(300.0));
    }

    @Test
    void aFlowDeclaringNoTargetPublishesTheFifteenMinuteDefault() {
        UUID flowId = backfilledFlow();
        PollingFakeConnector external = PollingFakeConnector.empty().holding("EXT-1", NOON);

        cycle(external, NOON.plusSeconds(60)).run(flowId, dsl());

        assertThat(registry.find("change_detection.propagation_target").gauge().value())
                .as("N7's own figure, so a flow that declares nothing is still comparable")
                .isEqualTo(900.0);
    }

    /**
     * The other side of the gauge that keeps growing: a flow an operator
     * <em>meant</em> to stop must stop publishing.
     *
     * <p>The gauge above is the alert {@code docs/deployment.md} asks for —
     * "growing steadily for one flow's row means polling has stopped". Left
     * registered after a stop, that alert says the same thing about a flow doing
     * exactly what it was told as about a flow that broke, for the life of the
     * process and with no way to clear it.
     */
    @Test
    void aStoppedFlowsMetersAreDroppedRatherThanGrowingForEver() {
        UUID flowId = backfilledFlow();
        PollingFakeConnector external = PollingFakeConnector.empty().holding("EXT-1", NOON);
        ChangeDetectionMetrics metrics = ChangeDetectionMetrics.micrometer(
                registry, Clock.fixed(NOON.plusSeconds(60), ZoneOffset.UTC));

        cycle(external, NOON.plusSeconds(60), metrics).run(flowId, dsl());
        assertThat(registry.find("change_detection.watermark_age").gauge()).isNotNull();
        assertThat(registry.find("change_detection.propagation_target").gauge()).isNotNull();

        metrics.forget(flowId);

        assertThat(registry.find("change_detection.watermark_age").gauge())
                .as("a series that disappears is how a scrape says 'this flow is not being polled'; "
                        + "one that keeps growing says 'this flow is broken'")
                .isNull();
        assertThat(registry.find("change_detection.propagation_target").gauge()).isNull();
    }

    /** And it drops that flow's meters only. */
    @Test
    void forgettingOneFlowLeavesAnotherFlowsMetersAlone() {
        UUID stopped = backfilledFlow();
        UUID running = backfilledFlow();
        ChangeDetectionMetrics metrics = ChangeDetectionMetrics.micrometer(
                registry, Clock.fixed(NOON.plusSeconds(60), ZoneOffset.UTC));
        cycle(PollingFakeConnector.empty().holding("EXT-1", NOON), NOON.plusSeconds(60), metrics)
                .run(stopped, dsl());
        cycle(PollingFakeConnector.empty().holding("EXT-2", NOON), NOON.plusSeconds(60), metrics)
                .run(running, dsl());

        metrics.forget(stopped);

        assertThat(registry.find("change_detection.watermark_age")
                .tag("flow", running.toString()).gauge()).isNotNull();
        assertThat(registry.find("change_detection.watermark_age")
                .tag("flow", stopped.toString()).gauge()).isNull();
    }

    /**
     * A sentinel timestamp must not take the scrape endpoint down.
     *
     * <p>{@code 0001-01-01T00:00:00Z} is what an unset .NET {@code DateTime}
     * serializes to, and TFS is of that shape. Two millennia is beyond what
     * {@link java.time.Duration#toNanos()} can hold — and a gauge's value
     * function runs on the <em>scraping</em> thread, at every scrape, so one
     * such watermark would stop every metric this process publishes rather than
     * publish one absurd number.
     *
     * <p>Asserted on the adapter rather than through a cycle, and deliberately:
     * what has to survive the value is the instrument, and the poll cycle's own
     * lower bound (the watermark less Δ) is not what keeps such a value out —
     * it is the external system's listing, which the platform does not control.
     */
    @Test
    void aSentinelWatermarkIsPublishedRatherThanRaisingAtEveryScrape() {
        ChangeDetectionMetrics metrics = ChangeDetectionMetrics.micrometer(
                registry, Clock.fixed(NOON, ZoneOffset.UTC));

        metrics.watermarkObserved(UUID.randomUUID(), TASK, SideLabel.B,
                PollMergeCycle.DEFAULT_SCOPE, Instant.parse("0001-01-01T00:00:00Z"));

        assertThat(registry.find("change_detection.watermark_age").gauge())
                .isNotNull()
                .satisfies(gauge -> assertThat(gauge.value())
                        .as("roughly two millennia, which is the truth about a record whose source "
                                + "left its timestamp unset")
                        .isGreaterThan(6.3e10));
    }

    /** The same magnitude through the lag timer, which would raise on the job thread. */
    @Test
    void aSentinelDetectionLagIsRecordedRatherThanAbortingTheCycle() {
        ChangeDetectionMetrics metrics = ChangeDetectionMetrics.micrometer(
                registry, Clock.fixed(NOON, ZoneOffset.UTC));

        metrics.detectionLag(UUID.randomUUID(), TASK, SideLabel.B, Duration.ofDays(740_000));

        assertThat(registry.find("change_detection.detection_lag").timer())
                .as("a throw here travels out of the poll loop and leaves the cycle short of its "
                        + "watermark commit, every tick")
                .isNotNull()
                .satisfies(timer -> assertThat(timer.count()).isEqualTo(1));
    }

    /** A pair naming one source record, as the sink would have left behind. */
    private void pair(UUID flowId, String externalId) {
        new PairLifecycle(Clock.fixed(NOON, ZoneOffset.UTC), DeferredOperations.unavailable())
                .createPending(dsl(), new org.tasksyncronizer.core.pair.EntityPairIdentity(
                        flowId, TASK, null, externalId));
    }

    // --- wiring -----------------------------------------------------------

    private static Clock movingClock(java.util.concurrent.atomic.AtomicReference<Instant> now) {
        return new Clock() {
            @Override
            public java.time.ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };
    }

    private PollMergeCycle cycle(PollingFakeConnector external, Instant now) {
        return cycle(external, now, ChangeDetectionMetrics.micrometer(registry));
    }

    private PollMergeCycle cycle(
            PollingFakeConnector external, Instant now, ChangeDetectionMetrics metrics) {

        Connectors connectors = Connectors.of(
                Map.of("own-system", PollingFakeConnector.empty(), "jira", external));
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        return new PollMergeCycle(
                configs,
                connectors,
                watermarks,
                new LoadProgressRepository(),
                new EntityPairRepository(),
                (record, context) -> false,
                PollBudget.of(100, Duration.ofHours(1)),
                new SkippedPairSweep(connectors,
                        new PairLifecycle(clock, DeferredOperations.unavailable()),
                        IncidentIntake.logging(), clock),
                metrics,
                clock);
    }

    private UUID backfilledFlow() {
        return backfilledFlow("");
    }

    private UUID backfilledFlow(String flowSections) {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, read("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 %s
                 "selections": {"task": {"changeDetection": {"overlapWindow": "PT30M"}}}}"""
                .formatted(flowSections)), 0);
        new LoadProgressRepository().commit(dsl(), flowId, TASK, SideLabel.B,
                PollMergeCycle.DEFAULT_SCOPE, ScopeDescriptor.everything(), Optional.<PageCursor>empty());
        return flowId;
    }

    private UUID backfilledFlowWithTheOwnSideUnpolled() {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, read("""
                {"sides": {"A": {"connector": "own-system", "own": true, "polled": false},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {"changeDetection": {"overlapWindow": "PT30M"}}}}"""), 0);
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
