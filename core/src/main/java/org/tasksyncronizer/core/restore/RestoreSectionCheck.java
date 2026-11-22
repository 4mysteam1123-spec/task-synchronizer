package org.tasksyncronizer.core.restore;

import com.fasterxml.jackson.databind.JsonNode;
import org.tasksyncronizer.core.conflictresolution.MasterSettings;
import org.tasksyncronizer.core.deletions.DeletionsSettings;
import org.tasksyncronizer.core.flowconfig.ConfigViolation;
import org.tasksyncronizer.core.flowconfig.ValidatedFlow;

import java.util.List;

/**
 * The one rule about {@code restore} its schema cannot state (RST-1.3): a
 * section with nothing to do is refused where it was written.
 *
 * <p>A restore arises in exactly two ways — a declared master decides one
 * (CR-5), or a record comes back under a tombstone, which only a flow carrying
 * deletions ever makes (RST-3). A document declaring neither gives the section no
 * outcome to govern, and accepted, it would read to its author as a flow that
 * restores.
 *
 * <p><b>A check at save time, and not a line in the log at tick time</b>, unlike
 * the inert {@code replayUpdateRevisions}: whether that flag can do anything
 * depends on what the deployed connector declares, which is a fact of the nodes;
 * whether this section can is a fact of the document alone.
 *
 * <p>Asked by meaning rather than by the presence of a key: a transfer of
 * deletions declared {@code false} makes no tombstone either.
 */
final class RestoreSectionCheck {

    private RestoreSectionCheck() {
    }

    static List<ConfigViolation> check(
            JsonNode section, String path, JsonNode document, ValidatedFlow flow) {

        if (MasterSettings.from(document).isPresent()
                || DeletionsSettings.from(document).transferDeletions()) {
            return List.of();
        }
        return List.of(ConfigViolation.section(RestoreSections.RESTORE_KEY, path,
                "This flow declares restore, and a restore can arise here in no way: the document"
                        + " declares no master, so no divergence ever decides to restore a record"
                        + " (CR-5), and no transfer of deletions, so no pair ever becomes a tombstone a"
                        + " record could come back under (RST-3). Declare the section beside 'master'"
                        + " or 'deletions', or remove it (RST-1.3)."));
    }
}
