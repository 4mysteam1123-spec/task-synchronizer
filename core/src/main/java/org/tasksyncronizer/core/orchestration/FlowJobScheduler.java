package org.tasksyncronizer.core.orchestration;

import com.fasterxml.jackson.databind.SerializationFeature;
import com.github.kagkarlsson.scheduler.Scheduler;
import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.exceptions.ExecutionException;
import com.github.kagkarlsson.scheduler.exceptions.TaskInstanceCurrentlyExecutingException;
import com.github.kagkarlsson.scheduler.exceptions.TaskInstanceNotFoundException;
import com.github.kagkarlsson.scheduler.serializer.JacksonSerializer;
import com.github.kagkarlsson.scheduler.serializer.Serializer;
import com.github.kagkarlsson.scheduler.task.Task;
import com.github.kagkarlsson.scheduler.task.TaskInstanceId;
import com.github.kagkarlsson.scheduler.task.helper.RecurringTaskWithPersistentSchedule;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The platform's embedded scheduler (D33): one persistent, cluster-safe
 * scheduler running inside the service process, with no separately deployed
 * orchestrator (N6) and no per-flow trigger declared in code.
 *
 * <p>There is exactly <b>one</b> task type — a generic "flow job" whose
 * parameters (which flow, which {@link FlowJobKind}, which interval) live in
 * the scheduled row as {@link FlowJobData}. Consequences:
 * <ul>
 *   <li>Activating a flow, changing its interval, and deactivating it are
 *       {@link #schedule} / {@link #unschedule} — row writes against a running
 *       service, no restart and no redeploy (F12).</li>
 *   <li>Adding a new <em>kind</em> of scheduled work means adding a
 *       {@link FlowJobHandler}, not a new scheduler, task type, or trigger.</li>
 *   <li>Multiple instances can run this same scheduler against one database:
 *       db-scheduler claims each execution through the database, so a given
 *       execution runs on one node (N11), and {@link FlowLock} additionally
 *       keeps two nodes' jobs for the <em>same flow</em> from overlapping
 *       (D34).</li>
 * </ul>
 *
 * <p>Nothing here can mark a flow "done": a job's completion always
 * reschedules from the interval in its own row, so an activated flow keeps
 * ticking until an operator unschedules it (F1).
 */
public final class FlowJobScheduler implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(FlowJobScheduler.class);

    /**
     * The single task name every flow job shares. Not per-flow and not
     * per-kind: those are data on the instance, not identity in code.
     */
    static final String TASK_NAME = "flow-job";

    private final Scheduler scheduler;
    private final RecurringTaskWithPersistentSchedule<FlowJobData> flowJob;
    private final Serializer serializer;
    private final DSLContext dsl;
    private final AtomicBoolean stopping = new AtomicBoolean();

    private FlowJobScheduler(
            Scheduler scheduler,
            RecurringTaskWithPersistentSchedule<FlowJobData> flowJob,
            Serializer serializer,
            DataSource dataSource) {
        this.scheduler = scheduler;
        this.flowJob = flowJob;
        this.serializer = serializer;
        this.dsl = DSL.using(dataSource, SQLDialect.POSTGRES);
    }

    public static FlowJobScheduler create(
            DataSource dataSource, Map<FlowJobKind, FlowJobHandler> handlers) {
        return create(dataSource, handlers, FlowJobSchedulerSettings.DEFAULTS);
    }

    public static FlowJobScheduler create(
            DataSource dataSource,
            Map<FlowJobKind, FlowJobHandler> handlers,
            FlowJobSchedulerSettings settings) {

        // Key type from the enum class, not inferred from the argument: the
        // EnumMap(Map) copy constructor rejects an empty non-EnumMap, and zero
        // handlers is a valid state here.
        Map<FlowJobKind, FlowJobHandler> registry = new EnumMap<>(FlowJobKind.class);
        registry.putAll(handlers);
        FlowLock flowLock = new FlowLock(dataSource);

        RecurringTaskWithPersistentSchedule<FlowJobData> flowJob =
                Tasks.recurringWithPersistentSchedule(TASK_NAME, FlowJobData.class)
                        .execute((instance, context) -> runUnderFlowLock(
                                flowLock, registry, instance.getData()));

        // Task data as JSON rather than Java serialization: the row is an
        // operator-facing artifact (N8 ships no UI), and a schedule nobody can
        // read is not really "configuration as data". Durations go out in
        // ISO-8601 for the same reason — `PT10M` over `600.000000000`.
        Serializer serializer = new JacksonSerializer(
                mapper -> mapper.disable(SerializationFeature.WRITE_DURATIONS_AS_TIMESTAMPS));

        LOG.info("Embedded scheduler built: {} worker thread(s), polling every {}, a job whose node"
                        + " misses {} heartbeat(s) of {} is run again — this node runs the jobs of any"
                        + " flow whose advisory lock it wins (N11, D34); {} job kind(s) have a handler"
                        + " here: {}",
                settings.threads(), settings.pollingInterval(), settings.missedHeartbeatsLimit(),
                settings.heartbeatInterval(), registry.size(), registry.keySet());

        Scheduler scheduler = Scheduler.create(dataSource, List.<Task<?>>of(flowJob))
                .pollingInterval(settings.pollingInterval())
                .threads(settings.threads())
                // How long a flow stays unpolled after the node running its job
                // dies (#86). The row that node picked is given back by nothing
                // but this timeout — a node coming up again under the same name
                // does not reclaim it — and the task's dead-execution handler
                // then runs it again at once, which is safe: a tick re-reads
                // from a watermark written only after a whole tick, and the dead
                // node's advisory lock went with its connection (ORCH-4).
                .heartbeatInterval(settings.heartbeatInterval())
                .missedHeartbeatsLimit(settings.missedHeartbeatsLimit())
                .serializer(serializer)
                // A schedule change made on this node takes effect at once
                // instead of waiting out a polling interval (F12).
                .enableImmediateExecution()
                .registerShutdownHook()
                .build();

        return new FlowJobScheduler(scheduler, flowJob, serializer, dataSource);
    }

    public void start() {
        // Said because the opposite is silent and indistinguishable: a
        // deployment whose scheduler never started (a refresh that failed
        // before lifecycle start) serves HTTP, answers the console, shows every
        // flow as ACTIVE, and runs not one tick. Nothing else in the artifact
        // reports that difference.
        scheduler.start();
        LOG.info("Embedded scheduler started; scheduled flow jobs are now being picked up");
    }

    @Override
    public void close() {
        // Once, though this is deliberately called twice: the lifecycle bean
        // stops the scheduler on context close and the bean's destroyMethod is
        // the backstop for a refresh that failed before lifecycle start, and
        // the two overlapping is harmless because `Scheduler.stop()` returns
        // early. A line each would report two shutdowns where there was one.
        if (stopping.compareAndSet(false, true)) {
            LOG.info("Stopping the embedded scheduler; jobs in flight finish under their flow's lock");
        }
        scheduler.stop();
    }

    /**
     * Schedules {@code kind} for {@code flowId} every {@code interval}, or
     * changes the interval if it is already scheduled — the same data
     * operation either way, applied while the service runs (F12).
     */
    public void schedule(UUID flowId, FlowJobKind kind, Duration interval) {
        FlowJobData data = new FlowJobData(flowId, kind, interval);
        try {
            scheduler.schedule(
                    flowJob.schedulableInstance(instanceIdOf(flowId, kind), data),
                    SchedulerClient.ScheduleOptions.WHEN_EXISTS_RESCHEDULE);
        } catch (TaskInstanceCurrentlyExecutingException | ExecutionException e) {
            // Both mean the same thing: the job is executing right now.
            // db-scheduler refuses to reschedule an execution it has already
            // picked (TaskInstanceCurrentlyExecutingException), and its
            // version-guarded update fails if the pick happens between reading
            // the row and writing it (ExecutionException, "updated 0").
            //
            // Failing here would make an operator's edit depend on catching the
            // flow between ticks, which F12 does not allow — so the new
            // interval is written to the row instead. The running execution
            // completes and reschedules itself from the interval it was started
            // with; every evaluation after that reads the new one.
            replaceTaskData(flowId, kind, data);
        }
    }

    /**
     * Removes {@code kind} from {@code flowId}'s schedule. This is the only
     * way a flow stops being processed — there is no "finished" state that
     * would do it on the platform's own initiative (F1).
     */
    public void unschedule(UUID flowId, FlowJobKind kind) {
        try {
            scheduler.cancel(taskInstanceIdOf(flowId, kind));
        } catch (TaskInstanceNotFoundException e) {
            LOG.debug("{} was not scheduled for flow {}; nothing to unschedule", kind, flowId);
        } catch (TaskInstanceCurrentlyExecutingException | ExecutionException e) {
            // As in schedule(): deactivating a flow cannot be conditional on
            // its tick not running right now (F12). The row goes; the tick in
            // flight finishes under its lock and finds nothing to reschedule.
            deleteScheduledRow(flowId, kind);
        }
    }

    /**
     * When this job is next due, or empty if it is not scheduled.
     */
    public Optional<Instant> nextExecution(UUID flowId, FlowJobKind kind) {
        return scheduled(flowId, kind).map(JobSchedule::nextExecution);
    }

    /**
     * This job as the scheduler holds it — when it is next due and how many of
     * its runs failed in a row (#90) — or empty if it is not scheduled.
     */
    public Optional<JobSchedule> scheduled(UUID flowId, FlowJobKind kind) {
        return scheduler.getScheduledExecution(taskInstanceIdOf(flowId, kind))
                .map(execution -> new JobSchedule(execution.getExecutionTime(),
                        execution.getConsecutiveFailures(), execution.getLastFailure()));
    }

    /**
     * One scheduled row per (flow, job kind) — so a flow's poll tick and its
     * initial load are independent schedules, while a second attempt to
     * schedule the same pair updates the existing row instead of duplicating
     * the work.
     */
    static String instanceIdOf(UUID flowId, FlowJobKind kind) {
        return flowId + ":" + kind.name();
    }

    private TaskInstanceId taskInstanceIdOf(UUID flowId, FlowJobKind kind) {
        return flowJob.instanceId(instanceIdOf(flowId, kind));
    }

    /**
     * Writes the job's parameters straight to its scheduled row, leaving
     * {@code version} and {@code execution_time} alone so a concurrently
     * running execution can still complete and reschedule normally.
     */
    private void replaceTaskData(UUID flowId, FlowJobKind kind, FlowJobData data) {
        int updated = dsl.execute(
                "update scheduled_tasks set task_data = ?"
                        + " where task_name = ? and task_instance = ?",
                serializer.serialize(data), TASK_NAME, instanceIdOf(flowId, kind));
        if (updated != 1) {
            throw new IllegalStateException(
                    "Expected to update one scheduled row for " + kind + " of flow " + flowId
                            + ", updated " + updated);
        }
    }

    private void deleteScheduledRow(UUID flowId, FlowJobKind kind) {
        dsl.execute("delete from scheduled_tasks where task_name = ? and task_instance = ?",
                TASK_NAME, instanceIdOf(flowId, kind));
    }

    private static void runUnderFlowLock(
            FlowLock flowLock, Map<FlowJobKind, FlowJobHandler> registry, FlowJobData job) {

        // Every job of every flow passes here, so this is where the flow and
        // the kind enter the logging context — once, rather than being
        // remembered by each of the thirty-odd classes a tick reaches
        // (FlowJobLogging).
        FlowJobLogging.around(job.flowId(), job.jobKind(), () -> {
            FlowJobHandler handler = registry.get(job.jobKind());
            if (handler == null) {
                // Left scheduled on purpose: the row is valid configuration, this
                // node just has no implementation for it (e.g. mid-rollout). It
                // will run once a node that does picks it up.
                //
                // Thrown and not also logged here: the boundary this runs
                // inside reports a job that threw, at WARN, naming the flow,
                // the kind and this message — so a line of its own would say
                // the same thing twice, which is the noise this platform's
                // logging is deliberately short of.
                throw new IllegalStateException(
                        "No handler registered for job kind " + job.jobKind()
                                + " of flow " + job.flowId()
                                + "; the schedule is left alone and a node that serves that kind"
                                + " will pick it up");
            }
            // The windowed form for every kind: the window is offered and only
            // a handler that overrides the three-argument method uses it, so
            // this is one code path rather than a branch on job kind.
            return flowLock.tryRunReleasably(
                    job.flowId(), (locked, window) -> handler.run(job.flowId(), locked, window));
        });
    }
}
