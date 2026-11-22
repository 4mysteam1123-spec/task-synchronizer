package org.tasksyncronizer.core.comments;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Objects;

/**
 * What one flow declares about carrying comments (CMT-4).
 *
 * <p>Off unless a document says otherwise, and off in exactly the same way
 * whether the section is absent or declares {@code false}: being deployed is
 * not a reason to start copying anybody's comments into anybody's system.
 *
 * @param transferComments whether the comment job carries a comment written on
 *                         one side of a pair to the other
 * @param attribution      what becomes of the author and the time. Never
 *                         guessed: the save path refuses a document that turns
 *                         the transfer on without saying (CMT-5). The value
 *                         here for a flow that carries nothing is
 *                         {@link CommentAttribution#NONE} and is read by
 *                         nobody — a field whose value cannot be reached is
 *                         better than an optional that every reader has to
 *                         unwrap
 */
public record CommentSettings(boolean transferComments, CommentAttribution attribution) {

    /** What a flow that declares nothing gets (CMT-4.1). */
    public static final CommentSettings DEFAULTS =
            new CommentSettings(false, CommentAttribution.NONE);

    public CommentSettings {
        Objects.requireNonNull(attribution, "attribution");
    }

    /**
     * Reads what a stored document declares.
     *
     * <p>Off the document rather than off a {@code FlowConfigEnvelope}: both
     * readers — the job and activation, which decides what to schedule — have
     * the document in hand, and activation deliberately builds no envelope from
     * it.
     */
    public static CommentSettings from(JsonNode document) {
        Objects.requireNonNull(document, "document");
        JsonNode section = document.path(CommentSections.COMMENTS_KEY);
        if (section == null || !section.isObject()) {
            return DEFAULTS;
        }
        JsonNode declared = section.path("transferComments");
        if (!declared.isBoolean() || !declared.asBoolean()) {
            return DEFAULTS;
        }
        CommentAttribution attribution =
                CommentAttribution.ofConfigured(section.path("attribution").asText(null));
        if (attribution == null) {
            // Unreachable through the save path, which refuses such a document
            // (CMT-4.2). Read as NONE rather than raised, because this is the
            // job's own reading of a stored document and a throw here would
            // stop a flow over something the surface is responsible for; read
            // as HEADER it would invent a signature nobody asked for.
            return new CommentSettings(true, CommentAttribution.NONE);
        }
        return new CommentSettings(true, attribution);
    }
}
