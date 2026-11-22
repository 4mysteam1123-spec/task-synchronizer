package org.tasksyncronizer.core.attachments;

import org.jooq.DSLContext;
import org.jooq.Record;
import org.jooq.impl.DSL;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.pair.PairState;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import static org.tasksyncronizer.core.jooq.tables.AttachmentRef.ATTACHMENT_REF;
import static org.tasksyncronizer.core.jooq.tables.EntityPair.ENTITY_PAIR;

/**
 * The carrier of attachment references (LINK-28), written through the caller's
 * {@link DSLContext} — the connection holding the flow's advisory lock (D34).
 *
 * <p><b>A journal, not a mirror.</b> A row means «this content <em>was</em> on
 * this side», so the intake inserts and never deletes. Bringing a side's rows
 * into line with what was just read would give resurrection: a person detaches
 * a file on side A, the row disappears, the anti-join sees «present on B,
 * absent on A» and carries the file <em>back</em> to A — on every tick, however
 * many times they remove it. That is precisely the transfer LINK-19 forbids,
 * reached through the intake, and no other test would catch it (LINK-28.5).
 *
 * <p>There are exactly two ways a row leaves: with its pair (the foreign key
 * cascades, so cleaning up a tombstone takes the rows with it) and by
 * withdrawal before it was ever hashed — the attachment detached between the
 * intake and the hashing, which answers the download exactly as a dangling
 * reference does and is told from it by one addressed read (LINK-30.5).
 */
public final class AttachmentRefRepository {

    /**
     * Records a reference of one side, leaving an existing row exactly as it is
     * (LINK-32).
     *
     * <p>Leaving it alone is the point: the row may already carry a hash that
     * cost a download to compute, and the reference is immutable in both
     * systems — a sferaTasks {@code storageId} and a TFS attachment GUID name
     * one uploaded blob for ever.
     */
    public void record(
            DSLContext dsl, UUID flowId, UUID pairId, SideLabel side,
            AttachmentReference reference, Instant at) {

        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(reference, "reference");
        dsl.insertInto(ATTACHMENT_REF)
                .set(ATTACHMENT_REF.ID, UUID.randomUUID())
                .set(ATTACHMENT_REF.FLOW_ID, flowId)
                .set(ATTACHMENT_REF.PAIR_ID, pairId)
                .set(ATTACHMENT_REF.SIDE, side.name())
                .set(ATTACHMENT_REF.EXTERNAL_ID, reference.externalId())
                .set(ATTACHMENT_REF.FILE_NAME, reference.fileName())
                .set(ATTACHMENT_REF.CONTENT_TYPE, reference.contentType())
                .set(ATTACHMENT_REF.SIZE_BYTES, reference.sizeBytes())
                .set(ATTACHMENT_REF.FIRST_SEEN_AT, at.atOffset(ZoneOffset.UTC))
                .onConflict(ATTACHMENT_REF.PAIR_ID, ATTACHMENT_REF.SIDE, ATTACHMENT_REF.EXTERNAL_ID)
                .doNothing()
                .execute();
    }

