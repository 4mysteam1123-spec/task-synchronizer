package org.tasksyncronizer.core.dryrun;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * What one revision would change on the counterpart (DRY-8).
 *
 * <p>The patch between this revision and the one before it, not the state at
 * it: a replay applies each revision as an update of its own, in the order the
 * history returned them (D84), and accumulated states would show a different
 * thing entirely.
 *
 * @param empty         whether this revision changes nothing the mapping
 *                      carries. Reported rather than skipped: empty patches all
 *                      the way through are the signature of a source that
 *                      answers the current state for every version asked for,
 *                      and a replay built on one reports a completed migration
 *                      having moved nothing
 * @param batchBoundary whether a replay batch would stop after applying this
 *                      one, yielding the flow's advisory lock (D34)
 */
public record RevisionPatchReport(
        String revision,
        Instant changedAt,
        List<FieldReport> fields,
        boolean empty,
        boolean batchBoundary) {

    public RevisionPatchReport {
        Objects.requireNonNull(revision, "revision");
        Objects.requireNonNull(changedAt, "changedAt");
        fields = List.copyOf(Objects.requireNonNull(fields, "fields"));
    }
}
