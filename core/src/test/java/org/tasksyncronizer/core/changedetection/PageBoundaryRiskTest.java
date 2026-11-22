package org.tasksyncronizer.core.changedetection;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.ConnectorCapabilities;
import org.tasksyncronizer.core.connector.ConnectorLimitations;
import org.tasksyncronizer.core.connector.PartialUpdateSupport;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;
import org.tasksyncronizer.core.initialload.LoadProgressRepository;
import org.tasksyncronizer.core.initialload.LoadedRecord;
import org.tasksyncronizer.core.pair.DeferredOperations;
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
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tasks 3.3 and 3.4: the one thing idempotency does not cover (CD-10, D119).
 *
 * <p>Duplicates and skips are not two faces of one problem. A record delivered
 * twice is absorbed — that is what D4 is for, and the overlap window makes it
 * the ordinary case. A record <em>skipped</em> at a page boundary never reaches
 * the engine at all, so nothing downstream can absorb it, notice it, or report
 * it. Where a connector cannot promise a deterministic {@code id} tiebreak among
 * records sharing an {@code updated_at}, that skip is possible, and this
 * capability's answer is to declare it rather than to assume it away.
 */
class PageBoundaryRiskTest extends AbstractChangeDetectionPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final Instant NOON = Instant.parse("2026-09-04T12:00:00Z");

    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final WatermarkRepository watermarks = new WatermarkRepository();
    private final List<LoadedRecord> polled = new ArrayList<>();

    /** CD-10.1: the shortfall is describable, so a connector's README can carry it. */
    @Test
    void aConnectorThatCannotPromiseTheIdTiebreakDeclaresTheSkipRisk() {
        assertThat(ConnectorLimitations.describe("someTracker", capabilities(false)))
                .hasValueSatisfying(text -> {
                    assertThat(text).contains("supportsIdCursorPagination");
                    assertThat(text)
                            .as("the compensation is reconciliation, which does not depend on stable "
                                    + "ordering to catch a missed record eventually (D3)")
                            .contains("reconciliation");
                });
    }

    @Test
    void aConnectorThatCanPromiseItDeclaresNoSuchLimitation() {
        assertThat(ConnectorLimitations.describe("someTracker", capabilities(true)))
                .as("a limitation text that appears for every connector stops being read")
                .isEmpty();
    }

    /**
     * The risk, modelled rather than described. Three records share one
     * {@code updated_at}; the connector pages them two at a time and — having no
     * stable secondary sort — returns them in a different order on the second
     * page than it did on the first. The middle record is never delivered.
     *
     * <p>This test asserts the <b>loss</b>, on purpose. It is the documentation
     * CD-10 asks for: the failure is real, it is silent, and no amount of
     * idempotency downstream touches it. Should someone later declare
     * {@code supportsIdCursorPagination: true} for such a connector to make a
     * warning go away, this is what they would be claiming is impossible.
     */
    @Test
    void aRecordCanBeSkippedAtAPageBoundaryWhenTheOrderIsNotStable() {
        UUID flowId = flow();
        UnstableOrderConnector external = new UnstableOrderConnector(
                List.of("EXT-A", "EXT-B", "EXT-C"), NOON);

        cycle(external).run(flowId, dsl());

        assertThat(polled).extracting(record -> record.entity().id())
                .as("three records exist and three were delivered, so nothing about the count says "
                        + "anything is wrong — one arrived twice and one never arrived at all")
                .containsExactly("EXT-A", "EXT-B", "EXT-B")
                .doesNotContain("EXT-C");
    }

    /** CD-10.2: a duplicate across adjacent pages, by contrast, is free. */
    @Test
    void aDuplicateAcrossAdjacentPagesIsAbsorbedRatherThanBeingTheSameProblem() {
        UUID flowId = flow();
        RepeatingBoundaryConnector external = new RepeatingBoundaryConnector(NOON);

        cycle(external).run(flowId, dsl());

        assertThat(polled).extracting(record -> record.entity().id())
                .as("the same record twice is what idempotency is for; this is not the skip above "
                        + "in another form, and treating them as one problem is what CD-10 refuses")
                .containsExactly("EXT-1", "EXT-1", "EXT-2");
    }

    // --- wiring -----------------------------------------------------------

    private static ConnectorCapabilities capabilities(boolean idCursorPagination) {
        return ConnectorCapabilities.builder()
                .partialUpdate(PartialUpdateSupport.supported())
                .supportsIdCursorPagination(idCursorPagination)
                .build();
    }

    private PollMergeCycle cycle(org.tasksyncronizer.core.connector.Connector external) {
        Connectors connectors = Connectors.of(
                Map.of("own-system", PollingFakeConnector.empty(), "jira", external));
        Clock clock = Clock.fixed(NOON.plusSeconds(10_000), ZoneOffset.UTC);
        return new PollMergeCycle(
                configs,
                connectors,
                watermarks,
                new LoadProgressRepository(),
                new org.tasksyncronizer.core.pair.EntityPairRepository(),
                (record, context) -> polled.add(record),
                PollBudget.of(100, Duration.ofHours(1)),
                new SkippedPairSweep(connectors,
                        new PairLifecycle(clock, DeferredOperations.unavailable()),
                        IncidentIntake.logging(), clock),
                ChangeDetectionMetrics.none(),
                clock);
    }

    private UUID flow() {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, read("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {}}}"""), 0);
        // Past its backfill: steady-state polling begins where the load leaves
        // off (F17).
        new LoadProgressRepository().commit(dsl(), flowId, TASK,
                org.tasksyncronizer.core.flowconfig.SideLabel.B, PollMergeCycle.DEFAULT_SCOPE,
                org.tasksyncronizer.core.connector.ScopeDescriptor.everything(),
                java.util.Optional.empty());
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
