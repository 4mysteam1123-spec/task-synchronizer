package org.tasksyncronizer.core.attachments;

import org.tasksyncronizer.core.orchestration.FlowJobHandlerRegistration;
import org.tasksyncronizer.core.orchestration.FlowJobKind;

import java.util.List;

/**
 * The scheduled work this capability owns, as registrations orchestration's
 * scheduler routes to (D34).
 *
 * <p>One kind, scheduled only for a flow whose document declares the transfer
 * (LINK-31) — the second such kind, after the reconciliation pass — and the one
 * kind that puts the flow's lock down while bytes move (ORCH-3, D145).
 *
 * <p>Built from here by the service's wiring rather than assembled there, so a
 * second job added to this class cannot pass its test while the deployment
 * stays untouched.
 */
public final class AttachmentFlowJobs {

    private AttachmentFlowJobs() {
    }

    /** The attachment transfer. */
    public static FlowJobHandlerRegistration attachmentTransfer(AttachmentTransferCycle cycle) {
        return new FlowJobHandlerRegistration(FlowJobKind.ATTACHMENT_TRANSFER, cycle);
    }

    /** Every kind this capability registers, in one list. */
    public static List<FlowJobHandlerRegistration> registrations(AttachmentTransferCycle cycle) {
        return List.of(attachmentTransfer(cycle));
    }
}
