package org.tasksyncronizer.core.operatorconsole;

import org.jooq.DSLContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tasksyncronizer.core.flowadmin.FlowState;
import org.tasksyncronizer.core.flowadmin.FlowStateRepository;

import java.util.Objects;
import java.util.UUID;

/**
 * Stops a flow the way an operator's own stop does, and records that it was not
 * an operator who did it (OPS-11, OPS-12.1).
 *
 * <p><b>Through the single writer of {@code flow.state} and through
 * deactivation</b>, both of them — never one. Writing the state alone leaves the
 * jobs on the schedule, which is a flow that says it is stopped and goes on
 * working; unscheduling alone leaves the desired state active with an empty
 * schedule, which is exactly the divergence FAPI-5 and UI-2.2 present as a fault
 * and which the platform therefore must not manufacture.
 *
 * <p><b>Already stopped is not a failure.</b> Two jobs of the same flow can both
 * decide to stop it — the backfill and the poll tick hold the lock in turn — and
 * the second one finding the flow stopped means the first got there, not that
 * something went wrong.
 */
public final class PlatformFlowStop implements FlowStopping {

    private static final Logger LOG = LoggerFactory.getLogger(PlatformFlowStop.class);

    private final FlowStateRepository states;
    private final FlowDeactivation deactivation;
    private final OperatorJournal journal;

    /**
     * @param deactivation taking the flow's jobs off the schedule, which is
     *                     {@code flow-activation}'s to do — narrowed to the one
     *                     call this needs so that stopping a flow does not pull
     *                     the whole activation stack, connectors and scheduler
     *                     included, into every context that merely counts
     *                     incidents
     */
    public PlatformFlowStop(
            FlowStateRepository states, FlowDeactivation deactivation, OperatorJournal journal) {
        this.states = Objects.requireNonNull(states, "states");
        this.deactivation = Objects.requireNonNull(deactivation, "deactivation");
        this.journal = Objects.requireNonNull(journal, "journal");
    }

    @Override
    public void stop(UUID flowId, String reason, DSLContext lockedContext) {
        Objects.requireNonNull(reason, "reason");
        if (states.find(lockedContext, flowId).filter(FlowState.ACTIVE::equals).isEmpty()) {
            LOG.debug("Flow {} is already stopped; the platform's stop is a no-op", flowId);
            return;
        }
        states.transitionTo(lockedContext, flowId, FlowState.STOPPED);
        // Deactivation takes no flow lock, which is what makes calling it from
        // inside a job holding one safe — the same property that lets an
        // operator stop a flow while it is busy.
        deactivation.deactivate(flowId);
        // The reason belongs here and nowhere else: `flow.state` carries the
        // desired state, so without this entry an operator sees a stop they did
        // not perform and cannot tell it from one they did.
        journal.record(lockedContext, flowId, JournalAction.FLOW_STOPPED_BY_PLATFORM, null, reason);
        LOG.warn("Flow {} stopped by the platform: {}", flowId, reason);
    }
}
