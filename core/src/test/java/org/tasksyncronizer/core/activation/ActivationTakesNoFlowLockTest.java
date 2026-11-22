package org.tasksyncronizer.core.activation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.DeployedConnectors;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.FlowConfigSaveResult;
import org.tasksyncronizer.core.flowconfig.FlowConfigService;
import org.tasksyncronizer.core.flowconfig.FlowConfigValidator;
import org.tasksyncronizer.core.flowconfig.SectionSchemaRegistry;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.orchestration.FlowJobKind;
import org.tasksyncronizer.core.orchestration.FlowJobScheduler;
import org.tasksyncronizer.core.orchestration.FlowLock;
import org.tasksyncronizer.core.orchestration.FlowRepository;

import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task 6.10 / D-A6. AGENTS.md's rule is that anything mutating a flow's
 * {@code entity_pair} rows runs under that flow's advisory lock (D34).
 * Activation is a deliberate exception, exactly as the configuration save path
 * is: it mutates no pair, and the lock is held for a whole job's duration — so
 * an activation that took it would wait out that flow's running backfill, which
 * can be minutes.
 *
 * <p>Asserted rather than only documented, because "take the lock here too"
 * reads as an obvious consistency fix to anyone who meets this class without
 * the reasoning, and the damage it does — an operator unable to stop a flow
 * while that flow is busy — would show up in no other test.
 */
class ActivationTakesNoFlowLockTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String DOCUMENT = """
            {"sides": {"A": {"connector": "sferaTasks", "own": true},
                       "B": {"connector": "someTracker"}},
             "selections": {"task": {}}}""";

    private DSLContext dsl;
    private FlowJobScheduler scheduler;
    private FlowConfigService configService;
    private FlowActivation activation;

    @BeforeEach
    void setUp() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        scheduler = FlowJobScheduler.create(dataSource(), new EnumMap<>(FlowJobKind.class));
        Connector connector = InMemoryConnector.builder().build();
        configService = new FlowConfigService(
                dsl,
                new FlowConfigRepository(),
                new FlowConfigValidator(SectionSchemaRegistry.empty(), DeployedConnectors.unknown()));
        activation = new FlowActivation(
                dsl,
                new FlowConfigRepository(),
                scheduler,
                Connectors.of(Map.of("sferaTasks", connector, "someTracker", connector)),
                Duration.ofMinutes(1),
                Duration.ofMinutes(1));
    }

    @AfterEach
    void clearSchedules() {
        scheduler.close();
        dsl.execute("delete from scheduled_tasks");
    }

    @Test
    void aFlowIsActivatedAndDeactivatedWhileABatchOfItHoldsItsAdvisoryLock() throws Exception {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl).create(flowId);
        // Активация читает сохранённый документ и никогда его не пишет
        // (FA-1), поэтому поток должен быть настроен до неё — так же, как его
        // настраивает поверхность (FAPI-3).
        assertThat(configService.save(dsl, flowId, document(), 0L))
                .isInstanceOf(FlowConfigSaveResult.Saved.class);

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

            AtomicReference<FlowActivationResult> activated = new AtomicReference<>();
            Thread operator = new Thread(() -> {
                activated.set(activation.activate(flowId));
                activation.deactivate(flowId);
            });
            operator.start();
            operator.join(Duration.ofSeconds(15));

            assertThat(operator.isAlive())
                    .as("an activation that waited on the flow lock would still be running here")
                    .isFalse();
            assertThat(activated.get())
                    .as("activation completed while the flow's lock was held elsewhere")
                    .isInstanceOf(FlowActivationResult.Activated.class);
        } finally {
            releaseLock.countDown();
            batch.join();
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
