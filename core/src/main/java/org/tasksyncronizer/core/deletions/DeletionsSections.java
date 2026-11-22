package org.tasksyncronizer.core.deletions;

import org.tasksyncronizer.core.flowconfig.JsonSchemas;
import org.tasksyncronizer.core.flowconfig.SectionDescriptor;
import org.tasksyncronizer.core.flowconfig.SectionLevel;

import java.util.List;

/**
 * The part of a flow's configuration document this capability owns: that this
 * flow carries deletions (DEL-13).
 *
 * <p><b>Off unless declared, and the declaration is what schedules the
 * reconciliation pass at all.</b> The platform has chosen this shape twice
 * before — {@code replayUpdateRevisions} does nothing until it is declared, and a
 * restore is not performed until a flow declares {@code restore} — both because the cost
 * of being wrong cannot be undone. Here a third argument is added to those two:
 * the four flows this repository configures say nothing about deletions, so a
 * capability that were on by default would start erasing records in the
 * receiving system on the first tick after a release. A flow that declares
 * nothing therefore pays for this capability neither in the flow's advisory lock
 * nor in reads of its external systems (DEL-13.1).
 *
 * <p><b>Flow level rather than selection level.</b> A flow either carries
 * deletions or does not; every flow here has one selection, so the difference is
 * latent, and a flow whose selections disagree about what a deletion means is
 * one to split rather than one to configure.
 *
 * <p><b>Neither the reconciliation interval nor its read budget is here</b>, and
 * a document declaring one is refused by that name rather than accepted and
 * ignored (DEL-6.1). How often these nodes take a flow's lock and how much they
 * are willing to read of an external system is the deployment's question — the
 * same one CD-13 answers for the poll interval — and an ignored key is a setting
 * whose author believes it is in force.
 *
 * <p><b>No {@link org.tasksyncronizer.core.flowconfig.SectionCheck}.</b> What
 * the schema can say is all there is to say: a required boolean is expressible
 * in JSON Schema. The one rule worth stating about the flag — that a side the
 * flow writes nothing to receives no deletion (DEL-11.2) — is not a rule about
 * this section: it is read off the {@code mappings} section, by the transfer,
 * at the moment it has a deletion to carry.
 */
public final class DeletionsSections {

    /** The flow-level key this capability reserves. */
    public static final String DELETIONS_KEY = "deletions";

    /** The declaration, per flow (DEL-13). */
    public static final SectionDescriptor DELETIONS = SectionDescriptor.of(
            DELETIONS_KEY,
            SectionLevel.FLOW,
            JsonSchemas.readResource("/deletions/deletions-schema.json"));

    /** For a deployment registering this capability's configuration. */
    public static List<SectionDescriptor> descriptors() {
        return List.of(DELETIONS);
    }

    private DeletionsSections() {
    }
}
