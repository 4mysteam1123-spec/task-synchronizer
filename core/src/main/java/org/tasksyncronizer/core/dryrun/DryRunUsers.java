package org.tasksyncronizer.core.dryrun;

import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.mapping.UserIdentityResolver;

/**
 * Where a dry run gets the identity registry one side resolves against (UM-8).
 *
 * <p>A port for the reason {@link LinkTargets} is one: which registry a side
 * resolves against is the flow's, while the connection it is read over is the
 * deployment's. A read, and outside any advisory lock — the registry belongs to
 * a system rather than to a flow, so no single flow's lock would be the right
 * one to take even if a lock were wanted.
 */
@FunctionalInterface
public interface DryRunUsers {

    UserIdentityResolver forSide(FlowConfigEnvelope envelope, SideLabel side);

    /** A deployment with nothing recorded: every identifier is unmapped, as UM says (D26). */
    static DryRunUsers empty() {
        return (envelope, side) -> UserIdentityResolver.empty();
    }
}
