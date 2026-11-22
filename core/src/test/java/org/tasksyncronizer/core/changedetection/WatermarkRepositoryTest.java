package org.tasksyncronizer.core.changedetection;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tasks 1.1–1.3: the persistent, monotonic, per-side cursor steady-state
 * polling resumes from (CD-1, CD-2).
 *
 * <p>Everything here is about the <em>row</em> — what its key separates, what
 * it refuses to forget and what it refuses to move backwards. What computes the
 * value put into it is {@code PolledBatch}'s, tested separately: a row that
 * stores whatever it is handed and a rule that decides what to hand it are two
 * things, and a test that proved both at once would keep passing if either
 * silently took over the other's job.
 */
class WatermarkRepositoryTest extends AbstractChangeDetectionPostgresTest {

    private static final String TASK = "task";
    private static final String DEFAULT_SCOPE = "default";
    /** What a side with no declared scope is polled under. */
    private static final ScopeDescriptor WHOLE_SIDE = ScopeDescriptor.everything();

    private static final Instant NOON = Instant.parse("2026-09-04T12:00:00Z");

    private final WatermarkRepository watermarks = new WatermarkRepository();

    @Test
    void aScopeThatHasNeverBeenPolledHasNoWatermark() {
        UUID flowId = newFlow();

        assertThat(watermarks.find(dsl(), flowId, TASK, SideLabel.A, DEFAULT_SCOPE)).isEmpty();
    }

    @Test
    void anAdvancedWatermarkReadsBack() {
        UUID flowId = newFlow();

        watermarks.advance(dsl(), flowId, TASK, SideLabel.A, DEFAULT_SCOPE, WHOLE_SIDE, NOON, NOON);

        assertThat(watermarks.find(dsl(), flowId, TASK, SideLabel.A, DEFAULT_SCOPE))
                .hasValueSatisfying(recorded -> {
                    assertThat(recorded.value()).isEqualTo(NOON);
                    assertThat(recorded.scopeDescriptor()).isEqualTo(WHOLE_SIDE.fingerprint());
                });
    }

    @Test
    void advancingAgainMovesTheSameRowRatherThanAddingOne() {
        UUID flowId = newFlow();
        Instant later = NOON.plusSeconds(600);

        watermarks.advance(dsl(), flowId, TASK, SideLabel.A, DEFAULT_SCOPE, WHOLE_SIDE, NOON, NOON);
        watermarks.advance(dsl(), flowId, TASK, SideLabel.A, DEFAULT_SCOPE, WHOLE_SIDE, later, later);

        assertThat(watermarks.find(dsl(), flowId, TASK, SideLabel.A, DEFAULT_SCOPE))
                .hasValueSatisfying(recorded -> assertThat(recorded.value()).isEqualTo(later));
    }

    /**
     * Not a race guard — two nodes cannot both hold the flow's lock — but the
     * ordinary case. The overlap window (CD-3) has every cycle re-read records
     * older than the watermark, so a cycle that finds nothing new observes a
     * maximum {@code updated_at} <em>below</em> the stored value. Writing it
     * would walk the cursor backwards a Δ at a time, re-reading a widening
     * window for ever.
     */
    @Test
    void aBatchWhoseNewestRecordIsOlderThanTheStoredWatermarkDoesNotMoveItBack() {
        UUID flowId = newFlow();
        Instant insideTheOverlapWindow = NOON.minusSeconds(300);

        watermarks.advance(dsl(), flowId, TASK, SideLabel.A, DEFAULT_SCOPE, WHOLE_SIDE, NOON, NOON);
        watermarks.advance(dsl(), flowId, TASK, SideLabel.A, DEFAULT_SCOPE, WHOLE_SIDE,
                insideTheOverlapWindow, NOON.plusSeconds(60));

        assertThat(watermarks.find(dsl(), flowId, TASK, SideLabel.A, DEFAULT_SCOPE))
                .hasValueSatisfying(recorded -> assertThat(recorded.value()).isEqualTo(NOON));
    }

    /**
     * The side is in the key because a flow reads both of its systems (D78).
     * Two passes sharing one cursor row means the second resumes at the first's
     * position and silently skips what lies between — a failure that raises
     * nothing and fails no test, and would surface as a volume discrepancy
     * months later.
     */
    @Test
    void theTwoSidesOfOneFlowKeepSeparateWatermarks() {
        UUID flowId = newFlow();
        Instant later = NOON.plusSeconds(3600);

        watermarks.advance(dsl(), flowId, TASK, SideLabel.A, DEFAULT_SCOPE, WHOLE_SIDE, NOON, NOON);
        watermarks.advance(dsl(), flowId, TASK, SideLabel.B, DEFAULT_SCOPE, WHOLE_SIDE, later, later);

        assertThat(watermarks.find(dsl(), flowId, TASK, SideLabel.A, DEFAULT_SCOPE))
                .hasValueSatisfying(recorded -> assertThat(recorded.value()).isEqualTo(NOON));
        assertThat(watermarks.find(dsl(), flowId, TASK, SideLabel.B, DEFAULT_SCOPE))
                .hasValueSatisfying(recorded -> assertThat(recorded.value()).isEqualTo(later));
    }

    @Test
    void twoSelectionsOfOneFlowKeepSeparateWatermarks() {
        UUID flowId = newFlow();
        Instant later = NOON.plusSeconds(3600);

        watermarks.advance(dsl(), flowId, TASK, SideLabel.A, DEFAULT_SCOPE, WHOLE_SIDE, NOON, NOON);
        watermarks.advance(dsl(), flowId, "defect", SideLabel.A, DEFAULT_SCOPE, WHOLE_SIDE, later, later);

        assertThat(watermarks.find(dsl(), flowId, TASK, SideLabel.A, DEFAULT_SCOPE))
                .hasValueSatisfying(recorded -> assertThat(recorded.value()).isEqualTo(NOON));
    }

    /**
     * CD-2.3: the stored position was an offset into an enumeration that no
     * longer exists. Forgotten rather than reset, so that "never polled" and
     * "polled up to the beginning of time" stay the same answer they were.
     */
    @Test
    void aForgottenWatermarkReadsAsNeverPolled() {
        UUID flowId = newFlow();

        watermarks.advance(dsl(), flowId, TASK, SideLabel.A, DEFAULT_SCOPE, WHOLE_SIDE, NOON, NOON);
        watermarks.forget(dsl(), flowId, TASK, SideLabel.A, DEFAULT_SCOPE);

        assertThat(watermarks.find(dsl(), flowId, TASK, SideLabel.A, DEFAULT_SCOPE)).isEmpty();
    }

    /**
     * The whole point of the column: a row polled under one declared scope must
     * be recognizable as such after the scope is edited. Compared, never parsed
     * (D98).
     */
    @Test
    void theRowCarriesTheCanonicalFormOfTheScopeItWasPolledUnder() {
        UUID flowId = newFlow();
        ScopeDescriptor oneProject = ScopeDescriptor.of(
                new ObjectMapper().createObjectNode().put("project", "KL"));

        watermarks.advance(dsl(), flowId, TASK, SideLabel.A, DEFAULT_SCOPE, oneProject, NOON, NOON);

        assertThat(watermarks.find(dsl(), flowId, TASK, SideLabel.A, DEFAULT_SCOPE))
                .hasValueSatisfying(recorded ->
                        assertThat(recorded.scopeDescriptor())
                                .isEqualTo(oneProject.fingerprint())
                                .isNotEqualTo(WHOLE_SIDE.fingerprint()));
    }
}
