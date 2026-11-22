package org.tasksyncronizer.core.orchestration;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.github.kagkarlsson.scheduler.task.helper.ScheduleAndData;
import com.github.kagkarlsson.scheduler.task.schedule.FixedDelay;
import com.github.kagkarlsson.scheduler.task.schedule.Schedule;

import java.io.Serial;
import java.time.Duration;
import java.util.Objects;
import java.util.UUID;

/**
 * The persisted parameters of one scheduled flow job: which flow, which kind
 * of work, and how often. Stored as JSON in {@code scheduled_tasks.task_data},
 * which is what makes the schedule data rather than code (D33) and lets an
 * operator read — or change (F12) — a flow's interval straight from the table.
 *
 * <p>Deliberately not a record: db-scheduler deserializes task data by field,
 * needing a no-arg constructor, exactly as its own {@code PlainScheduleAndData}
 * does.
 */
public final class FlowJobData implements ScheduleAndData {

    @Serial
    private static final long serialVersionUID = 1L;

    private final Schedule schedule;
    private final UUID flowId;
    private final FlowJobKind jobKind;

    private FlowJobData() { // For serializers
        this.schedule = null;
        this.flowId = null;
        this.jobKind = null;
    }

    public FlowJobData(UUID flowId, FlowJobKind jobKind, Duration interval) {
        this.flowId = Objects.requireNonNull(flowId, "flowId");
        this.jobKind = Objects.requireNonNull(jobKind, "jobKind");
        Objects.requireNonNull(interval, "interval");
        // FixedDelay.of(Duration) is the one factory in db-scheduler that does
        // not validate its argument — ofSeconds/ofMinutes/ofHours do. A zero
        // or negative delay leaves the job permanently due, so the poller
        // re-runs the flow as fast as it can claim it.
        if (interval.isZero() || interval.isNegative()) {
            throw new IllegalArgumentException("interval must be positive: " + interval);
        }
        this.schedule = FixedDelay.of(interval);
    }

    @Override
    public Schedule getSchedule() {
        return schedule;
    }

    /**
     * The payload of this task instance is the instance itself — there is no
     * separate business object to carry. Not serialized: the fields already
     * are, and returning {@code this} to Jackson would recurse.
     */
    @Override
    @JsonIgnore
    public Object getData() {
        return this;
    }

    public UUID flowId() {
        return flowId;
    }

    public FlowJobKind jobKind() {
        return jobKind;
    }

    @Override
    public String toString() {
        return "FlowJobData{flow=" + flowId + ", kind=" + jobKind + ", schedule=" + schedule + '}';
    }
}
