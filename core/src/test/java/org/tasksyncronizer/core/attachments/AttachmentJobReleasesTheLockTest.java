package org.tasksyncronizer.core.attachments;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.guardrail.ProductionSources;
import org.tasksyncronizer.core.orchestration.FlowLock;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The lock actually goes down while the bytes move (ORCH-3.5, LINK-9.1, D145),
 * proved against the real advisory lock rather than against a stub.
 *
 * <p>This is the whole reason the attachment transfer is a job kind of its own.
 * Held throughout, the lock would delay that flow's poll tick by exactly the
 * time a hundred-megabyte upload takes — which is the thing D16 forbids — and a
 * job kind entirely under the lock would satisfy D16 only in the emptied sense
 * of "a stuck attachment does not park the pair".
 */
class AttachmentJobReleasesTheLockTest extends AbstractAttachmentPostgresTest {

    @Test
    @DisplayName("ORCH-3.5: another job of the same flow gets the lock while the bytes are moving")
    void thePollTickRunsWhileTheBytesMove() throws Exception {
        UUID flow = newFlow();
        FlowLock lock = new FlowLock(dataSource());
        CountDownLatch insideTheWindow = new CountDownLatch(1);
        CountDownLatch theOtherJobRan = new CountDownLatch(1);
        AtomicBoolean otherJobGotTheLock = new AtomicBoolean();

        Thread mover = new Thread(() -> lock.tryRunReleasably(flow, (locked, window) ->
                window.outsideTheLock(() -> {
                    insideTheWindow.countDown();
                    try {
                        // Stands in for the bytes: as long as they take.
                        theOtherJobRan.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return null;
                })));
        mover.start();

        assertThat(insideTheWindow.await(10, TimeUnit.SECONDS)).isTrue();
        otherJobGotTheLock.set(lock.tryRunExclusively(flow, locked -> { }));
        theOtherJobRan.countDown();
        mover.join(10_000);

        assertThat(otherJobGotTheLock.get())
                .as("the poll tick of the same flow has to take the lock and run in its own time,"
                        + " without waiting out the transfer (D16)")
                .isTrue();
    }

    @Test
    @DisplayName("ORCH-3: the lock is back by the time the job writes what it did")
    void theLockIsHeldAgainAfterTheWindow() {
        UUID flow = newFlow();
        FlowLock lock = new FlowLock(dataSource());
        AtomicBoolean anotherNodeCouldRunAfterTheWindow = new AtomicBoolean(true);

        lock.tryRunReleasably(flow, (locked, window) -> {
            window.outsideTheLock(() -> null);
            // A second connection must now lose, or the write half of the job
            // would be running outside the exclusivity it thinks it has.
            anotherNodeCouldRunAfterTheWindow.set(
                    new FlowLock(dataSource()).tryRunExclusively(flow, other -> { }));
        });

        assertThat(anotherNodeCouldRunAfterTheWindow.get())
                .as("the lock covers every write the platform makes; what the window lets out is the"
                        + " bytes, and nothing else")
                .isFalse();
    }

    @Test
    @DisplayName("D145: the attachment job is the only job kind that takes the window")
    void exactlyOneJobKindReleasesTheLock() {
        List<Path> releasing = ProductionSources.matching(
                ProductionSources.all(), Pattern.compile("FlowLockWindow\\s+window"));

        assertThat(releasing)
                .as("the mechanism's own files, the decorator every registration is wrapped in —"
                        + " which passes the window on and does not use it — and one job kind. A"
                        + " second job kind here is a second exception to D34, and it is meant to be"
                        + " as hard to justify as the first")
                .extracting(path -> path.getFileName().toString())
                .containsExactlyInAnyOrder(
                        "FlowJobHandler.java",
                        "ReleasableFlowWork.java",
                        "FlowLock.java",
                        "IncidentReportingJob.java",
                        "AttachmentTransferCycle.java");
    }
}
