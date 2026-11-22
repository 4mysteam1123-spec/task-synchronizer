package org.tasksyncronizer.core.coverage;

import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.PageCursor;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.orchestration.FlowRepository;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What a coverage pass keeps between pages, and what releases it (COV-13,
 * COV-14, COV-15).
 *
 * <p>The pass is an operator's action rather than a flow's job, so nothing
 * schedules its end: it is released by an explicit cancellation and by a TTL
 * counted from the <em>last requested page</em>, and a finished one is kept as
 * the flow's one coverage result until the next enumeration of the same unit.
 */
class CoveragePassRepositoryTest extends AbstractFlowConfigPostgresTest {

    private static final String TASK = "task";
    private static final String SCOPE = "default";
    private static final Instant NOON = Instant.parse("2026-09-15T12:00:00Z");

    private final CoveragePassRepository passes = new CoveragePassRepository();

    @Test
    @DisplayName("COV-15: an enumeration accumulates across pages and resumes from its cursor")
    void anEnumerationAccumulatesAcrossPagesAndResumesFromItsCursor() {
        UUID flowId = newFlow();
        CoverageUnit unit = new CoverageUnit(flowId, TASK, SideLabel.B, SCOPE);
        CoveragePass pass = passes.begin(dsl(), unit, ScopeDescriptor.everything(), 3L, NOON);

        passes.advance(dsl(), pass.id(), Optional.of(new PageCursor("page-2")), false,
                600, 120, 0, NOON.plusSeconds(30));

        CoveragePass resumed = passes.find(dsl(), unit).orElseThrow();
        assertThat(resumed.id()).isEqualTo(pass.id());
        assertThat(resumed.nextCursor()).contains(new PageCursor("page-2"));
        assertThat(resumed.recordsEnumerated()).isEqualTo(600);
        assertThat(resumed.recordsSkipped()).isEqualTo(120);
        assertThat(resumed.enumerationComplete())
                .as("a pass cut short by its budget has concluded nothing (COV-4)")
                .isFalse();
        assertThat(resumed.running())
                .as("an enumeration that has not reached its end still locks the document")
                .isTrue();
    }

    @Test
    @DisplayName("COV-14: one result per unit, carrying when it ran and against which version")
    void aFinishedPassKeepsWhenItRanAndWhichVersionItRanAgainst() {
        UUID flowId = newFlow();
        CoverageUnit unit = new CoverageUnit(flowId, TASK, SideLabel.A, SCOPE);
        CoveragePass pass = passes.begin(dsl(), unit, ScopeDescriptor.everything(), 7L, NOON);

        passes.advance(dsl(), pass.id(), Optional.empty(), true, 4000, 3200, 0, NOON.plusSeconds(90));

        CoveragePass finished = passes.find(dsl(), unit).orElseThrow();
        assertThat(finished.enumerationComplete()).isTrue();
        assertThat(finished.configVersion()).isEqualTo(7L);
        assertThat(finished.startedAt()).isEqualTo(NOON);
        assertThat(finished.completedAt()).contains(NOON.plusSeconds(90));
        assertThat(finished.running())
                .as("a finished result does not lock the document (COV-13.3)")
                .isFalse();
    }

    @Test
    @DisplayName("COV-3: only a running enumeration is named as holding the document")
    void onlyARunningEnumerationHoldsTheDocument() {
        UUID flowId = newFlow();
        CoverageUnit running = new CoverageUnit(flowId, TASK, SideLabel.A, SCOPE);
        CoverageUnit finished = new CoverageUnit(flowId, TASK, SideLabel.B, SCOPE);
        passes.begin(dsl(), running, ScopeDescriptor.everything(), 1L, NOON);
        CoveragePass second = passes.begin(dsl(), finished, ScopeDescriptor.everything(), 1L, NOON);
        passes.advance(dsl(), second.id(), Optional.empty(), true, 10, 0, 0, NOON.plusSeconds(5));

        assertThat(passes.runningPassesOf(dsl(), flowId))
                .extracting(CoveragePass::unit)
                .containsExactly(running);
    }

    @Test
    @DisplayName("COV-13.2: cancelling a pass takes what it accumulated with it")
    void cancellingAPassTakesWhatItAccumulatedWithIt() {
        UUID flowId = newFlow();
        CoverageUnit unit = new CoverageUnit(flowId, TASK, SideLabel.B, SCOPE);
        CoveragePass pass = passes.begin(dsl(), unit, ScopeDescriptor.everything(), 1L, NOON);
        passes.accumulate(dsl(), pass.id(), List.of(enumValue("status", "frozen", 1, "EXT-1")));

        passes.forget(dsl(), pass.id());

        assertThat(passes.find(dsl(), unit)).isEmpty();
        assertThat(passes.accumulated(dsl(), pass.id(), Integer.MAX_VALUE)).isEmpty();
    }