    /**
     * Records the reference an upload just produced <b>with its hash</b>, in one
     * statement.
     *
     * <p>Separate from {@link #record}, which is the intake's and deliberately
     * leaves an existing row alone. Here the content is known — this node has
     * just read every byte of it — and the row is brand new by construction:
     * both systems issue a fresh identifier per upload (D17). The two writes are
     * one statement because the alternative is what it replaces: insert, then
     * read the pair's rows back to find the id of the one just inserted, then
     * update it — a second full read of the carrier per upload, under the flow's
     * advisory lock, which is the one resource this job kind exists to spare
     * (ORCH-3, D16).
     */
    public void recordCarried(
            DSLContext dsl, UUID flowId, UUID pairId, SideLabel side,
            AttachmentReference reference, String sha256, Instant at) {

        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(reference, "reference");
        Objects.requireNonNull(sha256, "sha256");
        dsl.insertInto(ATTACHMENT_REF)
                .set(ATTACHMENT_REF.ID, UUID.randomUUID())
                .set(ATTACHMENT_REF.FLOW_ID, flowId)
                .set(ATTACHMENT_REF.PAIR_ID, pairId)
                .set(ATTACHMENT_REF.SIDE, side.name())
                .set(ATTACHMENT_REF.EXTERNAL_ID, reference.externalId())
                .set(ATTACHMENT_REF.FILE_NAME, reference.fileName())
                .set(ATTACHMENT_REF.CONTENT_TYPE, reference.contentType())
                .set(ATTACHMENT_REF.SIZE_BYTES, reference.sizeBytes())
                .set(ATTACHMENT_REF.SHA256, sha256)
                .set(ATTACHMENT_REF.FIRST_SEEN_AT, at.atOffset(ZoneOffset.UTC))
                // The one way this conflicts is a tick that uploaded, recorded
                // and was interrupted before its own read of the receiving side
                // — and then the hash is the same hash.
                .onConflict(ATTACHMENT_REF.PAIR_ID, ATTACHMENT_REF.SIDE, ATTACHMENT_REF.EXTERNAL_ID)
                .doUpdate()
                .set(ATTACHMENT_REF.SHA256, sha256)
                .set(ATTACHMENT_REF.SIZE_BYTES, reference.sizeBytes())
                .execute();
    }

    /** Records the hash a transfer computed — once per reference, for ever (LINK-10). */
    public void hashed(DSLContext dsl, UUID id, String sha256, long sizeBytes) {
        Objects.requireNonNull(dsl, "dsl");
        dsl.update(ATTACHMENT_REF)
                .set(ATTACHMENT_REF.SHA256, sha256)
                .set(ATTACHMENT_REF.SIZE_BYTES, sizeBytes)
                .where(ATTACHMENT_REF.ID.eq(id))
                .execute();
    }

    /**
     * Closes one row on an outcome that no retry changes, with the size it was
     * closed at (LINK-30.6).
     *
     * <p>The observed size is what makes the closure reversible by its own
     * parameter: the intake creates no rows afresh, so without it a limit an
     * operator raised would carry nothing and they would not find out why.
     */
    public void close(DSLContext dsl, UUID id, String reason, long observedSize, Instant at) {
        Objects.requireNonNull(dsl, "dsl");
        dsl.update(ATTACHMENT_REF)
                .set(ATTACHMENT_REF.CLOSED_AT, at.atOffset(ZoneOffset.UTC))
                .set(ATTACHMENT_REF.CLOSED_REASON, reason)
                .set(ATTACHMENT_REF.OBSERVED_SIZE, observedSize)
                .where(ATTACHMENT_REF.ID.eq(id))
                .execute();
    }

    /**
     * Reopens every row closed by a limit that the current one now admits
     * (LINK-30.6) — no operator action on the row, and no fresh read of the
     * record.
     *
     * @param limitBytes the deployment's current limit, or {@code -1} for none,
     *                   which admits everything
     * @return how many rows came back into work
     */
    public int reopenWithinLimit(DSLContext dsl, UUID flowId, long limitBytes) {
        Objects.requireNonNull(dsl, "dsl");
        org.jooq.Condition closedByTheLimit = ATTACHMENT_REF.FLOW_ID.eq(flowId)
                .and(ATTACHMENT_REF.CLOSED_REASON.eq(AttachmentClosure.TOO_LARGE));
        return dsl.update(ATTACHMENT_REF)
                .setNull(ATTACHMENT_REF.CLOSED_AT)
                .setNull(ATTACHMENT_REF.CLOSED_REASON)
                .setNull(ATTACHMENT_REF.OBSERVED_SIZE)
                .where(limitBytes < 0
                        ? closedByTheLimit
                        : closedByTheLimit.and(ATTACHMENT_REF.OBSERVED_SIZE.le(limitBytes)))
                .execute();
    }

