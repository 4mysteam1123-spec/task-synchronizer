package org.tasksyncronizer.core.pairinspection;

import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;
import org.tasksyncronizer.core.orchestration.FlowLock;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Правило AGENTS.md: всё, что меняет строки {@code entity_pair} потока,
 * выполняется под его advisory lock (D34). Исследование пары — намеренное
 * исключение, как пробный прогон и операции поверхности управления: оно не
 * меняет ни одной пары (INSP-14).
 *
 * <p>Проверяется, а не только записывается, потому что «взять лок и здесь тоже»
 * выглядит очевидным приведением к единообразию, — а ущерб виден только здесь:
 * лок держится всю длительность задания, и карточка открывалась бы дольше всего
 * ровно тогда, когда её открывают чаще всего — пока такт этого потока работает.
 */
class InspectionTakesNoFlowLockTest extends AbstractPairInspectionPostgresTest {

    private static final String DOCUMENT = """
            {"sides": {"A": {"connector": "sferaTasks", "own": true},
                       "B": {"connector": "msTfs"}},
             "selections": {"task": {}}}""";

    @Test
    @DisplayName("INSP-14.1: поиск и карточка отвечают, пока такт потока держит лок")
    void bothAnswerWhileARunningTickHoldsTheFlowsLock() throws Exception {
        DSLContext dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        UUID flowId = newFlow(DOCUMENT);
        String identifier = "WI-" + UUID.randomUUID();
        UUID pairId = newPair(flowId, identifier, null);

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

            SyncIncidentRepository incidents = new SyncIncidentRepository();
            PairSearch search = new PairSearch(dsl, incidents);
            PairCards cards = new PairCards(dsl, incidents);

            AtomicReference<PairSearchResult> found = new AtomicReference<>();
            AtomicReference<Optional<PairCard>> card = new AtomicReference<>();
            Thread operator = new Thread(() -> {
                found.set(search.byIdentifier(identifier));
                card.set(cards.of(pairId));
            });
            operator.start();
            operator.join(Duration.ofSeconds(20));

            assertThat(operator.isAlive())
                    .as("исследование, ожидающее лока потока, всё ещё выполнялось бы здесь")
                    .isFalse();
            assertThat(found.get().pairs()).extracting(PairMatch::pairId).containsExactly(pairId);
            assertThat(card.get()).isPresent();
        } finally {
            releaseLock.countDown();
            tick.join();
        }

        assertThat(ranUnderLock.get()).isTrue();
    }
}
