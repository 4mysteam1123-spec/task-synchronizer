package org.tasksyncronizer.app;

import com.zaxxer.hikari.HikariDataSource;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.tasksyncronizer.core.orchestration.FlowJobHandlerRegistration;
import org.tasksyncronizer.core.orchestration.FlowJobKind;
import org.tasksyncronizer.core.orchestration.FlowJobScheduler;
import org.tasksyncronizer.core.orchestration.FlowRepository;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * The deployable side of N6: one JAR, scheduler embedded, nothing else to
 * start. Also pins the property that keeps that JAR runnable at all — the
 * orchestration wiring only comes up when a database is configured for it.
 */
@Testcontainers
class OrchestrationWiringTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final AtomicInteger TICKS = new AtomicInteger();

    @Test
    void aFlowJobRunsEndToEndInsideTheDeployedApplication() {
        try (ConfigurableApplicationContext context = startWithDatabase()) {
            // Migrations ran as part of startup, or none of this could work.
            DSLContext dsl = DSL.using(context.getBean(DataSource.class), SQLDialect.POSTGRES);
            UUID flowId = UUID.randomUUID();
            new FlowRepository(dsl).create(flowId);

            context.getBean(FlowJobScheduler.class)
                    .schedule(flowId, FlowJobKind.REVISION_REPLAY, Duration.ofMillis(100));

            await().atMost(Duration.ofSeconds(30))
                    .pollInterval(Duration.ofMillis(50))
                    .until(() -> TICKS.get() >= 1);
        }
    }

    /**
     * #86. The heartbeat is the deployment's to set, and the scheduler is built
     * with it: a row a dead node left picked is run again once its heartbeat
     * is stale, rather than after the library's half hour.
     */
    @Test
    void aJobLeftPickedByADeadNodeIsRunAgainOnTheDeploymentsHeartbeat() {
        try (ConfigurableApplicationContext context = startWithDatabase(
                "tasksyncronizer.orchestration.heartbeat-interval=200ms")) {
            DSLContext dsl = DSL.using(context.getBean(DataSource.class), SQLDialect.POSTGRES);
            UUID flowId = UUID.randomUUID();
            new FlowRepository(dsl).create(flowId);
            int before = TICKS.get();

            context.getBean(FlowJobScheduler.class)
                    .schedule(flowId, FlowJobKind.REVISION_REPLAY, Duration.ofHours(1));
            await().atMost(Duration.ofSeconds(30)).until(() -> TICKS.get() >= before + 1);

            dsl.execute("""
                    update scheduled_tasks
                       set picked = true, picked_by = 'a-node-killed-mid-tick', version = version + 1,
                           last_heartbeat = now() - interval '10 minutes',
                           execution_time = now() - interval '10 minutes'
                     where task_instance = ?""",
                    flowId + ":" + FlowJobKind.REVISION_REPLAY.name());

            await().atMost(Duration.ofSeconds(30)).until(() -> TICKS.get() >= before + 2);
        }
    }

    @Test
    void theHeartbeatDefaultsGiveADeadNodesJobBackWithinMinutes() {
        try (ConfigurableApplicationContext context = startWithDatabase()) {
            OrchestrationProperties properties = context.getBean(OrchestrationProperties.class);
            assertThat(properties.heartbeatInterval()).isEqualTo(Duration.ofSeconds(30));
            assertThat(properties.missedHeartbeatsLimit()).isEqualTo(4);
        }
    }

    @Test
    void theConnectionPoolLeavesRoomForTheSchedulerOnTopOfItsWorkerThreads() {
        try (ConfigurableApplicationContext context = startWithDatabase(
                "tasksyncronizer.orchestration.threads=6")) {

            // A running job holds its connection for the job's whole duration
            // (D34), so a pool the size of the thread count would leave
            // db-scheduler's poller and heartbeat queueing behind the jobs
            // they supervise — and a missed heartbeat revives an execution
            // that is still running.
            assertThat(context.getBean(HikariDataSource.class).getMaximumPoolSize())
                    .as("pool must exceed the worker thread count")
                    .isGreaterThan(6);
        }
    }

    @Test
    void anOperatorCanStillSizeThePoolByHand() {
        try (ConfigurableApplicationContext context = startWithDatabase(
                "spring.datasource.hikari.maximum-pool-size=17")) {

            assertThat(context.getBean(HikariDataSource.class).getMaximumPoolSize())
                    .as("the derived size is a default, not a ceiling")
                    .isEqualTo(17);
        }
    }

    @Test
    void theSchedulerStartsOnlyOnceTheContextIsFullyRefreshed() {
        try (ConfigurableApplicationContext context = startWithDatabase()) {
            assertThat(context.getBean(OrchestrationConfiguration.SchedulerLifecycle.class).isRunning())
                    .as("started by the lifecycle, not by the bean factory method")
                    .isTrue();
        }
    }

    @Test
    void theApplicationStartsWithNoDatabaseConfiguredAndSchedulesNothing() {
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(Application.class)
                .web(WebApplicationType.NONE)
                .run()) {

            assertThat(context.getBeanNamesForType(FlowJobScheduler.class))
                    .as("an unconfigured JAR must still boot — it just has no work to do")
                    .isEmpty();
        }
    }

    private ConfigurableApplicationContext startWithDatabase(String... extraProperties) {
        List<String> properties = new ArrayList<>(List.of(
                "spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "spring.datasource.username=" + POSTGRES.getUsername(),
                "spring.datasource.password=" + POSTGRES.getPassword(),
                "tasksyncronizer.orchestration.polling-interval=50ms"));
        properties.addAll(List.of(extraProperties));

        return new SpringApplicationBuilder(Application.class, TickCountingHandler.class)
                .web(WebApplicationType.NONE)
                .properties(properties.toArray(String[]::new))
                .run();
    }

    /**
     * Stands in for a capability that owns scheduled work: it contributes a
     * registration, and the scheduler picks it up without this module knowing
     * anything about the job.
     *
     * <p>{@code REVISION_REPLAY} because it is a kind no deployed capability
     * owns yet. entity-pair-lifecycle registers real handlers for
     * {@code POLL_MERGE_TICK} and {@code DEFERRED_TTL_EXPIRY}, and this class
     * is component-scanned into every application context the tests start, so a
     * stand-in on either of those would collide with the real one — which the
     * scheduler refuses, correctly.
     */
    @Configuration
    static class TickCountingHandler {

        @Bean
        FlowJobHandlerRegistration revisionReplay() {
            return new FlowJobHandlerRegistration(FlowJobKind.REVISION_REPLAY,
                    (flowId, lockedContext) -> TICKS.incrementAndGet());
        }
    }
}
