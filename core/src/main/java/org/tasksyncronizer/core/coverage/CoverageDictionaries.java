package org.tasksyncronizer.core.coverage;

import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.mapping.EnumDictionary;

/**
 * Where a coverage pass gets the enum correspondences one side resolves
 * through (D136, ENM-9), and where the report gets them again when it is read.
 *
 * <p>A port for the reason {@link CoverageUsers} is one: a dictionary belongs
 * to a <em>pair of systems</em> and is shared by every flow spanning it, so no
 * single flow's lock would be the right one to take (D34).
 *
 * <p>What is loaded for one page does not outlive that page, and must not: a
 * value added to the dictionary between two pages is meant to be visible to the
 * second (ENM-9, ENM-7). That is also why the accumulation holds values rather
 * than verdicts — a verdict taken per page would be several dictionaries'
 * answers mixed together with nothing to tell them apart.
 */
@FunctionalInterface
public interface CoverageDictionaries {

    EnumDictionary forSide(FlowConfigEnvelope envelope, SideLabel side);

    /**
     * A deployment that wires no dictionary: every correspondence is whatever
     * the document declares inline, which is the specified state and not a
     * weakening (MAP-3).
     */
    static CoverageDictionaries none() {
        return (envelope, side) -> EnumDictionary.empty();
    }
}
