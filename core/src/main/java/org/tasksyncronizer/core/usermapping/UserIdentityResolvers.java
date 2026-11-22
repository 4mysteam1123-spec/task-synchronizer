package org.tasksyncronizer.core.usermapping;

import org.jooq.DSLContext;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.mapping.UserIdentityResolver;

/**
 * Where a pass gets the user registry for one side of one flow (UM-8).
 *
 * <p>{@link UserIdentityResolver} carries neither a flow nor a side, and with a
 * populated registry it cannot: {@code resolve("ivanov", "login")} has to know
 * whose records to look in, and {@code toNative(identity, "login")} whose
 * identifier to give back. Rather than change that interface — it belongs to
 * {@code mapping-config}, which owns {@code $resolveUser()} and the field's
 * policy — this capability introduces a factory in front of it, and the call
 * sites take the factory instead of a ready-made instance. Both channels of one
 * field still go through one bound instance, so "one directory serves a field's
 * two channels" stays true.
 */
@FunctionalInterface
public interface UserIdentityResolvers {

    /**
     * The registry of the system {@code side} names, as this pass sees it.
     *
     * @param pass the {@link DSLContext} carrying the flow's advisory lock —
     *             both the connection the registry is read over and the token
     *             that identifies the pass, since a pass finishes on the
     *             registry state it began with (UM-11)
     */
    UserIdentityResolver forSide(DSLContext pass, FlowConfigEnvelope flow, SideLabel side);

    /**
     * A deployment that has imported no directory and recorded no manual
     * mapping: every identifier is unmapped in both directions and the field's
     * {@code onUnmapped} policy fires (D26, UM-6.2). The specified behavior of
     * an empty registry, not a stand-in.
     */
    static UserIdentityResolvers empty() {
        return (pass, flow, side) -> UserIdentityResolver.empty();
    }
}
