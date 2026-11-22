package org.tasksyncronizer.core.enumdictionary;

import org.jooq.DSLContext;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.mapping.EnumDictionary;

/**
 * Where a pass gets the enum dictionary for one side of one flow (ENM-9).
 *
 * <p>{@link EnumDictionary} carries neither a pair nor a side, and with a
 * populated store it cannot: which row answers depends on the two connectors
 * the flow names, and which half of that row is this side's depends on which
 * connector serves it. A factory in front of it, exactly as
 * {@code UserIdentityResolvers} stands in front of the identity registry —
 * the interface itself belongs to {@code mapping-config}, which owns
 * {@code $mapEnum()} and the field's policy.
 */
@FunctionalInterface
public interface EnumDictionaries {

    /**
     * A deployment that wires no dictionary: every canonical field resolves
     * through whatever its side declares inline, and through nothing else. The
     * specified behavior of an empty dictionary, not a stand-in.
     */
    static EnumDictionaries empty() {
        return (pass, flow, side) -> EnumDictionary.empty();
    }

    /**
     * This side's half of the pair's dictionary, as this pass sees it.
     *
     * @param pass the {@link DSLContext} carrying the flow's advisory lock —
     *             both the connection the values are read over and the token
     *             that scopes them, since ENM-9 requires what a tick loaded not
     *             to outlive that tick
     */
    EnumDictionary forSide(DSLContext pass, FlowConfigEnvelope flow, SideLabel side);
}
