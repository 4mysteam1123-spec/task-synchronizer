package org.tasksyncronizer.core.revisionreplay;

import org.tasksyncronizer.core.flowconfig.JsonSchemas;
import org.tasksyncronizer.core.flowconfig.SectionDescriptor;
import org.tasksyncronizer.core.flowconfig.SectionLevel;

import java.util.List;

/**
 * The part of a flow's configuration document this capability owns: whether the
 * revisions a source accumulates between two polls of one selection are carried
 * one at a time (RR-1, D109).
 *
 * <p><b>Its own section, beside Δ and deliberately not inside it.</b> The two
 * sit at the same level and answer different questions — {@code changeDetection}
 * says how far back a poll reaches, this says what is done with what the poll
 * finds — and they belong to different capabilities. A key added to another
 * capability's section is a key whose owner cannot be read off the document, and
 * a key matching no registered section is refused by name (D109), so there is no
 * third possibility where it is quietly accepted by neither.
 *
 * <p><b>No {@link org.tasksyncronizer.core.flowconfig.SectionCheck}.</b> The one
 * rule worth stating about the flag — that it does nothing unless the side the
 * history is read from declares {@code supportsRevisions} — is not a rule about
 * the document at all: which connectors a deployment serves and what they can do
 * is a property of these nodes, and a save on one node would be judged by what
 * another node happens to have deployed. It is said where the flag is read
 * instead, once per flow, selection and side ({@link SteadyStateReplay}).
 */
public final class RevisionReplaySections {

    /** The selection-level key this capability reserves. */
    public static final String REVISION_REPLAY_KEY = "revisionReplay";

    /** The flag, per selection (RR-1, D109). */
    public static final SectionDescriptor REVISION_REPLAY = SectionDescriptor.of(
            REVISION_REPLAY_KEY,
            SectionLevel.SELECTION,
            JsonSchemas.readResource("/revisionreplay/revision-replay-schema.json"));

    /** For a deployment registering this capability's configuration. */
    public static List<SectionDescriptor> descriptors() {
        return List.of(REVISION_REPLAY);
    }

    private RevisionReplaySections() {
    }
}
