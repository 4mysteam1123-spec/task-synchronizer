package org.tasksyncronizer.core.deletions;

import org.jooq.DSLContext;
import org.jooq.Record;
import org.jooq.impl.DSL;
import org.tasksyncronizer.core.connector.PageCursor;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.pair.PairState;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static org.tasksyncronizer.core.jooq.tables.EntityPair.ENTITY_PAIR;
import static org.tasksyncronizer.core.jooq.tables.ReconciliationEnumeratedId.RECONCILIATION_ENUMERATED_ID;
import static org.tasksyncronizer.core.jooq.tables.ReconciliationPass.RECONCILIATION_PASS;
import static org.tasksyncronizer.core.jooq.tables.ReconciliationProgress.RECONCILIATION_PROGRESS;

/**
 * The three things a reconciliation pass keeps: the pass itself, the
 * identifiers it has enumerated so far, and the moment the last successful
 * reconciliation of a (selection, side) finished (DEL-12).
 *
 * <p>Two of them are the pass's and go when it does; the third outlives every
 * pass, because DEL-7 compares an observed-change mark against it and a node
 * restart leaves nowhere else to derive it from. Absence of that third means
 * "no reconciliation has happened yet" and never "one happened long ago"
 * (DEL-7.5).
 *
 * <p>Takes the {@link DSLContext} it is handed and holds none of its own, for
 * the reason every writer of a flow's rows does: that context is the connection
 * holding the flow's advisory lock, and a write issued over any other connection
 * is outside it (D34).
 */
public final class ReconciliationPassRepository {

    /** The pass of this (selection, side), if one is in progress. */
    public Optional<ReconciliationPass> find(
            DSLContext dsl, UUID flowId, String selection, SideLabel side, String scope) {

        Objects.requireNonNull(dsl, "dsl");
        return dsl.selectFrom(RECONCILIATION_PASS)
                .where(RECONCILIATION_PASS.FLOW_ID.eq(flowId))
                .and(RECONCILIATION_PASS.SELECTION.eq(selection))
                .and(RECONCILIATION_PASS.SIDE.eq(side.name()))
                .and(RECONCILIATION_PASS.SCOPE.eq(scope))
                .fetchOptional()
                .map(ReconciliationPassRepository::toPass);
    }

