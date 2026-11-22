package org.tasksyncronizer.core.operatorconsole;

import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.orchestration.FlowLock;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task 3.6: the fifth member of the family — {@code SavePathTakesNoFlowLockTest},
 * {@code AdminOperationsTakeNoFlowLockTest}, {@code ActivationTakesNoFlowLockTest},
 * {@code RegistryWriteTakesNoFlowLockTest}, and this one.
 *
 * <p>AGENTS.md's rule is that anything mutating a flow's {@code entity_pair}
 * rows runs under that flow's advisory lock (D34). Accepting a decision is a
 * deliberate exception: it writes one {@code resolution} row and no pair, and
 * what applies it is a tick, under the lock (OPS-8).
 *
 * <p>Asserted rather than only documented, for the reason the whole family
 * exists: "take the lock here too" reads as an obvious consistency fix to
 * anyone meeting this path without the reasoning. The damage is specific and
 * would show up in no other test — the lock is held for a whole job's duration,
 * so a decision that took it would queue behind the flow's running cycle, which
 * is precisely the cycle that is failing and precisely when an operator is
 * pressing the button.
 */
class ResolutionInsertTakesNoFlowLockTest extends AbstractOperatorConsolePostgresTest {

    private static final Instant NOON = Instant.parse("2026-09-05T12:00:00Z");

    private final SyncIncidentRepository incidents = new SyncIncidentRepository();
    private final ResolutionRepository resolutions = new ResolutionRepository();

    @Test
    void aDecisionIsAcceptedWhileTheFlowsAdvisoryLockIsHeldByARunningJob() throws Exception {
        UUID flowId = newFlow();
        UUID incidentId = openIncident(flowId);

        CountDownLatch lockHeld = new CountDownLatch(1);
        CountDownLatch releaseLock = new CountDownLatch(1);
        AtomicReference<Boolean> ranUnderLock = new AtomicReference<>();

        Thread job = new Thread(() -> ranUnderLock.set(new FlowLock(dataSource())
                .tryRunExclusively(flowId, locked -> {
                    lockHeld.countDown();
                    try {
                        releaseLock.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                })));
        job.start();

        try {
            assertThat(lockHeld.await(30, TimeUnit.SECONDS)).isTrue();

            AtomicReference<UUID> accepted = new AtomicReference<>();
            Thread decide = new Thread(() -> accepted.set(resolutions.accept(
                    dsl(), Resolution.retryCause(incidentId, flowId, "operator"), NOON)));
            decide.start();
            decide.join(Duration.ofSeconds(10));

            assertThat(decide.isAlive())
                    .as("a decision that waited on the flow lock would still be running here")
                    .isFalse();
            assertThat(accepted.get())
                    .as("the decision was recorded while the flow lock was still held elsewhere")
                    .isNotNull();
        } finally {
            releaseLock.countDown();
            job.join();
        }

        assertThat(ranUnderLock.get()).isTrue();
    }

    private UUID openIncident(UUID flowId) {
        UUID pairId = newPair(flowId, "OWN-1");
        incidents.raise(dsl(), RaisedIncident.onPair(
                flowId, TASK, pairId, SideLabel.A, "OWN-1", null,
                IncidentDetail.of(IncidentClassifier.FIELD_MISSING, Map.of("nativeField", "title"))),
                NOON);
        List<SyncIncident> open = incidents.open(dsl(), flowId);
        return open.get(0).id();
    }
}
