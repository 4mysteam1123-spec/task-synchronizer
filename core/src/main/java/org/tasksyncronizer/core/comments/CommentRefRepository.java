package org.tasksyncronizer.core.comments;

import org.jooq.DSLContext;
import org.jooq.Record;
import org.jooq.impl.DSL;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.tasksyncronizer.core.jooq.tables.CommentRef.COMMENT_REF;

/**
 * The carrier of comment identity (CMT-2), written through the caller's
 * {@link DSLContext} — the connection holding the flow's advisory lock (D34).
 *
 * <p><b>The correspondence is stored, not computed.</b> The attachment carrier
 * answers «does the other side hold this content» with an anti-join over
 * SHA-256 hashes, because identity <em>is</em> the content there (D17). A
 * comment has no such fact: the same text written twice is two comments in
 * both systems here, measured, and two people legitimately write «+1» — so a
 * hash would make one of them disappear. What is stored instead is
 * {@code origin_id}: the row of the opposite side a copy was written from.
 *
 * <p><b>A journal, not a mirror</b>, exactly as the attachment carrier is: a
 * comment missing from what was just read means somebody deleted it, and a
 * deletion does not travel (CMT-3). Deleting the row instead would have the
 * next read take the comment in as new and carry it again — for ever, on every
 * tick. There are two ways a row leaves: with its pair (the foreign key
 * cascades) and by a reservation being dropped (CMT-9.3).
 */
public final class CommentRefRepository {

    /**
     * Takes in a comment read on one side, leaving an existing row exactly as
     * it is (CMT-8).
     *
     * @return the row's own key — the one a copy names as its origin
     */
    public UUID record(
            DSLContext dsl, UUID flowId, UUID pairId, SideLabel side, String externalId, Instant at) {

        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(externalId, "externalId");
        UUID id = UUID.randomUUID();
        dsl.insertInto(COMMENT_REF)
                .set(COMMENT_REF.ID, id)
                .set(COMMENT_REF.FLOW_ID, flowId)
                .set(COMMENT_REF.PAIR_ID, pairId)
                .set(COMMENT_REF.SIDE, side.name())
                .set(COMMENT_REF.EXTERNAL_ID, externalId)
                .set(COMMENT_REF.FIRST_SEEN_AT, at.atOffset(ZoneOffset.UTC))
                // The conflict target is the PARTIAL index of CMT-2, so its
                // predicate is repeated here: Postgres infers an index only
                // from a target whose own predicate implies the index's, and a
                // bare column list would name no index at all — every second
                // read of the same comment would then fail the tick.
                .onConflict(COMMENT_REF.PAIR_ID, COMMENT_REF.SIDE, COMMENT_REF.EXTERNAL_ID)
                .where(COMMENT_REF.EXTERNAL_ID.isNotNull())
                .doNothing()
                .execute();
        // The row may have been there already, in which case the insert did
        // nothing and the key above names nothing. Read back rather than
        // assumed: a caller linking a copy to the id it was handed would
        // otherwise point it at a row that does not exist.
        return find(dsl, pairId, side, externalId).map(StoredComment::id).orElse(id);
    }

    /**
     * Opens the window CMT-9 is drawn around: the copy's row is written
     * <b>before</b> {@code addComment}, with no identifier.
     *
     * <p>The order is the one {@code initial-load} writes a pair in, and for
     * the same reason: only this way round is crash-safe. Writing the row after
     * the call would leave, for an instant, a comment in somebody's system that
     * no row names — and the next tick, seeing an unknown comment, would carry
     * the original again.
     *
     * @param sentDigest the fingerprint of the text that is about to go out,
     *                   which is what the check on a later tick compares
     *                   against (CMT-9)
     */
    public UUID reserve(
            DSLContext dsl, UUID flowId, UUID pairId, SideLabel side, UUID originId,
            String sentDigest, Instant at) {

        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(originId, "originId");
        UUID id = UUID.randomUUID();
        dsl.insertInto(COMMENT_REF)
                .set(COMMENT_REF.ID, id)
                .set(COMMENT_REF.FLOW_ID, flowId)
                .set(COMMENT_REF.PAIR_ID, pairId)
                .set(COMMENT_REF.SIDE, side.name())
                .set(COMMENT_REF.ORIGIN_ID, originId)
                .set(COMMENT_REF.SENT_DIGEST, sentDigest)
                .set(COMMENT_REF.FIRST_SEEN_AT, at.atOffset(ZoneOffset.UTC))
                .execute();
        return id;
    }

