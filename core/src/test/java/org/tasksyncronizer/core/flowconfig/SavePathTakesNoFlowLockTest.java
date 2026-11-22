package org.tasksyncronizer.core.flowconfig;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.orchestration.FlowLock;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * AGENTS.md's rule is that anything mutating a flow's {@code entity_pair} rows
 * runs under that flow's advisory lock (D34). Saving a configuration is a
 * deliberate exception, not an oversight: it mutates no pair, and the lock is
 * held for a whole job's duration — so a save that took it would wait for
 * however long that flow's current poll cycle runs.
 *
 * <p>Asserted rather than only documented, because "take the lock here too"
 * looks like an obvious consistency fix to anyone reading the save path
 * without this reasoning, and the damage it does — an operator's edit blocking
 * on a running sync — would not show up in any other test.
 */
class SavePathTakesNoFlowLockTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String DOCUMENT = """
            {
              "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
              "selections": {"task": {}}
            }
            """;

    private DSLContext dsl;
    private FlowConfigService service;

    @BeforeEach
    void setUp() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        service = new FlowConfigService(
                dsl,
                new FlowConfigRepository(),
                new FlowConfigValidator(SectionSchemaRegistry.empty(), DeployedConnectors.unknown()));
    }

    @Test
    void aConfigurationIsSavedWhileTheFlowsAdvisoryLockIsHeldByARunningJob() throws Exception {
        UUID flowId = UUID.randomUUID();
        dsl.execute("insert into flow (id) values (?)", flowId);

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

            AtomicReference<FlowConfigSaveResult> result = new AtomicReference<>();
            Thread save = new Thread(() -> result.set(service.save(dsl, flowId, document(), 0L)));
            save.start();
            save.join(Duration.ofSeconds(10));

            assertThat(save.isAlive())
                    .as("a save that waited on the flow lock would still be running here")
                    .isFalse();
            assertThat(result.get())
                    .as("the save completed while the flow lock was still held elsewhere")
                    .isInstanceOf(FlowConfigSaveResult.Saved.class);
        } finally {
            releaseLock.countDown();
            job.join();
        }

        assertThat(ranUnderLock.get()).isTrue();
    }

    private static JsonNode document() {
        try {
            return MAPPER.readTree(DOCUMENT);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
