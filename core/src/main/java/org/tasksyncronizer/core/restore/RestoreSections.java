package org.tasksyncronizer.core.restore;

import org.tasksyncronizer.core.flowconfig.JsonSchemas;
import org.tasksyncronizer.core.flowconfig.SectionDescriptor;
import org.tasksyncronizer.core.flowconfig.SectionLevel;

import java.util.List;

/**
 * The part of a flow's configuration document this capability owns: whether the
 * platform re-creates a record under a new number (RST-1, D77, D152).
 *
 * <p><b>Off unless declared, and the flag is required inside the section.</b>
 * The fourth time the platform chooses this shape — {@code replayUpdateRevisions},
 * the transfer of deletions, a declared master — and for the reason all of them
 * share: what it does cannot be undone. A restore gives the record a new number
 * and no history, and a flow that says nothing must not start doing that on the
 * first tick after a release.
 *
 * <p><b>A section of its own, and deliberately neither a key of {@code master}
 * nor one of {@code deletions}.</b> The flag answers one question — "does the
 * platform re-create a record under a new number" — for two outcomes at once: the
 * restore a declared master decides (CR-5), which a flow meets without carrying
 * deletions at all ({@code sfera-tfs-monorepo} declares a master and no
 * transfer), and the resurrection of a record that came back under a tombstone
 * (RST-3), which has nothing to do with master.
 *
 * <p><b>One rule the schema cannot state</b> ({@link RestoreSectionCheck}): a
 * section in a document declaring neither a master nor a transfer of deletions
 * does nothing, and is refused where it was written (RST-1.3).
 */
public final class RestoreSections {

    /** The flow-level key this capability reserves. */
    public static final String RESTORE_KEY = "restore";

    /** The declaration, per flow (RST-1). */
    public static final SectionDescriptor RESTORE = SectionDescriptor.of(
            RESTORE_KEY,
            SectionLevel.FLOW,
            JsonSchemas.readResource("/restore/restore-schema.json"),
            RestoreSectionCheck::check);

    /** For a deployment registering this capability's configuration. */
    public static List<SectionDescriptor> descriptors() {
        return List.of(RESTORE);
    }

    private RestoreSections() {
    }
}
