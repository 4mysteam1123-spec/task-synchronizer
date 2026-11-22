package org.tasksyncronizer.core.restore;

import com.fasterxml.jackson.databind.JsonNode;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;

import java.util.Objects;

/**
 * What one flow declares about restoring a record (RST-1).
 *
 * <p>Off in exactly the same way whether the section is absent or declares
 * {@code false}, and read off the document the tick is running and never off
 * what the deployment wired: whether a record is re-created under a new number
 * must be answerable from the flow's own document (the rule {@code CR-10} states
 * for a declared master).
 *
 * @param enabled whether this flow re-creates a record on the side where it is
 *                gone, rebinding the same pair (RST-4)
 */
public record RestoreSettings(boolean enabled) {

    /** What a flow that declares nothing gets (RST-1.1). */
    public static final RestoreSettings DEFAULTS = new RestoreSettings(false);

    /** Reads what {@code flow} declares. */
    public static RestoreSettings of(FlowConfigEnvelope flow) {
        Objects.requireNonNull(flow, "flow");
        return inSection(flow.section(RestoreSections.RESTORE_KEY));
    }

    /**
     * The same, read straight off a stored document — for the callers that hold
     * the document the tick read and no envelope built from it.
     */
    public static RestoreSettings from(JsonNode document) {
        Objects.requireNonNull(document, "document");
        return inSection(document.path(RestoreSections.RESTORE_KEY));
    }

    private static RestoreSettings inSection(JsonNode section) {
        if (section == null || !section.isObject()) {
            return DEFAULTS;
        }
        JsonNode declared = section.path("enabled");
        return new RestoreSettings(declared.isBoolean() && declared.asBoolean());
    }
}
