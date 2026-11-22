package org.tasksyncronizer.core.comments;

import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.pair.PairState;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import static org.tasksyncronizer.core.jooq.tables.CommentRef.COMMENT_REF;
import static org.tasksyncronizer.core.jooq.tables.CommentScan.COMMENT_SCAN;
import static org.tasksyncronizer.core.jooq.tables.EntityPair.ENTITY_PAIR;

/**
 * Which pair-sides the comment job looks at, and what it has already looked at
 * (CMT-7, CMT-8).
 *
 * <p><b>One query per flow, never a walk over its pairs</b> — the shape LINK-7
 * requires of the attachment job, for the same reason: a pairwise loop is a
 * statement per pair under the flow's advisory lock.
 *
 * <p><b>A row's absence is a state, and the most important one.</b> A pair-side
 * with no row has never been looked at, and is therefore always work: that is
 * how turning the transfer on over existing pairs carries their history, and
 * how a counterpart the backfill created and nobody has edited since gets the
 * original's comments at all. It is also why the poll tick does not have to
 * mark anything for a pair the backfill has just created (CMT-7).
 */
public final class CommentScanRepository {

    /**
     * Records that a tick delivered this record and its side may have comments
     * (CMT-7) — by the pair's own address, not by a pair already in hand.
     *
     * <p>Written by the poll tick under the lock it already holds, for the side
     * it read and no other: a conclusion about the opposite side drawn from this
     * reading is a conclusion about a system nobody asked.
     */
    public void mark(DSLContext dsl, UUID flowId, UUID pairId, SideLabel side, Instant at) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(side, "side");
        dsl.insertInto(COMMENT_SCAN)
                .set(COMMENT_SCAN.FLOW_ID, flowId)
                .set(COMMENT_SCAN.PAIR_ID, pairId)
                .set(COMMENT_SCAN.SIDE, side.name())
                .set(COMMENT_SCAN.MARKED_AT, at.atOffset(ZoneOffset.UTC))
                .onConflict(COMMENT_SCAN.PAIR_ID, COMMENT_SCAN.SIDE)
                .doUpdate()
                .set(COMMENT_SCAN.MARKED_AT, at.atOffset(ZoneOffset.UTC))
                .execute();
    }

    /**
     * What a poll tick's delivery of one record says to this job (CMT-7,
     * CMT-8.6), in one statement and with no pair looked up first.
     *
     * <p><b>Whatever the record says about its comments, it is there</b> — so
     * «there is no such record» ends for its pair-side on every delivery.
     * Lifted only by a mark, as it first was, the signal outlived a record whose
     * answer was a positive {@code NONE}: a work item with {@code CommentCount}
     * zero writes no mark, so a record that had answered one 404 kept its pair
     * out of the transfer until somebody commented on it directly.
     *
     * <p>A mark is written only when {@code mayHaveComments}. Every pair of the
     * flow naming the record on {@code side} gets it, whatever its state: which
     * pairs are carried is the job's question, answered by its own selection
     * (CMT-8), and a pair that a divergence holds today is one whose comments
     * are owed the moment somebody settles it.
     */
    public void delivered(
            DSLContext dsl, UUID flowId, String selection, SideLabel side, String externalId,
            boolean mayHaveComments, Instant at) {

        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(externalId, "externalId");
        var idOnSide = side == SideLabel.A ? ENTITY_PAIR.EXTERNAL_ID_A : ENTITY_PAIR.EXTERNAL_ID_B;
        org.jooq.Condition theRecord = ENTITY_PAIR.FLOW_ID.eq(flowId)
                .and(ENTITY_PAIR.SELECTION.eq(selection))
                .and(idOnSide.eq(externalId));
        if (!mayHaveComments) {
            dsl.update(COMMENT_SCAN)
                    .setNull(COMMENT_SCAN.TARGET_MISSING_AT)
                    .where(COMMENT_SCAN.SIDE.eq(side.name()))
                    .and(COMMENT_SCAN.TARGET_MISSING_AT.isNotNull())
                    .and(COMMENT_SCAN.PAIR_ID.in(DSL.select(ENTITY_PAIR.ID).from(ENTITY_PAIR).where(theRecord)))
                    .execute();
            return;
        }
        var markedAt = DSL.val(at.atOffset(ZoneOffset.UTC));
        dsl.insertInto(COMMENT_SCAN,
                        COMMENT_SCAN.FLOW_ID, COMMENT_SCAN.PAIR_ID, COMMENT_SCAN.SIDE, COMMENT_SCAN.MARKED_AT)
                .select(DSL.select(ENTITY_PAIR.FLOW_ID, ENTITY_PAIR.ID, DSL.val(side.name()), markedAt)
                        .from(ENTITY_PAIR)
                        .where(theRecord))
                .onConflict(COMMENT_SCAN.PAIR_ID, COMMENT_SCAN.SIDE)
                .doUpdate()
                .set(COMMENT_SCAN.MARKED_AT, markedAt)
                .setNull(COMMENT_SCAN.TARGET_MISSING_AT)
                .execute();
    }

    /**
     * Records that the job read this pair-side <b>through</b> — which is the
     * only thing that takes a mark down (CMT-8).
     *
     * <p>Never written for a pair-side whose originals were left unfinished by
     * the tick's budget: those bring it back by themselves through the carrier,
     * and a scan recorded over them would be the job saying it had done work it
     * had not.
     */
    public void scanned(DSLContext dsl, UUID flowId, UUID pairId, SideLabel side, Instant at) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(side, "side");
        dsl.insertInto(COMMENT_SCAN)
                .set(COMMENT_SCAN.FLOW_ID, flowId)
                .set(COMMENT_SCAN.PAIR_ID, pairId)
                .set(COMMENT_SCAN.SIDE, side.name())
                .set(COMMENT_SCAN.LAST_SCANNED_AT, at.atOffset(ZoneOffset.UTC))
                .onConflict(COMMENT_SCAN.PAIR_ID, COMMENT_SCAN.SIDE)
                .doUpdate()
                .set(COMMENT_SCAN.LAST_SCANNED_AT, at.atOffset(ZoneOffset.UTC))
                .execute();
    }

    /**
     * Records that a side answered «there is no such record» (CONN-23, CMT-8).
     *
     * <p><b>A signal, not a verdict.</b> Nothing is concluded about a deletion —
     * that is {@code deletions}' question — and no incident is raised. What it
     * buys is that the job stops asking every tick: the pair-side comes back
     * when a poll delivers the record again, which is the one piece of evidence
     * that it is there.
     */
    public void targetMissing(DSLContext dsl, UUID flowId, UUID pairId, SideLabel side, Instant at) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(side, "side");
        dsl.insertInto(COMMENT_SCAN)
                .set(COMMENT_SCAN.FLOW_ID, flowId)
                .set(COMMENT_SCAN.PAIR_ID, pairId)
                .set(COMMENT_SCAN.SIDE, side.name())
                .set(COMMENT_SCAN.TARGET_MISSING_AT, at.atOffset(ZoneOffset.UTC))
                .onConflict(COMMENT_SCAN.PAIR_ID, COMMENT_SCAN.SIDE)
                .doUpdate()
                .set(COMMENT_SCAN.TARGET_MISSING_AT, at.atOffset(ZoneOffset.UTC))
                .execute();
    }

    /**
     * What decides, besides the rows themselves, which pair-sides are work this
     * tick — read by the job once per execution and handed in, because a query
     * per pair is what OPS-9 already forbids of a job that closes incidents.
     *
     * @param heldPairs    pairs an open, undecided incident of this job holds.
     *                     Their outstanding originals and their reservations are
     *                     not work: until somebody decides, a read can settle
     *                     neither
     * @param unreadable   per side, the pairs whose read of that side an open,
     *                     undecided {@code COMMENT_READ_REFUSED} holds. Not work
     *                     on <em>any</em> arm — the refusal is about the read
     *                     itself, so a mark or «never looked at» would only
     *                     repeat it on every tick (CMT-10)
     * @param carryingFrom per side, the selections whose direction out of
     *                     that side is open — the side polled and the flow
     *                     writing to the <em>opposite</em> one (FC-10). An
     *                     original of any other selection has nowhere to go, so
     *                     it does not make its side work on every tick for ever;
     *                     a side never looked at is not work there either, and a
     *                     mark on it waits for the direction to open rather than
     *                     being taken down unread
     */
    public record Filter(
            Set<UUID> heldPairs,
            Map<SideLabel, Set<UUID>> unreadable,
            Map<SideLabel, Set<String>> carryingFrom) {

        public Filter {
            heldPairs = Set.copyOf(heldPairs);
            unreadable = Map.copyOf(unreadable);
            carryingFrom = Map.copyOf(carryingFrom);
        }

        Set<UUID> unreadableOn(SideLabel side) {
            return unreadable.getOrDefault(side, Set.of());
        }

        Set<String> carryingFrom(SideLabel side) {
            return carryingFrom.getOrDefault(side, Set.of());
        }
    }

    /**
     * The pair-sides this flow owes a look (CMT-8), starting after the pair
     * {@code after} and wrapping round.
     *
     * <p>A pair is in the answer only if it <b>names both sides</b> and is no
     * tombstone — the form LINK-9 takes, and for the same reasons: the selection
     * is by the presence of a counterpart rather than by the pair's state
     * (there are seven of those and a list of the admissible ones would diverge
     * from D12 the first time it is extended), while a tombstone is cut out
     * explicitly because it is the one state where both identifiers are present
     * and one side no longer serves the record.
     *
     * <p>Four arms, and the last two are the ones that need the argument. A
     * pair-side is work if <b>a tick marked it</b> since the last look, if it
     * has <b>never been looked at</b>, if it still has <b>originals that have
     * not travelled</b> and somewhere to carry them, or if <b>a reservation
     * stands on it</b> — which nothing else would bring back once an operator
     * has decided on it. Without the third a tick cut short by its budget would
     * leave the rest until somebody edited the record again; with it and
     * without {@link Filter#heldPairs} a pair an open incident holds would be
     * read on every tick for as long as the incident stands — an external call
     * each time, answering nothing. The first three hold only where the
     * direction out of the side is open ({@link Filter#carryingFrom}); a
     * reservation is the one arm that brings a side nothing may be carried from
     * into work.
     *
     * <p>A mark still reaches a held pair, deliberately: holding is about
     * <em>carrying</em> and not about knowing, so a comment written while an
     * incident is open is taken in and travels once somebody settles it. A side
     * whose <em>read</em> is refused is the exception, because there the read is
     * what is refused.
     *
     * <p><b>Where the answer starts rotates</b>, for the reason
     * {@code PollBudget} shares its budget out: a fixed order with a limit
     * serves the head of the order on every tick, and a unit there that keeps
     * coming back without progress — or keeps failing — takes the tail's turn
     * for ever. The caller names the last pair it reached, and the answer
     * starts past it.
     *
     * @param after the pair the previous tick reached, or {@code null} to start
     *              from the first
     */
    public List<CommentWork> due(DSLContext dsl, UUID flowId, Filter filter, int limit, UUID after) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(filter, "filter");
        if (after == null) {
            return dueWhere(dsl, flowId, filter, limit, DSL.noCondition());
        }
        List<CommentWork> work = new ArrayList<>(
                dueWhere(dsl, flowId, filter, limit, ENTITY_PAIR.ID.gt(after)));
        if (work.size() < limit) {
            work.addAll(dueWhere(dsl, flowId, filter, limit - work.size(), ENTITY_PAIR.ID.le(after)));
        }
        return work;
    }

    /** Both sides of one stretch of the order, merged in pair-then-side order and cut to the limit. */
    private List<CommentWork> dueWhere(
            DSLContext dsl, UUID flowId, Filter filter, int limit, org.jooq.Condition stretch) {

        List<CommentWork> work = new ArrayList<>();
        for (SideLabel side : SideLabel.values()) {
            work.addAll(dueOn(dsl, flowId, side, filter, limit, stretch));
        }
        // By the identifier's text, which orders exactly as Postgres orders a
        // uuid (byte by byte) — `UUID.compareTo` compares signed longs and
        // would not.
        work.sort(java.util.Comparator
                .comparing((CommentWork unit) -> unit.pairId().toString())
                .thenComparing(unit -> unit.side().name()));
        return work.size() > limit ? work.subList(0, limit) : work;
    }

    /**
     * «There is no such record» holds until a tick delivers it again, and that
     * is the one piece of evidence the platform accepts for it: a mark newer
     * than the refusal.
     */
    private static org.jooq.Condition knownAbsent(
            org.tasksyncronizer.core.jooq.tables.CommentScan scan) {

        return scan.TARGET_MISSING_AT.isNotNull()
                .and(scan.MARKED_AT.isNull().or(scan.MARKED_AT.le(scan.TARGET_MISSING_AT)));
    }

    private List<CommentWork> dueOn(
            DSLContext dsl, UUID flowId, SideLabel side, Filter filter, int limit,
            org.jooq.Condition stretch) {

        var scan = COMMENT_SCAN.as("scan");
        var receiving = COMMENT_SCAN.as("receiving");
        var idOnSide = side == SideLabel.A ? ENTITY_PAIR.EXTERNAL_ID_A : ENTITY_PAIR.EXTERNAL_ID_B;
        var idOnOther = side == SideLabel.A ? ENTITY_PAIR.EXTERNAL_ID_B : ENTITY_PAIR.EXTERNAL_ID_A;

        // A side nothing may be carried from is not work on account of what
        // it holds — its originals have nowhere to go (CMT-8.5, CMT-8.10) — and
        // three of the four arms are narrowed by the direction out of it. Only
        // a reservation brings such a side into work, because a copy already
        // written into it has to be recognized whatever closed the direction
        // (CMT-9).
        Set<String> carrying = filter.carryingFrom(side);
        // A mark included (CMT-8.5). Selected, the look could only take it down
        // without a read — and a side declared unpolled would then come back,
        // when the flag does, as a side nobody had marked: the comments that
        // were on the record when the poll marked it would be read only if the
        // poll happened to deliver the record again, which for a record last
        // edited before the resumed window is never (CD-20). Left unselected,
        // the mark outlives the closed direction and makes the side work the
        // tick the direction opens.
        org.jooq.Condition markedSinceTheLastLook = carrying.isEmpty()
                ? DSL.falseCondition()
                : scan.MARKED_AT.isNotNull()
                        .and(scan.LAST_SCANNED_AT.isNull().or(scan.MARKED_AT.gt(scan.LAST_SCANNED_AT)))
                        .and(ENTITY_PAIR.SELECTION.in(carrying));
        // Never having been looked at, for the same reason (CMT-7.5): selected,
        // the look would record the side as looked at without a read, and it
        // would come back, when the flag does, as a side somebody had already
        // read, its accumulated originals never taken in.
        org.jooq.Condition neverLookedAt = carrying.isEmpty()
                ? DSL.falseCondition()
                : scan.LAST_SCANNED_AT.isNull().and(ENTITY_PAIR.SELECTION.in(carrying));
        // And untransferred originals: without the narrowing they would bring
        // the side back on every tick for ever, at the head of the order, with
        // nothing any read could do about them (CMT-8.8).
        org.jooq.Condition hasUntransferred = carrying.isEmpty()
                ? DSL.falseCondition()
                : ENTITY_PAIR.SELECTION.in(carrying).and(DSL.exists(DSL.selectOne()
                        .from(COMMENT_REF)
                        .where(COMMENT_REF.PAIR_ID.eq(ENTITY_PAIR.ID))
                        .and(COMMENT_REF.SIDE.eq(side.name()))
                        .and(COMMENT_REF.ORIGIN_ID.isNull())
                        .and(COMMENT_REF.CLOSED_AT.isNull())
                        .andNotExists(DSL.selectOne()
                                .from(COMMENT_REF.as("copy"))
                                .where(COMMENT_REF.as("copy").ORIGIN_ID.eq(COMMENT_REF.ID)))));
        // A reservation standing on this side is work of its own: it has to be
        // checked, and nothing else would bring its side back — the original
        // it claims is not «untransferred», and no poll need ever mark the
        // record again. Held out, like the arm above, while an undecided
        // incident holds the pair, because until somebody decides no read can
        // settle it (CMT-9). That is also what makes an operator's
        // RETRY_CAUSE alone enough to repeat the check.
        org.jooq.Condition hasAReservation = DSL.exists(DSL.selectOne()
                .from(COMMENT_REF)
                .where(COMMENT_REF.PAIR_ID.eq(ENTITY_PAIR.ID))
                .and(COMMENT_REF.SIDE.eq(side.name()))
                .and(COMMENT_REF.EXTERNAL_ID.isNull()));
        if (!filter.heldPairs().isEmpty()) {
            hasUntransferred = hasUntransferred.and(ENTITY_PAIR.ID.notIn(filter.heldPairs()));
            hasAReservation = hasAReservation.and(ENTITY_PAIR.ID.notIn(filter.heldPairs()));
        }
        // Nor while the side it carries TO answered «there is no such record»
        // and no poll has brought that record back: the outstanding originals
        // have nowhere to go, and without this they would put this side back
        // into work on every tick, each time ending in the same refusal from
        // the other one (CMT-8.6).
        org.jooq.Condition counterpartKnownAbsent = knownAbsent(receiving);
        hasUntransferred = hasUntransferred.andNot(counterpartKnownAbsent);

        org.jooq.Condition readable = DSL.noCondition();
        if (!filter.unreadableOn(side).isEmpty()) {
            readable = ENTITY_PAIR.ID.notIn(filter.unreadableOn(side));
        }
        var receivingAbsent = DSL.field(counterpartKnownAbsent);

        return dsl.select(ENTITY_PAIR.ID, ENTITY_PAIR.SELECTION, idOnSide, idOnOther, receivingAbsent)
                .from(ENTITY_PAIR)
                .leftJoin(scan).on(scan.PAIR_ID.eq(ENTITY_PAIR.ID).and(scan.SIDE.eq(side.name())))
                .leftJoin(receiving).on(receiving.PAIR_ID.eq(ENTITY_PAIR.ID)
                        .and(receiving.SIDE.eq(side.other().name())))
                .where(ENTITY_PAIR.FLOW_ID.eq(flowId))
                .and(stretch)
                .and(ENTITY_PAIR.EXTERNAL_ID_A.isNotNull())
                .and(ENTITY_PAIR.EXTERNAL_ID_B.isNotNull())
                .and(ENTITY_PAIR.STATE.ne(PairState.DELETED.name()))
                // «There is no such record» holds until a tick delivers it
                // again, and that is the one piece of evidence the platform
                // accepts for it (CMT-8.6).
                .andNot(knownAbsent(scan))
                .and(readable)
                .and(markedSinceTheLastLook.or(neverLookedAt).or(hasUntransferred).or(hasAReservation))
                .orderBy(ENTITY_PAIR.ID)
                .limit(limit)
                .fetch()
                .map(row -> new CommentWork(
                        row.get(ENTITY_PAIR.ID),
                        row.get(ENTITY_PAIR.SELECTION),
                        side,
                        row.get(idOnSide),
                        row.get(idOnOther),
                        Boolean.TRUE.equals(row.get(receivingAbsent))));
    }
}
