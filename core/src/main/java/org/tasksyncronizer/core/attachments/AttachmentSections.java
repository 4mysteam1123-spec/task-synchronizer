package org.tasksyncronizer.core.attachments;

import com.fasterxml.jackson.databind.JsonNode;
import org.tasksyncronizer.core.connector.FieldKind;
import org.tasksyncronizer.core.flowconfig.ConfigViolation;
import org.tasksyncronizer.core.flowconfig.JsonSchemas;
import org.tasksyncronizer.core.flowconfig.SectionCheck;
import org.tasksyncronizer.core.flowconfig.SectionDescriptor;
import org.tasksyncronizer.core.flowconfig.SectionLevel;
import org.tasksyncronizer.core.flowconfig.ValidatedFlow;

import java.util.List;

/**
 * The part of a flow's configuration document this capability owns: that this
 * flow carries attachment bytes (LINK-31).
 *
 * <p><b>Registered here rather than in {@code mapping-config}</b>, because a
 * section is registered by whoever <em>reads</em> it, next to the code that
 * reads it — a shared schema file is not extended with another capability's
 * settings.
 *
 * <p><b>Off unless declared</b>, the same form the transfer of deletions takes
 * (DEL-13) and for the same reason: switched on by default, the first release
 * would push the whole accumulated attachment history of four configured flows
 * across this deployment, and none of them asked for it. A flow that declares
 * nothing gets no attachment job scheduled at all, so it pays neither the
 * advisory lock nor a read (LINK-9.4).
 *
 * <p><b>The section carries the declaration and nothing else.</b> The job's
 * interval and the size limit are properties of the nodes rather than of the
 * document — how often these nodes take a flow's lock, and how much they may
 * spill onto their own disk (CD-13, LINK-30) — and a second number declared by
 * the flow would be two answers to one fact. The native fields the references
 * come from belong to {@code mappings}, where every other native name is.
 */
public final class AttachmentSections {

    /** The flow-level key this capability reserves. */
    public static final String ATTACHMENTS_KEY = "attachments";

    /** The declaration, per flow (LINK-31). */
    public static final SectionDescriptor ATTACHMENTS = SectionDescriptor.of(
            ATTACHMENTS_KEY,
            SectionLevel.FLOW,
            JsonSchemas.readResource("/attachments/attachments-schema.json"),
            AttachmentSections::somethingToEnumerate);

    /** For a deployment registering this capability's configuration. */
    public static List<SectionDescriptor> descriptors() {
        return List.of(ATTACHMENTS);
    }

    /**
     * A flow that declares the transfer maps at least one {@code kind:
     * attachmentRef} field somewhere (LINK-31.2).
     *
     * <p>Without one the job is scheduled, takes the flow's lock every tick,
     * finds no reference recorded for any pair and reports that there is
     * nothing to carry — which is indistinguishable from a flow whose
     * attachments have all arrived. A mechanism that is switched on and has
     * nothing to enumerate looks like it is working and says nothing about it;
     * it is the same ground a skip rule that can never fire is refused on.
     *
     * <p>The rule needs the envelope rather than this section's own subtree,
     * which is why it is a {@link SectionCheck} and not something JSON Schema
     * could have said: what it reads is the {@code mappings} of every selection.
     */
    private static List<ConfigViolation> somethingToEnumerate(
            JsonNode section, String path, JsonNode document, ValidatedFlow flow) {

        if (!section.path("transferAttachments").asBoolean(false)) {
            return List.of();
        }
        if (declaresAnAttachmentReference(document)) {
            return List.of();
        }
        return List.of(ConfigViolation.section(ATTACHMENTS_KEY, path,
                "this flow declares the transfer of attachments and maps no kind: attachmentRef"
                        + " field on either side (LINK-31.2), so the job would take the flow's lock"
                        + " every tick and find nothing to carry — which reads exactly like a flow"
                        + " whose attachments have all arrived. Map the native field the references"
                        + " are read from, or drop the declaration."));
    }

    private static boolean declaresAnAttachmentReference(JsonNode document) {
        for (JsonNode selection : document.path("selections")) {
            for (JsonNode side : selection.path("mappings")) {
                for (JsonNode declaration : side.path("canonFields")) {
                    if (FieldKind.ATTACHMENT_REF.configured().equals(declaration.path("kind").asText())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private AttachmentSections() {
    }
}
