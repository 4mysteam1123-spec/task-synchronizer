package org.tasksyncronizer.core.comments;

import org.tasksyncronizer.core.orchestration.FlowJobHandlerRegistration;
import org.tasksyncronizer.core.orchestration.FlowJobKind;

import java.util.List;

/**
 * The scheduled work this capability owns, as registrations orchestration's
 * scheduler routes to (D34).
 *
 * <p>One kind, scheduled only for a flow whose document declares the transfer
 * (CMT-4) — the third such kind, after the reconciliation pass and the
 * attachment transfer — and one that holds the flow's lock for its whole
 * duration.
 *
 * <p>Built from here by the service's wiring rather than assembled there, so a
 * second job added to this class cannot pass its test while the deployment
 * stays untouched.
 */
public final class CommentFlowJobs {

    private CommentFlowJobs() {
    }

    /** The comment transfer. */
    public static FlowJobHandlerRegistration commentTransfer(CommentTransferCycle cycle) {
        return new FlowJobHandlerRegistration(FlowJobKind.COMMENT_TRANSFER, cycle);
    }

    /** Every kind this capability registers, in one list. */
    public static List<FlowJobHandlerRegistration> registrations(CommentTransferCycle cycle) {
        return List.of(commentTransfer(cycle));
    }
}
