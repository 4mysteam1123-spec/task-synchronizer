package org.tasksyncronizer.core.deletions;

import org.tasksyncronizer.core.connector.PageCursor;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * One reconciliation pass over one side of one selection, as it stands right
 * now (DEL-12).
 *
 * <p><b>It has an identity of its own, and that is the point.</b> The
 * enumeration it accumulates belongs to <em>this</em> pass rather than to the
 * (selection, side) it is about: left lying between passes, those identifiers
 * are an answer a reconciliation interval old, so a record deleted since would
 * read as alive through them and the diff would never find it — while the table
 * grew by a whole selection every interval.
 *
 * <p><b>Two flags rather than one, because there are two obligations.</b>
 * Enumerating a side and diffing what it returned are separated by however many
 * ticks the read budget takes to get through the side; and the pass is released
 * only once every (selection, side) of the flow has diffed, because cleaning up
 * a tombstone has to see that <em>neither</em> side serves the record (DEL-2.3).
 *
 * @param nextCursor          where the enumeration resumes, or empty at its
 *                            beginning — and equally at its end, which is why
 *                            it is never the thing that says the enumeration is
 *                            complete
 * @param scopeDescriptor     the RFC 8785 canonical form of the scope this pass
 *                            enumerated under; compared, never parsed (D98)
 * @param tombstonesAfter     the last served tombstone this pass has handled,
 *                            or empty before the first — a keyset cursor,
 *                            because a tombstone left a tombstone has nothing
 *                            else that takes it out of the next query (RST-3)
 */
public record ReconciliationPass(
        UUID id,
        UUID flowId,
        String selection,
        SideLabel side,
        String scope,
        String scopeDescriptor,
        Optional<PageCursor> nextCursor,
        boolean enumerationComplete,
        boolean diffDone,
        Optional<UUID> tombstonesAfter,
        Instant startedAt) {

    public ReconciliationPass {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(flowId, "flowId");
        Objects.requireNonNull(selection, "selection");
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(scopeDescriptor, "scopeDescriptor");
        Objects.requireNonNull(nextCursor, "nextCursor");
        Objects.requireNonNull(tombstonesAfter, "tombstonesAfter");
        Objects.requireNonNull(startedAt, "startedAt");
    }

    /**
     * Whether this pass was enumerated under the scope the flow declares now.
     *
     * <p>Compared and never parsed: a stored enumeration belongs to the
     * filtering that produced it, and carried into another one it is a listing
     * of records that were never in it (DEL-12.3).
     */
    public boolean wasEnumeratedUnder(String fingerprint) {
        return scopeDescriptor.equals(fingerprint);
    }

    /** Nothing more for this pass to do until the flow's round is over. */
    public boolean finished() {
        return enumerationComplete && diffDone;
    }
}