    /** Every pass this flow currently holds, whatever state each is in. */
    public List<ReconciliationPass> passesOf(DSLContext dsl, UUID flowId) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.selectFrom(RECONCILIATION_PASS)
                .where(RECONCILIATION_PASS.FLOW_ID.eq(flowId))
                .orderBy(RECONCILIATION_PASS.SELECTION, RECONCILIATION_PASS.SIDE)
                .fetch(ReconciliationPassRepository::toPass);
    }

    /**
     * Starts a pass, recording the scope it is enumerating under.
     *
     * <p>The descriptor arrives as a {@link ScopeDescriptor} rather than as its
     * fingerprint, so it cannot be swapped with the {@code scope} beside it: one
     * is the scope's <em>name</em> (F16), the other is what that name resolved
     * to, and as two strings they would be interchangeable to the compiler.
     */
    public ReconciliationPass begin(
            DSLContext dsl,
            UUID flowId,
            String selection,
            SideLabel side,
            String scope,
            ScopeDescriptor descriptor,
            Instant startedAt) {

        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(descriptor, "descriptor");
        Record started = dsl.insertInto(RECONCILIATION_PASS)
                .set(RECONCILIATION_PASS.ID, UUID.randomUUID())
                .set(RECONCILIATION_PASS.FLOW_ID, flowId)
                .set(RECONCILIATION_PASS.SELECTION, selection)
                .set(RECONCILIATION_PASS.SIDE, side.name())
                .set(RECONCILIATION_PASS.SCOPE, scope)
                .set(RECONCILIATION_PASS.SCOPE_DESCRIPTOR, descriptor.fingerprint())
                .set(RECONCILIATION_PASS.STARTED_AT, at(startedAt))
                .returning()
                .fetchSingle();
        return toPass(started);
    }

    /**
     * Ends a pass and releases what it accumulated — which is the whole reason
     * a pass has an identity (DEL-12).
     *
     * <p>The enumerated identifiers go with it by cascade rather than by a
     * second statement: a pass row deleted while its identifiers stayed would
     * leave an enumeration nothing could ever name, growing by a selection every
     * interval.
     */
    public void forget(DSLContext dsl, UUID passId) {
        Objects.requireNonNull(dsl, "dsl");
        dsl.deleteFrom(RECONCILIATION_PASS).where(RECONCILIATION_PASS.ID.eq(passId)).execute();
    }

    /**
     * Adds what one page of {@code listIds} returned.
     *
     * <p>An identifier already recorded is left alone rather than being a
     * failure: a tick resuming from a cursor may be served a boundary record
     * again, and a pass that fell over on that would never finish an enumeration
     * at all.
     */
    public void recordEnumerated(DSLContext dsl, UUID passId, Collection<String> externalIds) {
        Objects.requireNonNull(dsl, "dsl");
        if (externalIds.isEmpty()) {
            return;
        }
        var insert = dsl.insertInto(RECONCILIATION_ENUMERATED_ID,
                RECONCILIATION_ENUMERATED_ID.PASS_ID, RECONCILIATION_ENUMERATED_ID.EXTERNAL_ID);
        for (String externalId : externalIds) {
            insert = insert.values(passId, externalId);
        }
        insert.onConflictDoNothing().execute();
    }

    /**
     * Records that this pass has finished with {@code externalId}: the
     * addressed read reached an answer, and {@code served} says which.
     *
     * <p><b>Two readers need the difference, and one flag for both comes
     * apart.</b> The diff needs "this pass has accounted for this identifier",
     * or a pair whose deletion is contested or not carried (DEL-7.2, DEL-11.2)
     * stays a candidate and is re-read on every tick of the same pass, for ever.
     * The tombstone sweep needs "the side still serves the record" (DEL-2.3) —
     * and a confirmed-deleted identifier recorded as served would keep its
     * tombstone alive permanently.
     */
    public void recordAccountedFor(DSLContext dsl, UUID passId, String externalId, boolean served) {
        Objects.requireNonNull(dsl, "dsl");
        dsl.insertInto(RECONCILIATION_ENUMERATED_ID)
                .set(RECONCILIATION_ENUMERATED_ID.PASS_ID, passId)
                .set(RECONCILIATION_ENUMERATED_ID.EXTERNAL_ID, externalId)
                .set(RECONCILIATION_ENUMERATED_ID.SERVED, served)
                .onConflict(RECONCILIATION_ENUMERATED_ID.PASS_ID,
                        RECONCILIATION_ENUMERATED_ID.EXTERNAL_ID)
                .doUpdate()
                .set(RECONCILIATION_ENUMERATED_ID.SERVED, served)
                .execute();
    }

    /** How many distinct identifiers this pass has accumulated. */
    public int enumeratedCount(DSLContext dsl, UUID passId) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.fetchCount(RECONCILIATION_ENUMERATED_ID,
                RECONCILIATION_ENUMERATED_ID.PASS_ID.eq(passId));
    }

    /**
     * Whether one of this flow's passes found {@code externalId} still served on
     * {@code side} — the question the tombstone sweep asks before cleaning up a
     * row whose retention has run out (DEL-2.3).
     *
     * <p>Answered from the enumeration these passes have already collected, and
     * never by a read of the external system: the check has to cost nothing, or
     * a retention sweep would be a second enumeration.
     */
    public boolean stillServed(
            DSLContext dsl, UUID flowId, String selection, SideLabel side, String externalId) {

        Objects.requireNonNull(dsl, "dsl");
        if (externalId == null) {
            return false;
        }
        return dsl.fetchExists(dsl.selectOne()
                .from(RECONCILIATION_ENUMERATED_ID)
                .join(RECONCILIATION_PASS)
                .on(RECONCILIATION_PASS.ID.eq(RECONCILIATION_ENUMERATED_ID.PASS_ID))
                .where(RECONCILIATION_PASS.FLOW_ID.eq(flowId))
                .and(RECONCILIATION_PASS.SELECTION.eq(selection))
                .and(RECONCILIATION_PASS.SIDE.eq(side.name()))
                .and(RECONCILIATION_ENUMERATED_ID.EXTERNAL_ID.eq(externalId))
                .and(RECONCILIATION_ENUMERATED_ID.SERVED.isTrue()));
    }

    /**
     * Records where the enumeration got to, and whether it got to the end.
     *
     * <p>Completion is the caller's answer and deliberately not derived from an
     * empty cursor here: empty is also where an enumeration <em>starts</em>, and
     * a pass that read its concluding "no more pages" and one that has read
     * nothing at all would then be the same row.
     */
    public ReconciliationPass advance(
            DSLContext dsl, UUID passId, Optional<PageCursor> nextCursor, boolean enumerationComplete) {

        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(nextCursor, "nextCursor");
        return dsl.update(RECONCILIATION_PASS)
                .set(RECONCILIATION_PASS.NEXT_CURSOR, nextCursor.map(PageCursor::value).orElse(null))
                .set(RECONCILIATION_PASS.ENUMERATION_COMPLETE, enumerationComplete)
                .where(RECONCILIATION_PASS.ID.eq(passId))
                .returning()
                .fetchOptional()
                .map(ReconciliationPassRepository::toPass)
                .orElseThrow(() -> new IllegalStateException(
                        "reconciliation_pass " + passId + " disappeared between reading it and"
                                + " advancing it; only this flow's locked job may write it (D34)"));
    }

    /** Records that this pass has diffed what it enumerated. */
    public ReconciliationPass markDiffDone(DSLContext dsl, UUID passId) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.update(RECONCILIATION_PASS)
                .set(RECONCILIATION_PASS.DIFF_DONE, true)
                .where(RECONCILIATION_PASS.ID.eq(passId))
                .returning()
                .fetchOptional()
                .map(ReconciliationPassRepository::toPass)
                .orElseThrow(() -> new IllegalStateException(
                        "reconciliation_pass " + passId + " disappeared between reading it and"
                                + " recording its diff; only this flow's locked job may write it (D34)"));
    }

    /**
     * The pairs of this pass's (selection, side) whose identifier the completed
     * enumeration did not return, oldest-created first, at most {@code limit}.
     *
     * <p>An anti-join rather than a set loaded into the job: a selection is as
     * large as the external system is, and the whole of it is read under the
     * flow's advisory lock.
     *
     * <p>{@code SKIPPED} and {@code DELETED} are outside it. A suppressed pair
     * has no counterpart, so there is nothing to carry and nothing to make a
     * tombstone of (DEL-3.4); a tombstone has already been through this, and
     * what remains for it is the retention sweep.
     */
    public List<ReconciliationCandidate> candidates(DSLContext dsl, ReconciliationPass pass, int limit) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(pass, "pass");
        var sideColumn = pass.side() == SideLabel.A
                ? ENTITY_PAIR.EXTERNAL_ID_A : ENTITY_PAIR.EXTERNAL_ID_B;
        return dsl.select(ENTITY_PAIR.ID, sideColumn)
                .from(ENTITY_PAIR)
                .where(ENTITY_PAIR.FLOW_ID.eq(pass.flowId()))
                .and(ENTITY_PAIR.SELECTION.eq(pass.selection()))
                .and(sideColumn.isNotNull())
                .and(ENTITY_PAIR.STATE.notIn(PairState.SKIPPED.name(), PairState.DELETED.name()))
                .andNotExists(dsl.selectOne().from(RECONCILIATION_ENUMERATED_ID)
                        .where(RECONCILIATION_ENUMERATED_ID.PASS_ID.eq(pass.id()))
                        .and(RECONCILIATION_ENUMERATED_ID.EXTERNAL_ID.eq(sideColumn)))
                .orderBy(ENTITY_PAIR.ID)
                .limit(limit)
                .fetch(row -> new ReconciliationCandidate(
                        row.get(ENTITY_PAIR.ID), row.get(sideColumn)));
    }

    /**
     * The tombstones of this pass's (flow, selection) whose record this side's
     * completed enumeration served again (RST-3, DEL-2.3) — what reconciliation
     * hands the applying half to resurrect.
     *
     * <p>The mirror of {@link #candidates}: there the pair's number is missing
     * from the enumeration and the pair is alive; here it is present and the
     * pair is a tombstone. Bounded by the caller, because each costs one
     * addressed read.
     *
     * <p><b>Past the pass's cursor</b>, and never from the start: a tombstone
     * the read left a tombstone — restore off, a closed direction, a refused
     * read — is not taken out of the query by anything else, and without the
     * cursor it would take the same slot on every pass while the tombstones
     * behind it were never reached (RST-3).
     */
    public List<ReconciliationCandidate> servedTombstones(DSLContext dsl, ReconciliationPass pass, int limit) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(pass, "pass");
        var sideColumn = pass.side() == SideLabel.A
                ? ENTITY_PAIR.EXTERNAL_ID_A : ENTITY_PAIR.EXTERNAL_ID_B;
        return dsl.select(ENTITY_PAIR.ID, sideColumn)
                .from(ENTITY_PAIR)
                .join(RECONCILIATION_ENUMERATED_ID)
                .on(RECONCILIATION_ENUMERATED_ID.PASS_ID.eq(pass.id()))
                .and(RECONCILIATION_ENUMERATED_ID.EXTERNAL_ID.eq(sideColumn))
                .and(RECONCILIATION_ENUMERATED_ID.SERVED.isTrue())
                .where(ENTITY_PAIR.FLOW_ID.eq(pass.flowId()))
                .and(ENTITY_PAIR.SELECTION.eq(pass.selection()))
                .and(ENTITY_PAIR.STATE.eq(PairState.DELETED.name()))
                .and(pass.tombstonesAfter().map(ENTITY_PAIR.ID::gt).orElse(DSL.noCondition()))
                .orderBy(ENTITY_PAIR.ID)
                .limit(limit)
                .fetch(row -> new ReconciliationCandidate(
                        row.get(ENTITY_PAIR.ID), row.get(sideColumn)));
    }

    /** Records that this pass has handled every served tombstone up to {@code pairId}. */
    public void recordTombstoneHandled(DSLContext dsl, UUID passId, UUID pairId) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(pairId, "pairId");
        dsl.update(RECONCILIATION_PASS)
                .set(RECONCILIATION_PASS.TOMBSTONES_AFTER, pairId)
                .where(RECONCILIATION_PASS.ID.eq(passId))
                .execute();
    }

    /**
     * Records that a reconciliation of this (selection, side) got through — the
     * enumeration to its end and the diff over what it returned (DEL-12).
     *
     * <p>Its own table rather than a column of the pass, because it outlives
     * every pass: DEL-7 compares an observed-change mark against this moment,
     * and a mark is quenched by the comparison rather than by a write.
     */
    public void recordReconciled(
            DSLContext dsl, UUID flowId, String selection, SideLabel side, String scope, Instant at) {

        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(at, "at");
        dsl.insertInto(RECONCILIATION_PROGRESS)
                .set(RECONCILIATION_PROGRESS.FLOW_ID, flowId)
                .set(RECONCILIATION_PROGRESS.SELECTION, selection)
                .set(RECONCILIATION_PROGRESS.SIDE, side.name())
                .set(RECONCILIATION_PROGRESS.SCOPE, scope)
                .set(RECONCILIATION_PROGRESS.RECONCILED_AT, at(at))
                .onConflict(RECONCILIATION_PROGRESS.FLOW_ID, RECONCILIATION_PROGRESS.SELECTION,
                        RECONCILIATION_PROGRESS.SIDE, RECONCILIATION_PROGRESS.SCOPE)
                .doUpdate()
                .set(RECONCILIATION_PROGRESS.RECONCILED_AT, at(at))
                .execute();
    }

    /**
     * When this (selection, side) was last reconciled through, or empty if it
     * never has been.
     *
     * <p>Empty is DEL-7.5 and not "long ago": on a flow's first pass there is no
     * predecessor, the conjunction rests on the snapshot comparison alone, and
     * the deployment guide says so.
     */
    public Optional<Instant> lastReconciled(
            DSLContext dsl, UUID flowId, String selection, SideLabel side, String scope) {

        Objects.requireNonNull(dsl, "dsl");
        return dsl.select(RECONCILIATION_PROGRESS.RECONCILED_AT)
                .from(RECONCILIATION_PROGRESS)
                .where(RECONCILIATION_PROGRESS.FLOW_ID.eq(flowId))
                .and(RECONCILIATION_PROGRESS.SELECTION.eq(selection))
                .and(RECONCILIATION_PROGRESS.SIDE.eq(side.name()))
                .and(RECONCILIATION_PROGRESS.SCOPE.eq(scope))
                .fetchOptional()
                .map(row -> row.value1().toInstant());
    }

    private static ReconciliationPass toPass(Record row) {
        return new ReconciliationPass(
                row.get(RECONCILIATION_PASS.ID),
                row.get(RECONCILIATION_PASS.FLOW_ID),
                row.get(RECONCILIATION_PASS.SELECTION),
                SideLabel.valueOf(row.get(RECONCILIATION_PASS.SIDE)),
                row.get(RECONCILIATION_PASS.SCOPE),
                row.get(RECONCILIATION_PASS.SCOPE_DESCRIPTOR),
                Optional.ofNullable(row.get(RECONCILIATION_PASS.NEXT_CURSOR)).map(PageCursor::new),
                row.get(RECONCILIATION_PASS.ENUMERATION_COMPLETE),
                row.get(RECONCILIATION_PASS.DIFF_DONE),
                Optional.ofNullable(row.get(RECONCILIATION_PASS.TOMBSTONES_AFTER)),
                row.get(RECONCILIATION_PASS.STARTED_AT).toInstant());
    }

    private static OffsetDateTime at(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
