package org.tasksyncronizer.core.changedetection;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.PageCursor;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;
import org.tasksyncronizer.core.initialload.LoadProgressRepository;
import org.tasksyncronizer.core.initialload.LoadedRecord;
import org.tasksyncronizer.core.pair.DeferredOperations;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Section 7: the cycle against the volume and the delay the platform commits to
 * (N3, N7, F1 — CD-15, CD-16, CD-17).
 *
 * <p><b>A simulation, and it says so.</b> The clock is virtual and the external
 * system is in-memory, so what is validated here is the <em>arithmetic</em> of
 * the mechanism — that a fixed poll interval and a fixed Δ, at the stated
 * volume, drain the source, keep the flow inside its declared target, and never
 * reach a state where the cycle stops. What it cannot validate is a real
 * system's throughput: how long a page of a real tracker takes is that
 * tracker's business, and a test that pretended otherwise would be measuring
 * this fixture. Stated rather than implied, because "the soak test passes" is
 * exactly the sentence someone would otherwise read as a capacity guarantee.
 */
class SteadyStateVolumeTest extends AbstractChangeDetectionPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final Instant MIDNIGHT = Instant.parse("2026-09-04T00:00:00Z");

    /** N3's assumption, as a number this test actually moves. */
    private static final int CHANGES_PER_DAY = 10_000;

    /** The deployment default (CD-13), and what these cycles advance the clock by. */
    private static final Duration POLL_INTERVAL = Duration.ofMinutes(1);

    /** N7's default, which a flow may tighten but not achieve by itself (CD-17). */
    private static final Duration PROPAGATION_TARGET = Duration.ofMinutes(15);

    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final WatermarkRepository watermarks = new WatermarkRepository();
    private final List<LoadedRecord> detected = new ArrayList<>();

    /**
     * CD-16 / task 7.1. A day's worth of changes at the steady-state volume,
     * detected by cycles running at the deployment default with the section's
     * default Δ — no tuning of either.
     */
    @Test
    void aDaysWorthOfSteadyStateChangesIsDetectedWithoutTuningTheDefaults() {
        UUID flowId = backfilledFlow("{}");
        PollingFakeConnector external = PollingFakeConnector.paging(200);
        // Spread evenly across the day, which is what "10 000 a day" means when
        // it is a load assumption rather than a burst.
        Duration between = Duration.ofDays(1).dividedBy(CHANGES_PER_DAY);
        for (int index = 0; index < CHANGES_PER_DAY; index++) {
            external.holding("EXT-" + index, MIDNIGHT.plus(between.multipliedBy(index)));
        }

        Instant now = MIDNIGHT;
        // A day of ticks, plus a margin: the assertion is that it drains, and
        // the margin is what makes "it did not" a failure rather than a timeout.
        long cycles = Duration.ofDays(1).dividedBy(POLL_INTERVAL) + 61;
        for (long tick = 0; tick < cycles; tick++) {
            cycle(external, now).run(flowId, dsl());
            now = now.plus(POLL_INTERVAL);
        }

        List<String> ids = detected.stream().map(record -> record.entity().id()).toList();
        assertThat(ids.stream().distinct().toList())
                .as("every record reached the engine; that is the property, and it is the only one "
                        + "the mechanism promises")
                .hasSize(CHANGES_PER_DAY);
        // The re-deliveries are not a defect to be asserted away — they are what
        // the overlap window *is*, and D4 is what makes them free. What is worth
        // pinning is the shape of their cost, because it is what makes a wider Δ
        // affordable: each cycle reaches Δ back from its own newest observation,
        // so the overhead is (change rate × Δ) per cycle and does not grow with
        // the size of the source. A cost that scaled with the source instead
        // would make Δ unaffordable on exactly the flows that need it most.
        long recordsWithinOneWindow = ChangeDetectionSettings.DEFAULTS.overlapWindow()
                .dividedBy(between) + 1;
        assertThat((ids.size() - CHANGES_PER_DAY) / (double) cycles)
                .as("per cycle, not in total: the overhead is the change rate times Δ")
                .isLessThanOrEqualTo(recordsWithinOneWindow);
        assertThat(watermarks.find(dsl(), flowId, TASK, SideLabel.B, PollMergeCycle.DEFAULT_SCOPE))
                .hasValueSatisfying(recorded -> assertThat(recorded.value())
                        .isEqualTo(MIDNIGHT.plus(between.multipliedBy(CHANGES_PER_DAY - 1))));
    }

    /**
     * CD-17 / task 7.2. The target is met by the deployment's interval, and the
     * flow's own declaration is what the shortfall would be measured against —
     * the flow carries no lever of its own.
     */
    @Test
    void aFlowAtSteadyStateVolumeStaysInsideTheFifteenMinutePropagationTarget() {
        UUID flowId = backfilledFlow("{}");
        PollingFakeConnector external = PollingFakeConnector.paging(200);
        Duration between = Duration.ofDays(1).dividedBy(CHANGES_PER_DAY);

        Instant now = MIDNIGHT;
        Duration worstLag = Duration.ZERO;
        for (int tick = 0; tick < 240; tick++) {
            // The source keeps producing while the engine polls, which is what
            // makes this a lag measurement rather than a drain.
            for (int index = 0; index < CHANGES_PER_DAY / (24 * 60); index++) {
                external.holding("EXT-" + tick + "-" + index,
                        now.plus(between.multipliedBy(index)));
            }
            now = now.plus(POLL_INTERVAL);
            cycle(external, now).run(flowId, dsl());

            Instant watermark = watermarks
                    .find(dsl(), flowId, TASK, SideLabel.B, PollMergeCycle.DEFAULT_SCOPE)
                    .orElseThrow().value();
            Duration lag = Duration.between(watermark, now);
            worstLag = lag.compareTo(worstLag) > 0 ? lag : worstLag;
        }

        assertThat(worstLag)
                .as("the target is reached by the deployment's poll interval, set from the strictest "
                        + "flow these nodes serve; the flow declares the goal and nothing else")
                .isLessThan(PROPAGATION_TARGET);
    }

    /**
     * CD-15 / task 7.3. There is no "done". A flow whose source has been quiet
     * for a long time keeps polling at its interval, and its watermark stays
     * exactly where the data last put it — it is not advanced to the clock to
     * make the flow look fresh, which is the shortcut D37 forbids and which
     * would blind the staleness alert.
     */
    @Test
    void aFlowWhoseSourceIsQuietKeepsPollingIndefinitelyAndNeverMarksItselfFinished() {
        UUID flowId = backfilledFlow("{}");
        PollingFakeConnector external = PollingFakeConnector.empty().holding("EXT-1", MIDNIGHT);

        Instant now = MIDNIGHT.plus(POLL_INTERVAL);
        cycle(external, now).run(flowId, dsl());
        Instant afterTheOnlyChange = watermarks
                .find(dsl(), flowId, TASK, SideLabel.B, PollMergeCycle.DEFAULT_SCOPE)
                .orElseThrow().value();

        for (int tick = 0; tick < 500; tick++) {
            now = now.plus(POLL_INTERVAL);
            cycle(external, now).run(flowId, dsl());
        }
        Instant lastTick = now;

        assertThat(external.sinceAskedFor())
                .as("500 quiet cycles later it is still asking; a cycle that stopped would be a flow "
                        + "that silently decided it was finished (F1)")
                .hasSize(501);
        assertThat(watermarks.find(dsl(), flowId, TASK, SideLabel.B, PollMergeCycle.DEFAULT_SCOPE))
                .hasValueSatisfying(recorded -> {
                    assertThat(recorded.value())
                            .as("nothing was observed, so nothing moved the bound")
                            .isEqualTo(afterTheOnlyChange);
                    assertThat(recorded.advancedAt())
                            .as("the row still records that the flow is alive, which is what tells "
                                    + "'the source is quiet' from 'this flow stopped polling'")
                            .isEqualTo(lastTick);
                });
    }

    // --- wiring -----------------------------------------------------------

    private PollMergeCycle cycle(PollingFakeConnector external, Instant now) {
        Connectors connectors = Connectors.of(
                Map.of("own-system", PollingFakeConnector.empty(), "jira", external));
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        return new PollMergeCycle(
                configs,
                connectors,
                watermarks,
                new LoadProgressRepository(),
                new EntityPairRepository(),
                (record, context) -> detected.add(record),
                // The deployment's own budget, not a generous one invented here:
                // what is being validated is that the shipped numbers cope.
                PollBudget.of(500, Duration.ofMinutes(2)),
                new SkippedPairSweep(connectors,
                        new PairLifecycle(clock, DeferredOperations.unavailable()),
                        IncidentIntake.logging(), clock),
                ChangeDetectionMetrics.none(),
                clock);
    }

    private UUID backfilledFlow(String selectionSections) {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, read("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": %s}}""".formatted(selectionSections)), 0);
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
