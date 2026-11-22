package org.tasksyncronizer.app;

import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.tasksyncronizer.core.orchestration.FlowJobHandler;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;
import org.tasksyncronizer.core.operatorconsole.IncidentReportingJob;
import org.tasksyncronizer.core.orchestration.FlowJobHandlerRegistration;
import org.tasksyncronizer.core.orchestration.FlowJobKind;
import org.tasksyncronizer.core.orchestration.FlowJobScheduler;
import org.tasksyncronizer.core.orchestration.FlowJobSchedulerSettings;

import javax.sql.DataSource;
import java.util.EnumMap;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Wires the embedded scheduler into the deployable service (N6): the same JAR
 * that runs the sync engine runs its scheduler, and running several copies of
 * it against one database is the supported way to scale (N11).
 *
 * <p>Conditional on {@code spring.datasource.url}, so the artifact still starts
 * when no database is configured — the scheduler simply is not there. That is
 * what keeps {@code java -jar app.jar} meaningful for a smoke check without
 * standing up infrastructure first.
 */
@Configuration
@ConditionalOnProperty(name = "spring.datasource.url")
@EnableConfigurationProperties(OrchestrationProperties.class)
class OrchestrationConfiguration {

    /**
     * Connections db-scheduler needs for itself while every worker thread is
     * busy: polling for due executions, heartbeating the ones in flight,
     * detecting dead ones, and writing completions — plus schedule/unschedule
     * edits arriving from outside the scheduler (F12).
     */
    private static final int SCHEDULER_CONNECTION_HEADROOM = 4;

    /**
     * The pool is sized from {@code orchestration.threads} rather than left at
     * Hikari's default, because the two are not independent knobs here: a
     * running job holds its connection for the job's whole duration (the
     * advisory lock lives exactly as long as its session, D34), so {@code
     * threads} busy jobs check out {@code threads} connections and keep them.
     * Sized at the thread count alone, a fully loaded node would starve
     * db-scheduler's own poller and heartbeat behind the jobs they supervise;
     * missed heartbeats get executions declared dead and revived, which is the
     * double-run {@link org.tasksyncronizer.core.orchestration.FlowLock}
     * exists to prevent.
     *
     * <p>That derived size is a default, not a ceiling: {@code
     * spring.datasource.hikari.*} binds over it, so an operator can still
     * size the pool by hand.
     */
    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean(DataSource.class)
    @ConfigurationProperties("spring.datasource.hikari")
    HikariDataSource dataSource(
            @Value("${spring.datasource.url}") String url,
            @Value("${spring.datasource.username:}") String username,
            @Value("${spring.datasource.password:}") String password,
            OrchestrationProperties properties) {

        HikariDataSource dataSource = new HikariDataSource();
        dataSource.setJdbcUrl(url);
        dataSource.setUsername(username);
        dataSource.setPassword(password);
        dataSource.setPoolName("task-syncronizer");
        dataSource.setMaximumPoolSize(properties.threads() + SCHEDULER_CONNECTION_HEADROOM);
        return dataSource;
    }

    /**
     * Applies the schema this service needs, including db-scheduler's own task
     * table. Declared as a bean the scheduler depends on so the ordering is
     * explicit rather than incidental: there is no scheduler to start until
     * its table exists.
     */
    @Bean
    Flyway flyway(DataSource dataSource) {
        Flyway flyway = Flyway.configure().dataSource(dataSource).load();
        flyway.migrate();
        return flyway;
    }

    @Bean(destroyMethod = "close")
    FlowJobScheduler flowJobScheduler(
            DataSource dataSource,
            Flyway migratedSchema,
            ObjectProvider<FlowJobHandlerRegistration> registrations,
            IncidentIntake incidents,
            OrchestrationProperties properties) {

        // ObjectProvider rather than a List parameter: no capability owning
        // scheduled work has landed yet, so zero registrations is a valid
        // state, and a List injection point would fail to resolve.
        //
        // Every handler is wrapped so that a connector failure about the flow's
        // access to a system — a refused credential, a right not granted, a
        // spent call budget — becomes a stored incident whatever job met it
        // (OPS-3). Wrapped here rather than in each capability so that none has
        // to learn to catch them and none can forget to; the failure is
        // re-thrown, so the retry tiers see exactly what they always did.
        Map<FlowJobKind, FlowJobHandler> handlers = registrations.stream()
                .map(registration -> IncidentReportingJob.reporting(registration, incidents))
                .collect(Collectors.toMap(
                        FlowJobHandlerRegistration::kind,
                        FlowJobHandlerRegistration::handler,
                        (first, second) -> {
                            throw new IllegalStateException(
                                    "Two handlers registered for the same flow job kind");
                        },
                        () -> new EnumMap<>(FlowJobKind.class)));

        return FlowJobScheduler.create(dataSource, handlers,
                new FlowJobSchedulerSettings(properties.pollingInterval(), properties.threads(),
                        properties.heartbeatInterval(), properties.missedHeartbeatsLimit()));
    }

    /**
     * Starting the scheduler is a lifecycle step, not part of building it: a
     * {@code start()} inside the factory method above would let the poller
     * claim and run a flow job while the context is still refreshing — against
     * handlers whose own dependencies may not be initialized yet — and a
     * failure later in the refresh would leave a ticking scheduler behind.
     */
    @Bean
    SchedulerLifecycle flowJobSchedulerLifecycle(FlowJobScheduler scheduler) {
        return new SchedulerLifecycle(scheduler);
    }

    /**
     * Stops on context close as well as starting on refresh, so a scheduler
     * that was started is always stopped before the beans its handlers use are
     * torn down. The {@code destroyMethod} on the scheduler bean stays as the
     * backstop for the case this cannot cover: a refresh that fails before
     * lifecycle start, leaving a built-but-never-started scheduler to dispose
     * of. {@code Scheduler.stop()} returns early once already shutting down,
     * so the two paths overlapping is harmless.
     */
    static final class SchedulerLifecycle implements SmartLifecycle {

        private final FlowJobScheduler scheduler;
        private volatile boolean running;

        SchedulerLifecycle(FlowJobScheduler scheduler) {
            this.scheduler = scheduler;
        }

        @Override
        public void start() {
            scheduler.start();
            running = true;
        }

        @Override
        public void stop() {
            running = false;
            scheduler.close();
        }

        @Override
        public boolean isRunning() {
            return running;
        }
    }
}
