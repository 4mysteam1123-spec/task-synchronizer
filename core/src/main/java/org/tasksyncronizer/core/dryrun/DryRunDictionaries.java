package org.tasksyncronizer.core.dryrun;

import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.mapping.EnumDictionary;

/**
 * Where a dry run gets the enum correspondences one side resolves through
 * (D136, ENM-9).
 *
 * <p>A port for the reason {@link DryRunUsers} is one: which correspondences a
 * side resolves through is decided by the flow's two connectors, while the
 * connection they are read over is the deployment's. A read, and outside any
 * advisory lock — a dictionary belongs to a <em>pair of systems</em> and is
 * shared by every flow spanning it, so no single flow's lock would be the right
 * one to take even if a lock were wanted (D34).
 *
 * <p><b>Not optional, and not a nicety.</b> A run that resolved through the
 * submitted document alone would report {@code VALUE_NOT_MAPPED} for every
 * value the pair's dictionary carries — that is, for exactly the values a
 * dictionary exists to hold — and an analyst would go looking for a defect in a
 * mapping that works. The whole point of the run is that it computes what the
 * transfer computes (D135).
 */
@FunctionalInterface
public interface DryRunDictionaries {

    EnumDictionary forSide(FlowConfigEnvelope envelope, SideLabel side);

    /**
     * A deployment that wires no dictionary: every correspondence is whatever
     * the document declares inline, which is the specified state and not a
     * weakening (MAP-3).
     */
    static DryRunDictionaries none() {
        return (envelope, side) -> EnumDictionary.empty();
    }
}
