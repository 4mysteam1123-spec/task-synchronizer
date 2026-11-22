package org.tasksyncronizer.core.pairinspection;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.orchestration.FlowLock;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Публичный поиск пары не берёт advisory lock потока (D34, PUB-8) — по той же
 * причине и тем же способом, что и консольный ({@link
 * InspectionTakesNoFlowLockTest}): лок держится всю длительность задания, и
 * сервис, спрашивающий о записи, ждал бы идущего такта.
 */
class PublicPairLookupTakesNoFlowLockTest extends AbstractPairInspectionPostgresTest {

    private static final String DOCUMENT = """
            {"sides": {"A": {"connector": "sferaTasks", "own": true},
                       "B": {"connector": "msTfs"}},
             "selections": {"task": {}}}""";

    @Test
    @DisplayName("PUB-8.1: поиск отвечает, пока такт потока держит лок")
    void theLookupAnswersWhileARunningTickHoldsTheFlowsLock() throws Exception {
        UUID flowId = newFlow(DOCUMENT);
        String identifier = "SFERA-" + UUID.randomUUID();
        newPair(flowId, identifier, null);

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

            PublicPairLookup lookup = new PublicPairLookup(dsl());
            AtomicReference<List<PublicPairMatch>> found = new AtomicReference<>();
            Thread service = new Thread(() -> found.set(lookup.find("sferaTasks", identifier)));
            service.start();
            service.join(Duration.ofSeconds(20));

            assertThat(service.isAlive())
                    .as("поиск, ожидающий лока потока, всё ещё выполнялся бы здесь")
                    .isFalse();
            assertThat(found.get()).extracting(PublicPairMatch::flowId).containsExactly(flowId);
        } finally {
            releaseLock.countDown();
            tick.join();
        }

        assertThat(ranUnderLock.get()).isTrue();
    }
}
