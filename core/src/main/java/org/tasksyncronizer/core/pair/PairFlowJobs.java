package org.tasksyncronizer.core.pair;

import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;
import org.tasksyncronizer.core.operatorconsole.IncidentThreshold;
import org.tasksyncronizer.core.orchestration.FlowJobHandlerRegistration;
import org.tasksyncronizer.core.orchestration.FlowJobKind;

import java.util.List;

/**
 * The scheduled work this capability owns, as registrations orchestration's
 * scheduler routes to (D34).
 *
 * <p>Two kinds and no more. {@code INITIAL_LOAD} is left to initial-load, which
 * owns that job's body; {@code REVISION_REPLAY} and
 * {@code CROSS_FLOW_RECOMPUTE} likewise belong to the capabilities that define
 * them.
 *
 * <p>Both ship complete and <em>unscheduled</em>. Calling
 * {@link org.tasksyncronizer.core.orchestration.FlowJobScheduler#schedule} for
 * a flow is nobody's today — no change owns flow activation — so
 * {@code DEFERRED_TTL_EXPIRY} sits exactly where {@code POLL_MERGE_TICK} sits,
 * and this capability does not invent a flow-activation path to close a gap
 * that is platform-wide rather than its own.
 */
public final class PairFlowJobs {

    private PairFlowJobs() {
    }

    /**
     * The poll/merge tick, running {@code cycleBody} before its state work.
     *
     * <p>The service's wiring builds its bean from here rather than
     * constructing an equivalent registration of its own, so a third job added
     * to this class cannot pass its test while the deployment stays untouched.
     */
    public static FlowJobHandlerRegistration pollMergeTick(
            PairLifecycle lifecycle, PollMergeCycleBody cycleBody) {
        return new FlowJobHandlerRegistration(
                FlowJobKind.POLL_MERGE_TICK, new PollMergeTickHandler(lifecycle, cycleBody));
    }

    /** The deferred-work TTL sweep (D30). */
    public static FlowJobHandlerRegistration deferredTtlExpiry(
            PairLifecycle lifecycle, FlowConfigRepository configs, IncidentIntake incidents) {
        return deferredTtlExpiry(lifecycle, configs, incidents, IncidentThreshold.none());
    }

    /** The same, with the threshold this job owes an evaluation of (OPS-11). */
    public static FlowJobHandlerRegistration deferredTtlExpiry(
            PairLifecycle lifecycle,
            FlowConfigRepository configs,
            IncidentIntake incidents,
            IncidentThreshold threshold) {
        return new FlowJobHandlerRegistration(FlowJobKind.DEFERRED_TTL_EXPIRY,
                new DeferredTtlExpiryHandler(lifecycle, configs, incidents, threshold));
    }

    /** Every kind this capability registers, in one list. */
    public static List<FlowJobHandlerRegistration> registrations(
            PairLifecycle lifecycle,
            PollMergeCycleBody cycleBody,
            FlowConfigRepository configs,
            IncidentIntake incidents) {
        return registrations(lifecycle, cycleBody, configs, incidents, IncidentThreshold.none());
    }

    /** Every kind this capability registers, with the threshold each owes (OPS-11). */
    public static List<FlowJobHandlerRegistration> registrations(
            PairLifecycle lifecycle,
            PollMergeCycleBody cycleBody,
            FlowConfigRepository configs,
            IncidentIntake incidents,
            IncidentThreshold threshold) {
        return List.of(
                pollMergeTick(lifecycle, cycleBody),
                deferredTtlExpiry(lifecycle, configs, incidents, threshold));
    }
}
