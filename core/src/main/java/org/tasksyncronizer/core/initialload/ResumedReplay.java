package org.tasksyncronizer.core.initialload;

import org.tasksyncronizer.core.canon.CanonEntity;

import java.util.Objects;

/**
 * What one pass of a resumed replay did (D86): how many revisions it applied,
 * the canonical state they left the counterpart in, and whether the source's
 * history is now exhausted.
 *
 * <p>The state travels back for the same reason a first creation's does — the
 * pair's first snapshot is built from the last applied revision, never from the
 * record as it stands today (D87). Without it a pair whose creation was
 * interrupted would be finished with no snapshot at all, and would sit in
 * {@code PENDING} for ever: nothing reads a load's records twice, so no later
 * pass would come back to it.
 *
 * @param complete whether the counterpart is now at the source's latest
 *                 revision, and so whether the pair may resolve to
 *                 {@code SYNCED}
 */
public record ResumedReplay(int revisions, CanonEntity applied, boolean complete) {

    public ResumedReplay {
        Objects.requireNonNull(applied, "applied");
    }
}
