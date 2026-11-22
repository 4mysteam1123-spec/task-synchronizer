package org.tasksyncronizer.core.attachments;

import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One row of the carrier: one reference, of one side, of one pair (LINK-28).
 *
 * <p>Not a correspondence between two references. «This content is on the
 * opposite side under that reference» is the answer to a comparison of hashes,
 * computed when it is needed, and not a fact anybody writes down — which is
 * also the only shape the intake can write, since a reference becomes known to
 * the tick that reads the record and its hash appears later, at the hands of
 * the attachment job.
 *
 * @param sha256       the content's hash, or {@code null} while nothing has
 *                     hashed it yet — which is exactly the mark the job selects
 *                     rows for hashing by (LINK-28.3)
 * @param closedAt     when the row was closed, or {@code null}. A closed row is
 *                     one whose outcome is <b>fixed</b>: today only "larger
 *                     than the declared limit", because the file will not get
 *                     smaller and a retry will not carry it (LINK-30.6).
 *                     Blocked is a different thing and is not written here at
 *                     all — it is read off an open incident (LINK-33)
 * @param observedSize the size the row was closed at, so that a limit an
 *                     operator raises brings it back into work with no new read
 *                     of the record and no action on the row
 */
public record StoredAttachmentRef(
        UUID id,
        UUID flowId,
        UUID pairId,
        SideLabel side,
        String externalId,
        String sha256,
        String fileName,
        String contentType,
        long sizeBytes,
        Instant firstSeenAt,
        Instant closedAt,
        String closedReason,
        Long observedSize) {

    public StoredAttachmentRef {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(flowId, "flowId");
        Objects.requireNonNull(pairId, "pairId");
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(externalId, "externalId");
    }

    /** Whether anything has hashed this reference's content yet. */
    public boolean hashed() {
        return sha256 != null;
    }

    /** Whether this row is closed — an outcome that no retry changes. */
    public boolean closed() {
        return closedAt != null;
    }
}
