package org.tasksyncronizer.core.conflictresolution;

import org.tasksyncronizer.core.flowconfig.JsonSchemas;
import org.tasksyncronizer.core.flowconfig.SectionDescriptor;
import org.tasksyncronizer.core.flowconfig.SectionLevel;

/**
 * The part of a flow's configuration document this capability owns: which of the
 * two sides breaks a tie (CR-10, D65).
 *
 * <p><b>Optional, and the absence of the section is a declaration.</b> The
 * envelope requires {@code sides} and {@code selections} and nothing else, and a
 * registered section is optional by construction. Made required, this one would
 * declare all four stored documents invalid at once — while startup validation
 * checks the documents of active flows and the platform has no migration of a
 * stored document anywhere (FC-3.4 refuses retired spellings by name and
 * rewrites nothing). So a flow with no section declares no master, and a
 * divergence of both sides behaves exactly as it did before this capability
 * existed (CR-10.3, APL-5).
 *
 * <p><b>Flow level, and an object rather than a bare side label.</b> A flow
 * whose selections disagreed about which side wins a tie is a flow to split
 * rather than one to configure; and the optional threshold of D73 lands in the
 * same object as {@code alert} (CR-14, OCC-2, {@link MasterAlert}). The shape is
 * the incident threshold's and the transfer of deletions': declaring master is a
 * decision, never a default.
 *
 * <p><b>Two rules the schema cannot state</b> ({@link MasterSectionCheck}): the
 * declared side is immutable once the flow has a pair (CR-10.1), and a master on
 * a side out of which a selection opens no direction is refused by name
 * (CR-15).
 */
public final class MasterSections {

    /** The flow-level key this capability reserves. */
    public static final String MASTER_KEY = "master";

    /**
     * The declaration, per flow, with the two rules its schema cannot state.
     *
     * <p>The one way to build this descriptor, and there is deliberately no
     * constant beside it for "the section a deployment with no store registers":
     * that is {@code master(DeclaredMasterFacts.none())}, written where the
     * fallback is chosen, and a constant holding it would have had no caller
     * but a test.
     */
    public static SectionDescriptor master(DeclaredMasterFacts facts) {
        return SectionDescriptor.ofCheckedEvenWhenAbsent(
                MASTER_KEY,
                SectionLevel.FLOW,
                JsonSchemas.readResource("/conflictresolution/master-schema.json"),
                new MasterSectionCheck(facts)::check);
    }

    private MasterSections() {
    }
}
