package org.tasksyncronizer.core.revisionreplay;

import com.fasterxml.jackson.databind.JsonNode;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;

import java.util.Objects;

/**
 * What one selection of one flow declares about carrying accumulated history
 * (RR-1, D109).
 *
 * <p>Off unless a document says otherwise, and off in exactly the same way
 * whether the section is absent or declares {@code false}: an upgrade must not
 * start multiplying writes on every flow whose source keeps a history.
 *
 * @param replayUpdateRevisions whether the revisions accumulated since the last
 *                              applied one are carried one at a time rather than
 *                              collapsed into one update to the latest state
 */
public record RevisionReplaySettings(boolean replayUpdateRevisions) {

    /** What a flow that declares nothing gets (RR-1.1). */
    public static final RevisionReplaySettings DEFAULTS = new RevisionReplaySettings(false);

    /**
     * Reads what one selection of {@code flow} declares.
     *
     * @throws IllegalArgumentException if the flow does not synchronize
     *         {@code selection} — through the envelope's own accessor, so that
     *         "does this flow have that selection" has one answer
     */
    public static RevisionReplaySettings of(FlowConfigEnvelope flow, String selection) {
        Objects.requireNonNull(flow, "flow");
        Objects.requireNonNull(selection, "selection");
        JsonNode section = flow.section(selection, RevisionReplaySections.REVISION_REPLAY_KEY);
        if (section == null || !section.isObject()) {
            return DEFAULTS;
        }
        JsonNode declared = section.path("replayUpdateRevisions");
        return new RevisionReplaySettings(declared.isBoolean() && declared.asBoolean());
    }
}
