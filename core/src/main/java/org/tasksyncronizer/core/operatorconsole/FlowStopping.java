package org.tasksyncronizer.core.operatorconsole;

import org.jooq.DSLContext;

import java.util.UUID;

/**
 * How this capability stops a flow that is breaking on the same cause every tick
 * (OPS-11).
 *
 * <p>A port, so that the two things stopping actually consists of — writing the
 * flow's desired state through its single writer, and taking its jobs off the
 * schedule — stay with the capabilities that own them, and this one does not
 * grow a second way of doing either.
 *
 * <p>Called at the <em>end</em> of a job, after that job has committed its own
 * work: a tick that stopped its flow half way would abandon the records it had
 * already read. Taking the jobs off the schedule from inside a running job is
 * safe because deactivation takes no flow lock — the same property that lets an
 * operator stop a flow while it is busy, which is when they most need to.
 */
@FunctionalInterface
public interface FlowStopping {

    /**
     * @param reason what to record in the operator journal, because
     *               {@code flow.state} carries the <em>desired</em> state and so
     *               cannot tell an operator's stop from the platform's — and an
     *               operator who cannot tell will press start and be stopped
     *               again, with no explanation (OPS-12.1)
     */
    void stop(UUID flowId, String reason, DSLContext lockedContext);

    /** For a context that cannot stop a flow: nothing is stopped, and nothing pretends to be. */
    static FlowStopping none() {
        return (flowId, reason, lockedContext) -> { };
    }
}
