package org.tasksyncronizer.core.deletions;

import org.tasksyncronizer.core.orchestration.FlowJobHandlerRegistration;
import org.tasksyncronizer.core.orchestration.FlowJobKind;

import java.util.List;

/**
 * The scheduled work this capability owns, as registrations orchestration's
 * scheduler routes to (D34).
 *
 * <p>One kind, and the cleanup of expired tombstones is a <em>step</em> of it
 * rather than a second one: a kind whose handler does nothing in the ordinary
 * case still takes the flow's advisory lock every tick to find that out, and a
 * retention measured in weeks has no use for a rhythm of its own (D23,
 * ORCH-3.4).
 *
 * <p>Built from here by the service's wiring rather than assembled there, so a
 * second job added to this class cannot pass its test while the deployment stays
 * untouched.
 */
public final class DeletionsFlowJobs {

    private DeletionsFlowJobs() {
    }

    /** The reconciliation pass, and the tombstone cleanup that is a step of it. */
    public static FlowJobHandlerRegistration reconciliationPass(ReconciliationCycle cycle) {
        return new FlowJobHandlerRegistration(FlowJobKind.RECONCILIATION_PASS, cycle);
    }

    /** Every kind this capability registers, in one list. */
    public static List<FlowJobHandlerRegistration> registrations(ReconciliationCycle cycle) {
        return List.of(reconciliationPass(cycle));
    }
}