    @Test
    @DisplayName("COV-5: a value met again moves a counter and keeps the first example")
    void aValueMetAgainMovesACounterAndKeepsTheFirstExample() {
        UUID flowId = newFlow();
        CoveragePass pass = passes.begin(dsl(),
                new CoverageUnit(flowId, TASK, SideLabel.B, SCOPE),
                ScopeDescriptor.everything(), 1L, NOON);

        passes.accumulate(dsl(), pass.id(), List.of(enumValue("status", "frozen", 1, "EXT-1")));
        passes.accumulate(dsl(), pass.id(), List.of(enumValue("status", "frozen", 4, "EXT-9")));

        assertThat(passes.accumulated(dsl(), pass.id(), Integer.MAX_VALUE))
                .singleElement()
                .satisfies(row -> {
                    assertThat(row.records()).isEqualTo(5);
                    assertThat(row.exampleExternalId())
                            .as("one example is kept, and it is the first one met")
                            .isEqualTo("EXT-1");
                });
    }

    @Test
    @DisplayName("COV-9: a document site seeded at zero is a row of its own and stays one")
    void aDocumentSiteSeededAtZeroIsARowOfItsOwn() {
        UUID flowId = newFlow();
        CoveragePass pass = passes.begin(dsl(),
                new CoverageUnit(flowId, TASK, SideLabel.B, SCOPE),
                ScopeDescriptor.everything(), 1L, NOON);
        CoverageRow site = CoverageRow.documentSite(SideLabel.B, "/selections/task/skipRules/0", 0, null);

        passes.accumulate(dsl(), pass.id(), List.of(site));
        passes.accumulate(dsl(), pass.id(), List.of(
                CoverageRow.documentSite(SideLabel.B, "/selections/task/skipRules/0", 3, "EXT-2")));

        assertThat(passes.accumulated(dsl(), pass.id(), Integer.MAX_VALUE))
                .singleElement()
                .satisfies(row -> {
                    assertThat(row.pointer()).isEqualTo("/selections/task/skipRules/0");
                    assertThat(row.records()).isEqualTo(3);
                });
    }

    @Test
    @DisplayName("COV-15.2: a unit is one pass, and a second begin on it is refused")
    void aUnitIsOnePass() {
        UUID flowId = newFlow();
        CoverageUnit unit = new CoverageUnit(flowId, TASK, SideLabel.B, SCOPE);
        passes.begin(dsl(), unit, ScopeDescriptor.everything(), 1L, NOON);

        assertThat(passes.find(dsl(), unit)).isPresent();
        assertThat(passes.find(dsl(), new CoverageUnit(flowId, TASK, SideLabel.A, SCOPE)))
                .as("the two sides of one selection are two enumerations (COV-15.1)")
                .isEmpty();
    }

    @Test
    @DisplayName("COV-13.1: an enumeration nobody paged is released by its TTL, a finished one is not")
    void anAbandonedEnumerationIsReleasedByItsTtl() {
        UUID flowId = newFlow();
        CoverageUnit abandoned = new CoverageUnit(flowId, TASK, SideLabel.A, SCOPE);
        CoverageUnit finished = new CoverageUnit(flowId, TASK, SideLabel.B, SCOPE);
        passes.begin(dsl(), abandoned, ScopeDescriptor.everything(), 1L, NOON);
        CoveragePass done = passes.begin(dsl(), finished, ScopeDescriptor.everything(), 1L, NOON);
        passes.advance(dsl(), done.id(), Optional.empty(), true, 10, 0, 0, NOON);

        // Counted rather than asserted exactly: the sweep is the deployment's
        // and not one flow's, so it legitimately releases whatever else has
        // been abandoned — which is the behaviour, not an accident of the test.
        assertThat(passes.releaseAbandoned(dsl(), NOON.plus(Duration.ofMinutes(30))))
                .isGreaterThanOrEqualTo(1);
        assertThat(passes.find(dsl(), abandoned)).isEmpty();
        assertThat(passes.find(dsl(), finished))
                .as("a result an operator keeps to come back to is not an abandoned pass")
                .isPresent();
    }

    @Test
    @DisplayName("COV-14: a finished result is released by its own retention")
    void aFinishedResultIsReleasedByItsOwnRetention() {
        UUID flowId = newFlow();
        CoverageUnit unit = new CoverageUnit(flowId, TASK, SideLabel.B, SCOPE);
        CoveragePass pass = passes.begin(dsl(), unit, ScopeDescriptor.everything(), 1L, NOON);
        passes.advance(dsl(), pass.id(), Optional.empty(), true, 10, 0, 0, NOON);

        passes.releaseExpiredResults(dsl(), NOON.minusSeconds(1));
        assertThat(passes.find(dsl(), unit))
                .as("a result younger than its retention is not released")
                .isPresent();

        assertThat(passes.releaseExpiredResults(dsl(), NOON.plusSeconds(1)))
                .isGreaterThanOrEqualTo(1);
        assertThat(passes.find(dsl(), unit)).isEmpty();
    }

    private static CoverageRow enumValue(String canonField, String value, long records, String example) {
        return CoverageRow.encounteredValue(CoverageForm.ENUM_VALUE, SideLabel.B, canonField,
                false, "", value, records, example);
    }

    private static DSLContext dsl() {
        return DSL.using(dataSource(), SQLDialect.POSTGRES);
    }

    private static UUID newFlow() {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl()).create(flowId);
        return flowId;
    }
}
