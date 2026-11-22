package org.tasksyncronizer.core.coverage;

import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.mapping.UserIdentityResolver;

/**
 * Where a coverage pass gets the identity registry one side resolves against
 * (UM-8), and where the report gets it again when it is read.
 *
 * <p>A port for the reason {@code DryRunUsers} is one: which registry a side
 * resolves against is the flow's, while the connection it is read over is the
 * deployment's — and a registry belongs to a system rather than to a flow, so
 * no single flow's advisory lock would be the right one to take even if a lock
 * were wanted (D34).
 *
 * <p><b>Asked twice on purpose.</b> The pass resolves through it as the
 * transfer would, so that a canonical value exists for the write half to be
 * computed from; the <em>verdict</em> is taken later, when the report is read,
 * from this same port — which is what makes a correction to the registry show
 * up without a new enumeration (COV-5).
 */
@FunctionalInterface
public interface CoverageUsers {

    UserIdentityResolver forSide(FlowConfigEnvelope envelope, SideLabel side);

    /** A deployment with nothing recorded: every identifier is unmapped, as UM says (D26). */
    static CoverageUsers empty() {
        return (envelope, side) -> UserIdentityResolver.empty();
    }
}
