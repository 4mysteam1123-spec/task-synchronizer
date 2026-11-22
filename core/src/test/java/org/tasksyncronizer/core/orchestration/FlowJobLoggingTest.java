package org.tasksyncronizer.core.orchestration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The logging context a job runs under.
 *
 * <p><b>The MDC and not the messages.</b> A wrong log message is read once and
 * corrected; a worker thread that leaves a flow's identity behind attributes
 * the <em>next</em> flow's lines to it — a wrong answer, which is worse than no
 * answer, and one nothing else in the tree would catch: every line still looks
 * perfectly well-formed. db-scheduler pools its worker threads, so this is the
 * ordinary path rather than a corner.
 */
class FlowJobLoggingTest {

    private static final UUID FLOW = UUID.fromString("6f2c0f18-6f5c-4a3b-9f1e-2f9d3c7b8a71");

    @AfterEach
    void clearContext() {
        MDC.clear();
    }

    @Test
    void putsTheFlowAndTheJobKindInTheContextForTheDurationOfTheWork() {
        Map<String, String> seen = new LinkedHashMap<>();

        FlowJobLogging.around(FLOW, FlowJobKind.POLL_MERGE_TICK, () -> {
            seen.put(FlowJobLogging.FLOW, MDC.get(FlowJobLogging.FLOW));
            seen.put(FlowJobLogging.JOB, MDC.get(FlowJobLogging.JOB));
            return true;
        });

        assertThat(seen)
                .containsEntry(FlowJobLogging.FLOW, FLOW.toString())
                .containsEntry(FlowJobLogging.JOB, FlowJobKind.POLL_MERGE_TICK.name());
    }

    @Test
    void leavesNothingBehindOnAThreadThatHadNothingBefore() {
        FlowJobLogging.around(FLOW, FlowJobKind.POLL_MERGE_TICK, () -> true);

        assertThat(MDC.get(FlowJobLogging.FLOW)).isNull();
        assertThat(MDC.get(FlowJobLogging.JOB)).isNull();
    }

    @Test
    void leavesNothingBehindWhenTheJobThrows() {
        assertThatThrownBy(() -> FlowJobLogging.around(FLOW, FlowJobKind.INITIAL_LOAD, () -> {
            throw new IllegalStateException("the external system refused");
        })).isInstanceOf(IllegalStateException.class).hasMessage("the external system refused");

        assertThat(MDC.get(FlowJobLogging.FLOW)).isNull();
        assertThat(MDC.get(FlowJobLogging.JOB)).isNull();
    }

    /**
     * Restored rather than cleared. Nothing nests these today; the cost of
     * being right about it is two reads, and the cost of being wrong is
     * invisible.
     */
    @Test
    void restoresWhateverTheThreadCarriedBefore() {
        MDC.put(FlowJobLogging.FLOW, "outer-flow");
        MDC.put(FlowJobLogging.JOB, "OUTER_JOB");

        FlowJobLogging.around(FLOW, FlowJobKind.POLL_MERGE_TICK, () -> true);

        assertThat(MDC.get(FlowJobLogging.FLOW)).isEqualTo("outer-flow");
        assertThat(MDC.get(FlowJobLogging.JOB)).isEqualTo("OUTER_JOB");
    }

    /**
     * The boundary reports; it decides nothing. A skipped cycle — another node
     * holds the flow — has to reach the scheduler as the same {@code false} it
     * always did, or every node would believe it had done the work.
     */
    @Test
    void passesTheWorkOutcomeThrough() {
        assertThat(FlowJobLogging.around(FLOW, FlowJobKind.POLL_MERGE_TICK, () -> false)).isFalse();
        assertThat(FlowJobLogging.around(FLOW, FlowJobKind.POLL_MERGE_TICK, () -> true)).isTrue();
    }
}
