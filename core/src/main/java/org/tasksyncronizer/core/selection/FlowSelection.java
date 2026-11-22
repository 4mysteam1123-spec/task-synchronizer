package org.tasksyncronizer.core.selection;

import com.fasterxml.jackson.databind.JsonNode;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/**
 * What one selection's {@code scope} section says, as the connector contract
 * already takes it: a {@link ScopeDescriptor} per side (D98).
 *
 * <p>The one place a declared selection becomes a scope. Every pass that
 * enumerates a side resolves it here, from {@code (document, selection,
 * side)}, and from nothing else — a constant chosen at a call site is how the
 * backfill came to hand every connector an empty descriptor and load every
 * record once per selection the flow declared.
 *
 * <p>Nothing here is a new parameter on the D8 surface, and deliberately:
 * {@code ScopeDescriptor} is defined as the flow configuration fragment, and a
 * second route would be a second thing every connector author has to be told
 * about (D8, D98).
 */
public final class FlowSelection {

    private final Map<SideLabel, ScopeDescriptor> bySide;

    private FlowSelection(Map<SideLabel, ScopeDescriptor> bySide) {
        this.bySide = bySide;
    }

    /**
     * @param flow       a validated document — the section's own subtree has
     *                   already been refused if it named a side this flow does
     *                   not declare
     * @param selection the selection being resolved
     * @throws IllegalArgumentException if the flow does not synchronize
     * {@code selection}. Answering "that side in full" for a selection nobody
     * declared would enumerate a whole external system under a key no
     * configuration mentions.
     */
    public static FlowSelection of(FlowConfigEnvelope flow, String selection) {
        Objects.requireNonNull(flow, "flow");
        Objects.requireNonNull(selection, "selection");
        // Throws for a selection the flow does not synchronize, which is the
        // check above — read through the envelope so there is one answer to
        // "does this flow have that selection", not two.
        JsonNode section = flow.section(selection, ScopeSections.SCOPE_KEY);

        Map<SideLabel, ScopeDescriptor> bySide = new EnumMap<>(SideLabel.class);
        if (section != null && section.isObject()) {
            for (SideLabel side : SideLabel.values()) {
                JsonNode declared = section.get(side.name());
                if (declared != null && declared.isObject()) {
                    bySide.put(side, ScopeDescriptor.of(declared));
                }
            }
        }
        return new FlowSelection(bySide);
    }

    /**
     * Whether this selection declared a scope for {@code side} at all, as
     * against falling back to the whole of it.
     *
     * <p>Asked because the two cases are the same {@link ScopeDescriptor} to
     * everything downstream and are not the same decision. "Everything on that
     * side" is a legitimate thing for a flow to mean, and a fallback nobody can
     * see is how a flow comes to enumerate a whole external system — and, since
     * steady state reads the own side too (F17), to create a counterpart for
     * every record of it. Whoever enumerates a side may therefore say which of
     * the two it is doing; nothing here decides that for them.
     */
    public boolean declaresScopeFor(SideLabel side) {
        Objects.requireNonNull(side, "side");
        return bySide.containsKey(side);
    }

    /**
     * The scope to hand the connector serving {@code side}, or the whole of
     * that side where this selection declared no scope for it.
     */
    public ScopeDescriptor scopeFor(SideLabel side) {
        Objects.requireNonNull(side, "side");
        // The whole of that side — the empty descriptor, which is what every
        // flow has handed its connectors since the contract shipped. A side
        // that declares no scope therefore behaves exactly as it does
        // today, which is what makes this section backward-compatible by
        // construction rather than by migration.
        return bySide.getOrDefault(side, ScopeDescriptor.everything());
    }
}
