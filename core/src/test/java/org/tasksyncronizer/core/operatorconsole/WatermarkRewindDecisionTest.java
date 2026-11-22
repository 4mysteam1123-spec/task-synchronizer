package org.tasksyncronizer.core.operatorconsole;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.changedetection.WatermarkRepository;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.RevisionReplayProgressRepository;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.InMemoryDeferredOperations;
import org.tasksyncronizer.core.pair.MutableClock;
import org.tasksyncronizer.core.pair.PairLifecycle;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The one decision that is about the flow rather than about a cause (APL-7,
 * OPS-8.4): applied by a tick under the flow's lock, like every other form, and
 * ending in a cursor moved rather than in a pair reworked.
 */
class WatermarkRewindDecisionTest extends AbstractOperatorConsolePostgresTest {

    private static final Instant NOON = Instant.parse("2026-09-09T12:00:00Z");
    private static final Instant DAWN = Instant.parse("2026-09-09T06:00:00Z");
    private static final String OPERATOR = "operator";
    private static final String DEFAULT_SCOPE = "default";

    private final MutableClock clock = new MutableClock(NOON);
    private final WatermarkRepository watermarks = new WatermarkRepository();
    private final StoredOperatorJournal journal = new StoredOperatorJournal(clock);
    private final ResolutionRepository resolutions = new ResolutionRepository();
    private final IncidentReview review = new StoredIncidentReview(
            new SyncIncidentRepository(), resolutions,
            new PairLifecycle(clock, new InMemoryDeferredOperations()),
            new EntityPairRepository(), new RevisionReplayProgressRepository(),
            watermarks, journal, clock);

    private UUID flowWithWatermarkAt(Instant at) {
        UUID flowId = newFlow();
        watermarks.advance(dsl(), flowId, TASK, SideLabel.A, DEFAULT_SCOPE,
                ScopeDescriptor.everything(), at, at);
        return flowId;
    }

    @Test
    @DisplayName("APL-7.1: the tick winds the cursor back and the journal says why")
    void theTickAppliesTheRewindAndRecordsIt() {
        UUID flowId = flowWithWatermarkAt(NOON);
        resolutions.accept(dsl(), Resolution.rewindWatermark(
                flowId, OPERATOR, DAWN, "change-application shipped; re-reading the missed window"),
                clock.instant());

        int spent = review.applyAcceptedDecisions(
                flowId, 1L, 10, NOON.plus(Duration.ofMinutes(1)), dsl());

        assertThat(spent).isEqualTo(1);
        assertThat(watermarks.find(dsl(), flowId, TASK, SideLabel.A, DEFAULT_SCOPE))
                .hasValueSatisfying(row -> assertThat(row.value()).isEqualTo(DAWN));
        assertThat(journal.of(dsl(), flowId, 10))
                .anySatisfy(entry -> {
                    assertThat(entry.action()).isEqualTo(JournalAction.WATERMARK_REWOUND);
                    assertThat(entry.actor()).isEqualTo(OPERATOR);
                    assertThat(entry.reason()).contains("re-reading the missed window");
                    assertThat(entry.reason()).contains(DAWN.toString());
                });
    }

    @Test
    @DisplayName("OPS-8: a decision the tick took is not offered again on the next one")
    void anAppliedRewindIsNotAppliedTwice() {
        UUID flowId = flowWithWatermarkAt(NOON);
        resolutions.accept(dsl(), Resolution.rewindWatermark(flowId, OPERATOR, DAWN, "why"),
                clock.instant());

        review.applyAcceptedDecisions(flowId, 1L, 10, NOON.plus(Duration.ofMinutes(1)), dsl());

        assertThat(resolutions.pending(dsl(), flowId, 10)).isEmpty();
    }

    @Test
    @DisplayName("APL-7.2: a rewind naming no bound is refused where it is accepted, not defaulted")
    void aRewindWithoutABoundIsRefusedOnAcceptance() {
        UUID flowId = newFlow();

        assertThatThrownBy(() -> Resolution.rewindWatermark(flowId, OPERATOR, null, "why"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("bound");
    }

    @Test
    @DisplayName("APL-7: a rewind recording no reason is refused for the same kind of reason")
    void aRewindWithoutAReasonIsRefusedOnAcceptance() {
        UUID flowId = newFlow();

        assertThatThrownBy(() -> Resolution.rewindWatermark(flowId, OPERATOR, DAWN, "  "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("reason");
    }

    @Test
    @DisplayName("APL-7: a rewind is about the flow, so it names no incident and none is invented")
    void aRewindNamesNoIncident() {
        UUID flowId = newFlow();

        Resolution rewind = Resolution.rewindWatermark(flowId, OPERATOR, DAWN, "why");

        assertThat(rewind.incidentId()).isNull();
        assertThat(rewind.bound()).isEqualTo(DAWN);
    }
}
