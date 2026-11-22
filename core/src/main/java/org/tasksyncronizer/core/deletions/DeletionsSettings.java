package org.tasksyncronizer.core.deletions;

import com.fasterxml.jackson.databind.JsonNode;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;

import java.util.Objects;

/**
 * What one flow declares about deletions (DEL-13).
 *
 * <p>Off unless a document says otherwise, and off in exactly the same way
 * whether the section is absent or declares {@code false}: a release must not
 * start deleting records in anybody's system on the strength of having been
 * deployed.
 *
 * <p>Read from the envelope rather than from the raw document, so that "does
 * this flow declare it" has the one answer every other section gets.
 *
 * @param transferDeletions whether this flow reconciles its sides against its
 *                          pairs and carries a confirmed, uncontested deletion
 *                          to the opposite side
 */
public record DeletionsSettings(boolean transferDeletions) {

    /** What a flow that declares nothing gets (DEL-13.1). */
    public static final DeletionsSettings DEFAULTS = new DeletionsSettings(false);

    /** Reads what {@code flow} declares. */
    public static DeletionsSettings of(FlowConfigEnvelope flow) {
        Objects.requireNonNull(flow, "flow");
        return inSection(flow.section(DeletionsSections.DELETIONS_KEY));
    }

    /**
     * The same, read straight off a stored document.
     *
     * <p>For the one caller that has a document and no envelope: activation,
     * which reads what a flow declares in order to decide what to schedule and
     * deliberately does not build an envelope out of a document it is trying to
     * report the faults of.
     */
    public static DeletionsSettings from(JsonNode document) {
        Objects.requireNonNull(document, "document");
        return inSection(document.path(DeletionsSections.DELETIONS_KEY));
    }

    private static DeletionsSettings inSection(JsonNode section) {
        if (section == null || !section.isObject()) {
            return DEFAULTS;
        }
        JsonNode declared = section.path("transferDeletions");
        return new DeletionsSettings(declared.isBoolean() && declared.asBoolean());
    }
}