    /**
     * Withdraws a reference nothing has hashed yet — the attachment was
     * detached between the intake and the hashing (LINK-30.5).
     *
     * <p>Guarded on the hash rather than trusted to the caller: a row that has
     * been hashed is evidence the content <em>was</em> there, and withdrawing
     * it would let the anti-join carry the file back to the side somebody
     * removed it from.
     */
    public int withdrawUnhashed(DSLContext dsl, UUID id) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.deleteFrom(ATTACHMENT_REF)
                .where(ATTACHMENT_REF.ID.eq(id))
                .and(ATTACHMENT_REF.SHA256.isNull())
                .execute();
    }

    /** One row by its id, as it stands now — the re-read the second lock grab owes (ORCH-3.6). */
    public java.util.Optional<StoredAttachmentRef> find(DSLContext dsl, UUID id) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.select(ATTACHMENT_REF.fields())
                .from(ATTACHMENT_REF)
                .where(ATTACHMENT_REF.ID.eq(id))
                .fetchOptional()
                .map(AttachmentRefRepository::asStored);
    }

    /** Every reference of one pair, both sides, oldest first — the pair card's read (INSP-15). */
    public List<StoredAttachmentRef> ofPair(DSLContext dsl, UUID pairId) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.select(ATTACHMENT_REF.fields())
                .from(ATTACHMENT_REF)
                .where(ATTACHMENT_REF.PAIR_ID.eq(pairId))
                .orderBy(ATTACHMENT_REF.SIDE, ATTACHMENT_REF.FIRST_SEEN_AT, ATTACHMENT_REF.ID)
                .fetch()
                .map(AttachmentRefRepository::asStored);
    }

    /**
     * References of this flow whose content nothing has hashed yet — one query
     * per flow, never a walk over its pairs (LINK-28.4).
     *
     * <p>A pair is in the answer only if it <b>names both sides</b>: the
     * selection is by the presence of a counterpart and not by the pair's state
     * (there are seven of those, and a list of the admissible ones would
     * diverge from D12 the first time it is extended). {@code PENDING} with no
     * counterpart and {@code SKIPPED} fall out by themselves — there is nowhere
     * to upload to — while {@code ERROR} and {@code NEEDS_ATTENTION} do get
     * their attachments, because something else parked them, which is exactly
     * the line APL-10 already drew for {@code DEFERRED}.
     *
     * <p>A tombstone is cut out separately and explicitly: it is the one state
     * where both identifiers are present and one side no longer serves the
     * record, so a selection by identifiers would not catch it and every tick
     * would meet a refusal until the cleanup (LINK-9.5).
     */
    public List<StoredAttachmentRef> awaitingHash(DSLContext dsl, UUID flowId, int limit) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.select(ATTACHMENT_REF.fields())
                .from(ATTACHMENT_REF)
                .join(ENTITY_PAIR).on(ENTITY_PAIR.ID.eq(ATTACHMENT_REF.PAIR_ID))
                .where(ATTACHMENT_REF.FLOW_ID.eq(flowId))
                .and(ATTACHMENT_REF.SHA256.isNull())
                .and(ATTACHMENT_REF.CLOSED_AT.isNull())
                .and(pairNamesBothSidesAndIsNoTombstone())
                .orderBy(ATTACHMENT_REF.PAIR_ID, ATTACHMENT_REF.FIRST_SEEN_AT, ATTACHMENT_REF.ID)
                .limit(limit)
                .fetch()
                .map(AttachmentRefRepository::asStored);
    }

    /**
     * References of this flow whose content is on one side of a pair and on no
     * other — the anti-join that <b>is</b> the correspondence (LINK-28).
     *
     * <p>One query per flow. Walking pairs instead is the pairwise shape LINK-7
     * forbids resumption and expiry, for the same reason.
     *
     * <p><b>Only out of a side whose direction is open</b> (LINK-19, D139): the
     * flow writes to the other side, and polls this one. A row of any other
     * selection and side stays in the carrier untransferred — a journal, not a
     * queue that expires (LINK-28) — and is selected again the tick the
     * direction opens. Filtered here and not skipped by the caller: rows are
     * ordered by pair, so skipped rows would be the head of every tick's answer
     * and take the budget of the rows behind them for good.
     *
     * @param carryingFrom per side, the selections whose direction out of that
     *                     side is open — the platform's one predicate, computed
     *                     by the caller once per tick
     */
    public List<StoredAttachmentRef> awaitingTransfer(
            DSLContext dsl, UUID flowId, int limit, Map<SideLabel, Set<String>> carryingFrom) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(carryingFrom, "carryingFrom");
        var counterpart = ATTACHMENT_REF.as("counterpart");
        org.jooq.Condition open = DSL.falseCondition();
        for (SideLabel side : SideLabel.values()) {
            Set<String> selections = carryingFrom.getOrDefault(side, Set.of());
            if (!selections.isEmpty()) {
                open = open.or(ATTACHMENT_REF.SIDE.eq(side.name()).and(ENTITY_PAIR.SELECTION.in(selections)));
            }
        }
        return dsl.select(ATTACHMENT_REF.fields())
                .from(ATTACHMENT_REF)
                .join(ENTITY_PAIR).on(ENTITY_PAIR.ID.eq(ATTACHMENT_REF.PAIR_ID))
                .where(ATTACHMENT_REF.FLOW_ID.eq(flowId))
                .and(open)
                .and(ATTACHMENT_REF.SHA256.isNotNull())
                .and(ATTACHMENT_REF.CLOSED_AT.isNull())
                .and(pairNamesBothSidesAndIsNoTombstone())
                .andNotExists(DSL.selectOne()
                        .from(counterpart)
                        .where(counterpart.PAIR_ID.eq(ATTACHMENT_REF.PAIR_ID))
                        .and(counterpart.SIDE.ne(ATTACHMENT_REF.SIDE))
                        .and(counterpart.SHA256.eq(ATTACHMENT_REF.SHA256)))
                // Deliberately by content and not by row: one side may legitimately
                // hold two references to the same bytes — sferaTasks issues a fresh
                // storageId per upload — and both would otherwise be carried, giving
                // the counterpart two copies of one file (LINK-28.2).
                .orderBy(ATTACHMENT_REF.PAIR_ID, ATTACHMENT_REF.SHA256,
                        ATTACHMENT_REF.FIRST_SEEN_AT, ATTACHMENT_REF.ID)
                .limit(limit)
                .fetch()
                .map(AttachmentRefRepository::asStored);
    }

    private static org.jooq.Condition pairNamesBothSidesAndIsNoTombstone() {
        return ENTITY_PAIR.EXTERNAL_ID_A.isNotNull()
                .and(ENTITY_PAIR.EXTERNAL_ID_B.isNotNull())
                .and(ENTITY_PAIR.STATE.ne(PairState.DELETED.name()));
    }

    private static StoredAttachmentRef asStored(Record row) {
        return new StoredAttachmentRef(
                row.get(ATTACHMENT_REF.ID),
                row.get(ATTACHMENT_REF.FLOW_ID),
                row.get(ATTACHMENT_REF.PAIR_ID),
                SideLabel.valueOf(row.get(ATTACHMENT_REF.SIDE)),
                row.get(ATTACHMENT_REF.EXTERNAL_ID),
                row.get(ATTACHMENT_REF.SHA256),
                row.get(ATTACHMENT_REF.FILE_NAME),
                row.get(ATTACHMENT_REF.CONTENT_TYPE),
                row.get(ATTACHMENT_REF.SIZE_BYTES),
                at(row.get(ATTACHMENT_REF.FIRST_SEEN_AT)),
                at(row.get(ATTACHMENT_REF.CLOSED_AT)),
                row.get(ATTACHMENT_REF.CLOSED_REASON),
                row.get(ATTACHMENT_REF.OBSERVED_SIZE));
    }

    private static Instant at(OffsetDateTime value) {
        return value == null ? null : value.toInstant();
    }
}
