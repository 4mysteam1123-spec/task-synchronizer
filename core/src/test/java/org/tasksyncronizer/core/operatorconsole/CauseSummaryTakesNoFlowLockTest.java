package org.tasksyncronizer.core.operatorconsole;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowadmin.FlowStateRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.orchestration.FlowLock;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Ещё один член семейства {@code …TakesNoFlowLockTest}: сводка по причинам —
 * чтение, и лока потока она не берёт (OPS-23, D34).
 *
 * <p>Проверяется, а не только записывается, по доводу всего семейства: «взять
 * лок и здесь тоже» выглядит приведением к единообразию, а ущерб виден только
 * здесь — лок держится всю длительность задания, и сводку открывают ровно
 * тогда, когда такт этого потока работает и поднимает инциденты.
 */
class CauseSummaryTakesNoFlowLockTest extends AbstractOperatorConsolePostgresTest {

    private static final Instant NOON = Instant.parse("2026-09-05T12:00:00Z");

    @Test
    @DisplayName("OPS-23: сводка по причинам отвечает, пока такт потока держит лок")
    void theSummaryAnswersWhileARunningTickHoldsTheFlowsLock() throws Exception {
        UUID flowId = newFlow();
        UUID pairId = newPair(flowId, "OWN-1");
        SyncIncidentRepository incidents = new SyncIncidentRepository();
        incidents.raise(dsl(), RaisedIncident.onPair(flowId, TASK, pairId, SideLabel.A, "OWN-1", null,
                IncidentDetail.of(IncidentClassifier.BOTH_SIDES_DIVERGED, Map.of("canonField", "priority"))),
                NOON);
        ConsoleService console = new ConsoleService(
                dsl(), incidents, new ResolutionRepository(),
                new StoredOperatorJournal(Clock.systemUTC()), new FlowStateRepository(),
                "operator", Clock.systemUTC());

        CountDownLatch lockHeld = new CountDownLatch(1);
        CountDownLatch releaseLock = new CountDownLatch(1);
        AtomicReference<Boolean> ranUnderLock = new AtomicReference<>();

        Thread tick = new Thread(() -> ranUnderLock.set(new FlowLock(dataSource())
                .tryRunExclusively(flowId, locked -> {
                    lockHeld.countDown();
                    try {
                        releaseLock.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                })));
        tick.start();

        try {
            assertThat(lockHeld.await(30, TimeUnit.SECONDS)).isTrue();

            AtomicReference<IncidentCauseSummary> summary = new AtomicReference<>();
            Thread operator = new Thread(() -> summary.set(console.causesOf(flowId)));
            operator.start();
            operator.join(Duration.ofSeconds(10));

            assertThat(operator.isAlive())
                    .as("a summary that waited on the flow lock would still be running here")
                    .isFalse();
            assertThat(summary.get().classifiers())
                    .extracting(IncidentCauseSummary.ClassifierCauses::classifier)
                    .containsExactly(IncidentClassifier.BOTH_SIDES_DIVERGED);
        } finally {
            releaseLock.countDown();
            tick.join();
        }

        assertThat(ranUnderLock.get()).isTrue();
    }
}