    /** Writes the identifier the write returned, the moment it returned (CMT-9). */
    public void confirm(DSLContext dsl, UUID id, String externalId) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(externalId, "externalId");
        dsl.update(COMMENT_REF)
                .set(COMMENT_REF.EXTERNAL_ID, externalId)
                // Spent: what it answered is now known, and a fingerprint of
                // somebody's text is not kept a moment longer than the question
                // it exists for.
                .setNull(COMMENT_REF.SENT_DIGEST)
                .setNull(COMMENT_REF.UNCONFIRMED_AT)
                .where(COMMENT_REF.ID.eq(id))
                .execute();
    }

    /**
     * Drops a reservation — the write never went out, or the operator's repeat
     * found nothing and is their statement that the copy is not there (CMT-9.3).
     *
     * <p>Deletion and not a closure, and the difference is the point: the
     * original has to become work again, and a closed copy would leave it
     * claimed for ever.
     */
    public void dropReservation(DSLContext dsl, UUID id) {
        Objects.requireNonNull(dsl, "dsl");
        dsl.deleteFrom(COMMENT_REF)
                .where(COMMENT_REF.ID.eq(id))
                .and(COMMENT_REF.EXTERNAL_ID.isNull())
                .execute();
    }

    /** Records that the check could not settle this reservation (CMT-9.2). */
    public void markUnconfirmed(DSLContext dsl, UUID id, Instant at) {
        Objects.requireNonNull(dsl, "dsl");
        dsl.update(COMMENT_REF)
                .set(COMMENT_REF.UNCONFIRMED_AT, at.atOffset(ZoneOffset.UTC))
                .where(COMMENT_REF.ID.eq(id))
                .execute();
    }

    /** Closes a row on an outcome nothing changes (CMT-8.3). */
    public void close(DSLContext dsl, UUID id, String reason, Instant at) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(reason, "reason");
        dsl.update(COMMENT_REF)
                .set(COMMENT_REF.CLOSED_AT, at.atOffset(ZoneOffset.UTC))
                .set(COMMENT_REF.CLOSED_REASON, reason)
                .where(COMMENT_REF.ID.eq(id))
                .execute();
    }

    /** Every row of one pair, both sides, oldest first. */
    public List<StoredComment> ofPair(DSLContext dsl, UUID pairId) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.select(COMMENT_REF.fields())
                .from(COMMENT_REF)
                .where(COMMENT_REF.PAIR_ID.eq(pairId))
                .orderBy(COMMENT_REF.SIDE, COMMENT_REF.FIRST_SEEN_AT, COMMENT_REF.ID)
                .fetch()
                .map(CommentRefRepository::asStored);
    }

    /**
     * The identifiers this side's rows already name — what a read is compared
     * against to find what is new (CMT-8).
     *
     * <p>One side's, where reading the whole pair and filtering would fetch the
     * other side's rows on every look only to discard them.
     */
    public Set<String> externalIdsOn(DSLContext dsl, UUID pairId, SideLabel side) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(side, "side");
        return Set.copyOf(dsl.select(COMMENT_REF.EXTERNAL_ID)
                .from(COMMENT_REF)
                .where(COMMENT_REF.PAIR_ID.eq(pairId))
                .and(COMMENT_REF.SIDE.eq(side.name()))
                .and(COMMENT_REF.EXTERNAL_ID.isNotNull())
                .fetch(COMMENT_REF.EXTERNAL_ID));
    }

    /**
     * The originals of one pair-side that have no copy on the other — what the
     * transfer works on (CMT-2).
     *
     * <p>A reservation counts as a copy: it already claims the original, and a
     * second write would be the duplicate the reservation exists to prevent.
     * Oldest first, because a pair-side's originals are written in
     * {@code createdAt} order (CMT-8).
     */
    public List<StoredComment> untransferred(DSLContext dsl, UUID pairId, SideLabel side) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(side, "side");
        var copy = COMMENT_REF.as("copy");
        return dsl.select(COMMENT_REF.fields())
                .from(COMMENT_REF)
                .where(COMMENT_REF.PAIR_ID.eq(pairId))
                .and(COMMENT_REF.SIDE.eq(side.name()))
                .and(COMMENT_REF.ORIGIN_ID.isNull())
                .and(COMMENT_REF.CLOSED_AT.isNull())
                .andNotExists(DSL.selectOne()
                        .from(copy)
                        .where(copy.ORIGIN_ID.eq(COMMENT_REF.ID)))
                .orderBy(COMMENT_REF.FIRST_SEEN_AT, COMMENT_REF.ID)
                .fetch()
                .map(CommentRefRepository::asStored);
    }

    /**
     * The reservations standing on one pair-side — settled before anything is
     * carried <b>from</b> it (CMT-9).
     */
    public List<StoredComment> reservationsOn(DSLContext dsl, UUID pairId, SideLabel side) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(side, "side");
        return dsl.select(COMMENT_REF.fields())
                .from(COMMENT_REF)
                .where(COMMENT_REF.PAIR_ID.eq(pairId))
                .and(COMMENT_REF.SIDE.eq(side.name()))
                .and(COMMENT_REF.EXTERNAL_ID.isNull())
                .orderBy(COMMENT_REF.FIRST_SEEN_AT, COMMENT_REF.ID)
                .fetch()
                .map(CommentRefRepository::asStored);
    }

    /** One row by its address on a side, as it stands now. */
    public Optional<StoredComment> find(
            DSLContext dsl, UUID pairId, SideLabel side, String externalId) {

        Objects.requireNonNull(dsl, "dsl");
        return dsl.select(COMMENT_REF.fields())
                .from(COMMENT_REF)
                .where(COMMENT_REF.PAIR_ID.eq(pairId))
                .and(COMMENT_REF.SIDE.eq(side.name()))
                .and(COMMENT_REF.EXTERNAL_ID.eq(externalId))
                .fetchOptional()
                .map(CommentRefRepository::asStored);
    }

    /** One row by its own key. */
    public Optional<StoredComment> find(DSLContext dsl, UUID id) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.select(COMMENT_REF.fields())
                .from(COMMENT_REF)
                .where(COMMENT_REF.ID.eq(id))
                .fetchOptional()
                .map(CommentRefRepository::asStored);
    }

    private static StoredComment asStored(Record row) {
        return new StoredComment(
                row.get(COMMENT_REF.ID),
                row.get(COMMENT_REF.FLOW_ID),
                row.get(COMMENT_REF.PAIR_ID),
                SideLabel.valueOf(row.get(COMMENT_REF.SIDE)),
                row.get(COMMENT_REF.EXTERNAL_ID),
                row.get(COMMENT_REF.ORIGIN_ID),
                row.get(COMMENT_REF.SENT_DIGEST),
                at(row.get(COMMENT_REF.FIRST_SEEN_AT)),
                at(row.get(COMMENT_REF.UNCONFIRMED_AT)),
                at(row.get(COMMENT_REF.CLOSED_AT)),
                row.get(COMMENT_REF.CLOSED_REASON));
    }

    private static Instant at(OffsetDateTime value) {
        return value == null ? null : value.toInstant();
    }
}
