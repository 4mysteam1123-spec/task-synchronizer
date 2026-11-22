package org.tasksyncronizer.core.enumdictionary;

import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.orchestration.FlowLock;
import org.tasksyncronizer.core.orchestration.FlowRepository;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * D34 again, and its fourth deliberate exception — the same one the user
 * registry is, in its sharper form.
 *
 * <p>The dictionary belongs to a <em>pair of systems</em>, and every flow
 * spanning that pair shares it: four team projects are four flows over one
 * dictionary. There is therefore no single flow whose advisory lock would be
 * the right one to take, and taking one of them would leave the other three
 * uncovered anyway. The lock is also held for a whole job, so an operator
 * adding a sprint that has just appeared in TFS would wait out that flow's poll
 * cycle — during exactly the running synchronization the value was added to
 * reach (ENM-7).
 *
 * <p>Asserted rather than only documented, because "take the lock here too"
 * reads as an obvious consistency fix to anyone meeting this without the
 * reasoning, and what it would break is the one thing this capability is for.
 */
class DictionaryWriteTakesNoFlowLockTest extends AbstractFlowConfigPostgresTest {

    private static final ConnectorPair PAIR = ConnectorPair.of("sferaTasks", "msTfs");

    private DSLContext dsl;
    private EnumDictionaryService service;

    @BeforeEach
    void freshDictionary() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        dsl.execute("delete from enum_dictionary");
        service = new EnumDictionaryService(
                dsl, new EnumDictionaryRepository(), pass -> List.of(), Clock.systemUTC());
    }

    @Test
    void aValueIsAddedWhileAFlowHoldsItsAdvisoryLock() throws Exception {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl).create(flowId);

        CountDownLatch lockHeld = new CountDownLatch(1);
        CountDownLatch releaseLock = new CountDownLatch(1);
        AtomicReference<Boolean> ranUnderLock = new AtomicReference<>();

        Thread cycle = new Thread(() -> ranUnderLock.set(new FlowLock(dataSource())
                .tryRunExclusively(flowId, locked -> {
                    lockHeld.countDown();
                    try {
                        releaseLock.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                })));
        cycle.start();

        try {
            assertThat(lockHeld.await(30, TimeUnit.SECONDS)).isTrue();

            Thread operator = new Thread(() -> service.add(PAIR, "actualSprint",
                    EnumDictionaryEntry.of(
                            PAIR, "msTfs", "MILESTONES\\2026\\Q3", "SPR-2026-Q3", "SPR-2026-Q3")));
            operator.start();
            operator.join(Duration.ofSeconds(15));

            assertThat(operator.isAlive())
                    .as("a dictionary write that waited on the flow lock would still be running here")
                    .isFalse();
            assertThat(service.valuesOf(PAIR, "actualSprint"))
                    .as("the value was recorded while a flow's lock was held by another connection")
                    .hasSize(1);
        } finally {
            releaseLock.countDown();
            cycle.join();
        }

        assertThat(ranUnderLock.get()).isTrue();
    }
}
