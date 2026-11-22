package org.tasksyncronizer.core.changedetection;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The one path that moves a watermark <em>backwards</em> (APL-7).
 *
 * <p>Separate from {@code advance}, which is monotonic in the database by
 * construction and stays that way: an operator's rewind and a cycle's ordinary
 * commit are different acts, and one method doing both would make the
 * monotonicity a matter of which argument a caller happened to pass.
 */
class WatermarkRewindTest extends AbstractChangeDetectionPostgresTest {

    private static final String TASK = "task";
    private static final String OTHER = "bug";
    private static final String DEFAULT_SCOPE = "default";
    private static final ScopeDescriptor WHOLE_SIDE = ScopeDescriptor.everything();

    private static final Instant NOON = Instant.parse("2026-09-04T12:00:00Z");
    private static final Instant DAWN = Instant.parse("2026-09-04T06:00:00Z");
    private static final Instant DUSK = Instant.parse("2026-09-04T20:00:00Z");

    private final WatermarkRepository watermarks = new WatermarkRepository();

    @Test
    @DisplayName("APL-7.1: a rewind moves every cursor of the flow back to the named bound")
    void aRewindMovesEveryCursorOfTheFlow() {
        UUID flowId = newFlow();
        watermarks.advance(dsl(), flowId, TASK, SideLabel.A, DEFAULT_SCOPE, WHOLE_SIDE, NOON, NOON);
        watermarks.advance(dsl(), flowId, TASK, SideLabel.B, DEFAULT_SCOPE, WHOLE_SIDE, NOON, NOON);
        watermarks.advance(dsl(), flowId, OTHER, SideLabel.A, DEFAULT_SCOPE, WHOLE_SIDE, NOON, NOON);

        int moved = watermarks.rewind(dsl(), flowId, DAWN, NOON);

        assertThat(moved).isEqualTo(3);
        assertThat(watermarks.find(dsl(), flowId, TASK, SideLabel.A, DEFAULT_SCOPE))
                .hasValueSatisfying(row -> assertThat(row.value()).isEqualTo(DAWN));
        assertThat(watermarks.find(dsl(), flowId, TASK, SideLabel.B, DEFAULT_SCOPE))
                .hasValueSatisfying(row -> assertThat(row.value()).isEqualTo(DAWN));
        assertThat(watermarks.find(dsl(), flowId, OTHER, SideLabel.A, DEFAULT_SCOPE))
                .hasValueSatisfying(row -> assertThat(row.value()).isEqualTo(DAWN));
    }

    @Test
    @DisplayName("A rewind never moves a cursor forward: a bound past a row leaves that row alone")
    void aRewindNeverMovesACursorForward() {
        UUID flowId = newFlow();
        watermarks.advance(dsl(), flowId, TASK, SideLabel.A, DEFAULT_SCOPE, WHOLE_SIDE, NOON, NOON);

        int moved = watermarks.rewind(dsl(), flowId, DUSK, DUSK);

        assertThat(moved).isZero();
        assertThat(watermarks.find(dsl(), flowId, TASK, SideLabel.A, DEFAULT_SCOPE))
                .hasValueSatisfying(row -> assertThat(row.value()).isEqualTo(NOON));
    }

    @Test
    @DisplayName("A rewind touches no other flow's cursors")
    void aRewindIsConfinedToItsFlow() {
        UUID flowId = newFlow();
        UUID neighbour = newFlow();
        watermarks.advance(dsl(), flowId, TASK, SideLabel.A, DEFAULT_SCOPE, WHOLE_SIDE, NOON, NOON);
        watermarks.advance(dsl(), neighbour, TASK, SideLabel.A, DEFAULT_SCOPE, WHOLE_SIDE, NOON, NOON);

        watermarks.rewind(dsl(), flowId, DAWN, NOON);

        assertThat(watermarks.find(dsl(), neighbour, TASK, SideLabel.A, DEFAULT_SCOPE))
                .hasValueSatisfying(row -> assertThat(row.value()).isEqualTo(NOON));
    }

    @Test
    @DisplayName("A rewind of a flow that has never polled writes no row, and says so")
    void aRewindOfAFlowThatHasNeverPolledWritesNothing() {
        UUID flowId = newFlow();

        assertThat(watermarks.rewind(dsl(), flowId, DAWN, NOON)).isZero();
        assertThat(watermarks.find(dsl(), flowId, TASK, SideLabel.A, DEFAULT_SCOPE)).isEmpty();
    }
}
