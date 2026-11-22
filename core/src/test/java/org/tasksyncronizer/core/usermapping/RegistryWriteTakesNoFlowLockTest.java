package org.tasksyncronizer.core.usermapping;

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
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task 4.6 / D34. AGENTS.md's rule is that anything mutating a flow's
 * {@code entity_pair} rows runs under that flow's advisory lock. Writing to the
 * user registry is the third deliberate exception, beside saving a flow's
 * configuration and activating a flow, and it is an exception for a reason none
 * of the others has: the registry is not a flow's at all. It belongs to a
 * <em>system</em>, and every flow whose side names that connector shares it — so
 * there is no one flow whose lock would be the right one to take, and taking
 * one of them would leave the others uncovered anyway.
 *
 * <p>The lock is also held for a whole job's duration, so an import that took it
 * would wait out that flow's running backfill — which can be minutes — for a
 * write that touches no pair.
 *
 * <p>Asserted rather than only documented, because "take the lock here too"
 * reads as an obvious consistency fix to anyone meeting this without the
 * reasoning, and the damage — an operator unable to correct a mapping while any
 * flow over that system is busy, which is exactly when the correction is
 * wanted — would show up in no other test.
 */
class RegistryWriteTakesNoFlowLockTest extends AbstractFlowConfigPostgresTest {

    private static final String SFERA = "sferaTasks";
    private static final String TFS = "msTfs";

    private DSLContext dsl;
    private UserMappingService service;

    @BeforeEach
    void freshRegistry() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        dsl.execute("delete from user_mapping");
        UserMappingRepository repository = new UserMappingRepository();
        service = new UserMappingService(dsl, repository, new UserRegistryCache(repository), Clock.systemUTC());
    }

    @Test
    void aDirectoryIsImportedAndAMappingConfirmedWhileAFlowHoldsItsAdvisoryLock() throws Exception {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl).create(flowId);

        CountDownLatch lockHeld = new CountDownLatch(1);
        CountDownLatch releaseLock = new CountDownLatch(1);
        AtomicReference<Boolean> ranUnderLock = new AtomicReference<>();

        Thread batch = new Thread(() -> ranUnderLock.set(new FlowLock(dataSource())
                .tryRunExclusively(flowId, locked -> {
                    lockHeld.countDown();
                    try {
                        releaseLock.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                })));
        batch.start();

        try {
            assertThat(lockHeld.await(30, TimeUnit.SECONDS)).isTrue();

            AtomicReference<UUID> confirmed = new AtomicReference<>();
            Thread operator = new Thread(() -> {
                service.importDirectory(new UserDirectorySnapshot(SFERA, List.of(
                        new UserDirectoryRecord("u-1", Map.of(UserMatchType.LOGIN, "iivanov")))));
                confirmed.set(service.confirm(new UserMappingConfirmation(
                        SFERA, UserMatchType.LOGIN, "iivanov",
                        TFS, UserMatchType.LOGIN, "CORP\\ivanov")));
            });
            operator.start();
            operator.join(Duration.ofSeconds(15));

            assertThat(operator.isAlive())
                    .as("a registry write that waited on the flow lock would still be running here")
                    .isFalse();
            assertThat(confirmed.get())
                    .as("the import and the confirmation both completed while a flow's lock was held")
                    .isNotNull();
        } finally {
            releaseLock.countDown();
            batch.join();
        }

        assertThat(ranUnderLock.get()).isTrue();
    }
}
