package org.tasksyncronizer.core.operatorconsole;

import java.util.UUID;

/**
 * Taking a flow's jobs off the schedule — the half of stopping a flow that
 * belongs to {@code flow-activation} (OPS-11).
 *
 * <p>Narrowed to one call rather than depending on {@code FlowActivation}
 * itself, for a reason that showed up as soon as it was wired: activation needs
 * the deployment's connectors and its scheduler, so a threshold that held one
 * would drag both into every context that merely counts incidents — including
 * ones with no database, which have to start all the same (N6).
 *
 * <p>Safe to call from inside a job holding the flow's advisory lock, because
 * deactivation takes no lock. That is the same property that lets an operator
 * stop a flow while it is busy, which is when they most need to.
 */
@FunctionalInterface
public interface FlowDeactivation {

    void deactivate(UUID flowId);
}
