package org.tasksyncronizer.core.pairinspection;

import org.tasksyncronizer.core.attachments.StoredAttachmentRef;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * One attachment of this pair, as the card shows it (INSP-15).
 *
 * <p><b>By side, never reduced to «this one corresponds to that one».</b> The
 * correspondence is computed by comparing hashes and is stored nowhere
 * (LINK-28), so a reduced view would be a second computation of what the
 * attachment job computes — and the first one to diverge from it, silently.
 *
 * <p>The three states are kept apart because they send an operator to three
 * different places, and shown alike they send them to wait for something that
 * will not happen:
 *
 * <ul>
 *   <li>{@code WAITING} — it will travel by itself;</li>
 *   <li>{@code HELD_BY_AN_INCIDENT} — it will not, until the incident is
 *       decided (LINK-33);</li>
 *   <li>{@code CLOSED_BY_THE_LIMIT} — it will not, until the <em>deployment's
 *       limit</em> is raised above its observed size, and no operator decision
 *       fixes that (LINK-30.6).</li>
 * </ul>
 *
 * <p>A view, never an action (INSP-13): nothing here carries, withdraws or
 * re-hashes an attachment.
 *
 * <p><b>No derived accessor.</b> «Has this been hashed yet» is {@code sha256 ==
 * null} and the shell reads it that way: a derived method of a record reaches
 * the browser as {@code undefined} unless it is marked for serialization, so
 * the screen would branch on it into its last arm and print the opposite of
 * what was computed — with the build green and the service answering 200.
 */
public record CardAttachment(
        SideLabel side,
        String externalId,
        String fileName,
        String contentType,
        long sizeBytes,
        String sha256,
        State state,
        String closedReason,
        Long observedSize) {

    /** Why this attachment is where it is. */
    public enum State {

        /** Not identified yet, or identified and owed to the other side. */
        WAITING,

        /** Its pair carries an open, undecided incident of the transfer's own causes. */
        HELD_BY_AN_INCIDENT,

        /** Its row is closed: larger than the deployment's limit (LINK-30.6). */
        CLOSED_BY_THE_LIMIT
    }

    /**
     * The carrier's rows as the card shows them.
     *
     * @param heldPairs pairs this flow holds back over an open, undecided
     *                  incident of the transfer's own causes — read once with
     *                  the rest of the card, because a second query about the
     *                  same pair disagrees with the first exactly when a tick
     *                  runs between them (INSP-5)
     */
    public static List<CardAttachment> of(List<StoredAttachmentRef> rows, Set<UUID> heldPairs) {
        return rows.stream().map(row -> new CardAttachment(
                row.side(),
                row.externalId(),
                row.fileName(),
                row.contentType(),
                row.sizeBytes(),
                row.sha256(),
                stateOf(row, heldPairs),
                row.closedReason(),
                row.observedSize())).toList();
    }

    private static State stateOf(StoredAttachmentRef row, Set<UUID> heldPairs) {
        if (row.closed()) {
            // One closure reason exists (LINK-30.6) and the row carries it, so
            // the card shows the reason rather than deriving a second name for
            // it: a state that stopped matching the stored reason would be a
            // screen telling an operator the wrong place to go.
            return State.CLOSED_BY_THE_LIMIT;
        }
        return heldPairs.contains(row.pairId()) ? State.HELD_BY_AN_INCIDENT : State.WAITING;
    }
}
