package org.tasksyncronizer.core.comments;

import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.time.Instant;
import java.util.UUID;

/**
 * One row of the carrier: a comment of one side of one pair (CMT-2).
 *
 * @param id            the platform's own key, which a copy names as its origin
 * @param externalId    what this side addresses the comment by, or {@code null}
 *                      while a reservation is open — the window between the
 *                      write going out and its identifier coming back (CMT-9)
 * @param originId      the row of the opposite side this comment was written
 *                      <b>from</b>, or {@code null} for one a person wrote on
 *                      this side. Only the second kind is ever carried, which
 *                      is why a copy does not travel back and why the
 *                      attribution header never has to be recognized (CMT-5)
 * @param sentDigest    the fingerprint of the text that went out, and only on a
 *                      reservation. Not the text: the carrier holds no content
 *                      (CMT-2), and this answers the one question the check
 *                      asks — «is the comment we sent among the ones this side
 *                      holds that we do not know»
 * @param unconfirmedAt when a reservation could not be settled and
 *                      {@code COMMENT_UNCONFIRMED} was raised for it (CMT-9)
 * @param closedReason  why this row stopped being work, or {@code null}
 */
public record StoredComment(
        UUID id,
        UUID flowId,
        UUID pairId,
        SideLabel side,
        String externalId,
        UUID originId,
        String sentDigest,
        Instant firstSeenAt,
        Instant unconfirmedAt,
        Instant closedAt,
        String closedReason) {

    /** Whether this row is a comment a person wrote on this side (CMT-2). */
    public boolean original() {
        return originId == null;
    }

    /** Whether the write this row reserved has an identifier yet (CMT-9). */
    public boolean reserved() {
        return externalId == null;
    }

    public boolean closed() {
        return closedAt != null;
    }
}
