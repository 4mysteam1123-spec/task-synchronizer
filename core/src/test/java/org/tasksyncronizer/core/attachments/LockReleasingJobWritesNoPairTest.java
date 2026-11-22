package org.tasksyncronizer.core.attachments;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.guardrail.ProductionSources;

import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The three conditions under which a job kind may put the flow's advisory lock
 * down (D145, ORCH-3), checked rather than left to discipline.
 *
 * <p>The rule and its check arrive together on purpose. {@code flow.state} and
 * {@code ResolutionContext} are both cases where the rule was written and the
 * check was not, and the violation then looked like an ordinary line: a second
 * writer, a shared constant. Here the ordinary-looking line is a handler that
 * releases the lock and, three edits later, writes a pair row while it is
 * down — which no other test would fail on, because every write still succeeds
 * and every number still adds up.
 *
 * <p>What is checkable of the three is the first and the third, and they meet
 * in one search: a lock-releasing handler must not <em>reach</em> anything that
 * writes {@code entity_pair} — not the repository, not the lifecycle, not the
 * snapshot store. The second condition (what was read under the lock is re-read
 * before the write) is a property of an execution and is pinned by
 * {@code AttachmentTransferCycleTest} instead.
 */
class LockReleasingJobWritesNoPairTest {

    /** A handler that takes the window is a handler that may put the lock down. */
    private static final Pattern RELEASES_THE_LOCK = Pattern.compile("\\bFlowLockWindow\\b");

    /**
     * Everything a class would have to touch to move a pair or its state.
     *
     * <p><b>Two shapes, because {@code entity_pair} has two kinds of writer and
     * a name alone catches only one of them.</b> {@code PairLifecycle} and
     * {@code EntityPairSnapshotRepository} exist to write, so naming the type is
     * enough. {@code EntityPairRepository} does not: a lock-releasing job
     * legitimately <em>reads</em> through it ({@code pairs.find}), so banning
     * the type name would fail on the job as it stands, and leaving it out
     * entirely is what let this guard promise more than it checked — a later
     * edit calling {@code createPending} or {@code deleteTombstone} inside the
     * window would write a platform row with the lock down and this test would
     * stay green, like every other, because the write itself succeeds. So its
     * <em>writing methods</em> are named at the call, one by one: a method added
     * to that repository which writes and is not listed here is the gap this
     * comment exists to make visible.
     */
    private static final List<Pattern> WRITES_A_PAIR = List.of(
            Pattern.compile("\\bPairLifecycle\\b"),
            Pattern.compile("\\bEntityPairSnapshotRepository\\b"),
            Pattern.compile("\\bentity_pair\\b"),
            Pattern.compile("\\.createPending\\s*\\("),
            Pattern.compile("\\.recordCounterpart\\s*\\("),
            Pattern.compile("\\.updateState\\s*\\("),
            Pattern.compile("\\.updateSkipConfigVersion\\s*\\("),
            Pattern.compile("\\.recordObservedChange\\s*\\("),
            Pattern.compile("\\.deleteReservation\\s*\\("),
            Pattern.compile("\\.deleteTombstone\\s*\\("));

    @Test
    @DisplayName("D145: a job kind that releases the flow's lock imports nothing that writes a pair")
    void aLockReleasingHandlerReachesNothingThatWritesAPair() {
        List<Path> releasing = ProductionSources.matching(
                ProductionSources.all(), RELEASES_THE_LOCK);

        assertThat(releasing)
                .as("the window itself, the work it is handed to, the lock that builds it, the"
                        + " handler interface that offers it, the one decorator every registration"
                        + " passes through — which has to hand the window on rather than inherit the"
                        + " default that drops it — and the one job kind that uses it. A seventh"
                        + " file here is a second exception, and it is meant to be as hard to"
                        + " justify as the first")
                .extracting(path -> path.getFileName().toString())
                .containsExactlyInAnyOrder(
                        "FlowLockWindow.java",
                        "ReleasableFlowWork.java",
                        "FlowLock.java",
                        "FlowJobHandler.java",
                        "IncidentReportingJob.java",
                        "AttachmentTransferCycle.java");

        for (Path handler : releasing) {
            if (isOrchestration(handler)) {
                // Orchestration owns the mechanism; the condition is about the
                // job kinds that use it.
                continue;
            }
            String source;
            try {
                source = java.nio.file.Files.readString(handler);
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            for (Pattern write : WRITES_A_PAIR) {
                assertThat(write.matcher(source).find())
                        .as("%s puts the flow's lock down, so a pair write reachable from it is a"
                                + " platform row written outside the lock — which every test still"
                                + " passes on, because the write itself succeeds (ORCH-3,"
                                + " condition 1 and condition 3)", handler.getFileName())
                        .isFalse();
            }
        }
    }

    private static boolean isOrchestration(Path path) {
        return path.toString().replace('\\', '/').contains("/core/orchestration/");
    }
}
