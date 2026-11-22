package org.tasksyncronizer.core.attachments;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Objects;

/**
 * What one flow declares about carrying attachment bytes (LINK-31).
 *
 * <p>Off unless a document says otherwise, and off in exactly the same way
 * whether the section is absent or declares {@code false}: being deployed is
 * not a reason to start moving anybody's files.
 *
 * @param transferAttachments whether the attachment job carries content present
 *                            on one side of a pair to the other
 */
public record AttachmentSettings(boolean transferAttachments) {

    /** What a flow that declares nothing gets (LINK-31.1). */
    public static final AttachmentSettings DEFAULTS = new AttachmentSettings(false);

    /**
     * Reads what a stored document declares.
     *
     * <p>Off the document rather than off a {@code FlowConfigEnvelope}: both
     * readers — the job and activation, which decides what to schedule — have
     * the document in hand, and activation deliberately builds no envelope from
     * it. A second reading through the envelope would be a second answer to one
     * question with no caller to want it.
     */
    public static AttachmentSettings from(JsonNode document) {
        Objects.requireNonNull(document, "document");
        return inSection(document.path(AttachmentSections.ATTACHMENTS_KEY));
    }

    private static AttachmentSettings inSection(JsonNode section) {
        if (section == null || !section.isObject()) {
            return DEFAULTS;
        }
        JsonNode declared = section.path("transferAttachments");
        return new AttachmentSettings(declared.isBoolean() && declared.asBoolean());
    }
}
