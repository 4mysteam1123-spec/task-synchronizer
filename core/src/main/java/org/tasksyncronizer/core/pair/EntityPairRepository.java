package org.tasksyncronizer.core.pair;

import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.JSONB;
import org.jooq.Record;
import org.jooq.TableField;
import org.jooq.exception.DataAccessException;
import org.jooq.impl.DSL;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static org.tasksyncronizer.core.jooq.tables.EntityPair.ENTITY_PAIR;

/**
 * Reads and writes the {@code entity_pair} columns this capability owns:
 * identity (F13), lifecycle state and the two columns that qualify it
 * ({@code deferred_from}, {@code skip_config_version}), plus
 * {@code state_entered_at}.
 *
 * <p>Every method takes the {@link org.jooq.DSLContext} it is handed and holds
 * none of its own. That is not a style choice: the context a
 * {@link org.tasksyncronizer.core.orchestration.FlowJobHandler} is given is the
 * connection holding the flow's advisory lock, and a write issued over any
 * other connection is outside that lock (D34). A repository that bound a
 * context at construction could not tell the two apart.
 *
 * <p>Snapshot columns on the same row are canon-model's and are never touched
 * here.
 */
public final class EntityPairRepository {

    /** Postgres {@code unique_violation}. */
    private static final String UNIQUE_VIOLATION = "23505";

    /**
     * The columns {@link #toPair} reads, named explicitly so a scan under the
     * flow lock does not also drag back canon-model's {@code fields} and
     * {@code field_hashes} jsonb documents — which every read here discards,
     * and which are the largest thing on the row.
     */
    private static final Field<?>[] COLUMNS = {
            ENTITY_PAIR.ID,
            ENTITY_PAIR.FLOW_ID,
            ENTITY_PAIR.SELECTION,
            ENTITY_PAIR.EXTERNAL_ID_A,
            ENTITY_PAIR.EXTERNAL_ID_B,
            ENTITY_PAIR.STATE,
            ENTITY_PAIR.DEFERRED_FROM,
            ENTITY_PAIR.STATE_ENTERED_AT,
            ENTITY_PAIR.SKIP_CONFIG_VERSION,
    };

    /**
     * Stores a newly discovered candidate as {@link PairState#PENDING}.
     *
     * @throws DuplicateEntityPairException if a pair of the same flow and
     *         selection already names one of these records (F13)
     */
    /**
     * Whether this pair has ever been canonized — that is, whether a snapshot
     * was ever written for it.
     *
     * <p>The snapshot columns are canon-model's, and this asks one lifecycle
     * question of them rather than modeling them here: a retry's target depends
     * on it (PAIR-24), and nothing else about the snapshot's content matters to
     * that choice.
     *
     * <p>Read off {@code canon_version} and never off the row's presence. The
     * columns are NOT NULL and a pair is created before any snapshot exists, so
     * every pair reads back as "present" with a version of zero; "has this ever
     * been canonized" is {@code canon_version > 0} and nothing else.
     */
    /**
     * The pairs named by {@code ids}, in one query.
     *
     * <p>For a caller holding a set of pair ids and needing their current
     * state — incident closing above all (OPS-9), which reads the pairs it
     * noted at the start of a job to see which of them went through. Asked one
     * at a time that would be an N+1 taken while the flow's advisory lock is
     * held, on a path that runs at the end of every job.
     */
    public List<EntityPair> findAllById(DSLContext dsl, Collection<UUID> ids) {
        Objects.requireNonNull(dsl, "dsl");
        if (ids.isEmpty()) {
            return List.of();
        }
        return dsl.select(COLUMNS)
                .from(ENTITY_PAIR)
                .where(ENTITY_PAIR.ID.in(ids))
                .fetch(EntityPairRepository::toPair);
    }

    public boolean hasSnapshot(DSLContext dsl, UUID pairId) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.fetchExists(dsl.selectOne()
                .from(ENTITY_PAIR)
                .where(ENTITY_PAIR.ID.eq(pairId))
                .and(ENTITY_PAIR.CANON_VERSION.gt(0)));
    }

    public EntityPair createPending(DSLContext dsl, EntityPairIdentity identity, Instant at) {
        Objects.requireNonNull(identity, "identity");
        try {
            Record created = dsl.insertInto(ENTITY_PAIR)
                    .set(ENTITY_PAIR.ID, UUID.randomUUID())
                    .set(ENTITY_PAIR.FLOW_ID, identity.flowId())
                    .set(ENTITY_PAIR.SELECTION, identity.selection())
                    .set(ENTITY_PAIR.EXTERNAL_ID_A, identity.externalIdA())
                    .set(ENTITY_PAIR.EXTERNAL_ID_B, identity.externalIdB())
                    .set(ENTITY_PAIR.STATE, PairState.PENDING.name())
                    .set(ENTITY_PAIR.STATE_ENTERED_AT, atUtc(at))
                    // 0 = never canonized. canon-model's columns are NOT NULL
                    // and this row exists before any snapshot does; the first
                    // EntityPairSnapshotRepository.save() replaces it with the
                    // version the snapshot was produced under (D47).
                    .set(ENTITY_PAIR.CANON_VERSION, 0)
                    // Born permitted, in the same insert (PAIR-25.5): no create
                    // has been issued for a row that did not exist a moment ago,
                    // and an interruption before the creation path takes the
                    // permit away must leave that known rather than read as the
                    // uncertainty of IL-8.2.
                    .set(ENTITY_PAIR.CREATE_PERMITTED_AT, atUtc(at))
                    .returning(COLUMNS)
                    .fetchSingle();
            return toPair(created);
        } catch (DataAccessException e) {
            if (UNIQUE_VIOLATION.equals(e.sqlState())) {
                throw new DuplicateEntityPairException(identity, e);
            }
            throw e;
        }
    }


    public Optional<EntityPair> find(DSLContext dsl, UUID pairId) {
        return dsl.select(COLUMNS).from(ENTITY_PAIR)
                .where(ENTITY_PAIR.ID.eq(pairId))
                .fetchOptional()
                .map(EntityPairRepository::toPair);
    }

    public List<EntityPair> findByState(DSLContext dsl, UUID flowId, PairState state) {
        return dsl.select(COLUMNS).from(ENTITY_PAIR)
                .where(ENTITY_PAIR.FLOW_ID.eq(flowId))
                .and(ENTITY_PAIR.STATE.eq(state.name()))
                .orderBy(ENTITY_PAIR.STATE_ENTERED_AT, ENTITY_PAIR.ID)
                .fetch(EntityPairRepository::toPair);
    }

    /**
     * The flow's suppressed pairs whose recorded configuration version is not
     * the one a tick is running under — the pairs D69 says to re-evaluate even
     * though their records never changed — at most {@code limit} of them.
     *
     * <p><b>The bound is the query's, and it has to be.</b> A rule written to
     * hold back a whole category holds back a whole category, so this predicate
     * can select the greater part of a flow's pairs; its caller reads each one's
     * record from an external system and therefore gets through a few hundred of
     * them per tick. Bounded in the caller's loop instead, every tick would
     * still select and hydrate the whole suppressed population — under that
     * flow's advisory lock (D34), against the backfill competing for it — and
     * throw all but the first {@code limit} away.
     *
     * <p>Ordered by id so the bound takes a stable prefix: what makes the
     * backlog drain is that every pair the caller evaluates is either released
     * or re-stamped with the running version and so falls out of this
     * predicate, not that a later tick happens to see different rows.
     */
    public List<EntityPair> findSkippedUnderOtherConfigVersion(
            DSLContext dsl, UUID flowId, long configVersion, int limit) {
        if (limit <= 0) {
            return List.of();
        }
        return dsl.select(COLUMNS).from(ENTITY_PAIR)
                .where(ENTITY_PAIR.FLOW_ID.eq(flowId))
                .and(ENTITY_PAIR.STATE.eq(PairState.SKIPPED.name()))
                .and(ENTITY_PAIR.SKIP_CONFIG_VERSION.ne(configVersion))
                .orderBy(ENTITY_PAIR.ID)
                .limit(limit)
                .fetch(EntityPairRepository::toPair);
    }

    /**
     * Stamps, in one statement, every suppressed pair of {@code flowId} that
     * names {@code side} alone and is recorded under a version other than
     * {@code configVersion} — the D69 sweep's answer for a side the document
     * declares unpolled (CD-21).
     *
     * <p>One statement and not a loop over {@link #findSkippedUnderOtherConfigVersion},
     * because what this meets is never a few pairs: the flag is set to make a
     * flow one-way, so the whole suppressed population of the side arrives at
     * once, and stamped one by one it would eat the sweep's bound after every
     * edit of the document. Only pairs naming this side and not the other —
     * the shape a suppressed pair has, reserved for one source record before
     * any counterpart existed; any other shape is one the sweep already refuses
     * to judge. {@code state} and {@code state_entered_at} are not touched, for
     * the reason {@link #updateSkipConfigVersion} gives.
     *
     * @return how many pairs were stamped
     */
    public int stampSkippedOnSide(DSLContext dsl, UUID flowId, SideLabel side, long configVersion) {
        Objects.requireNonNull(side, "side");
        var named = side == SideLabel.A ? ENTITY_PAIR.EXTERNAL_ID_A : ENTITY_PAIR.EXTERNAL_ID_B;
        var other = side == SideLabel.A ? ENTITY_PAIR.EXTERNAL_ID_B : ENTITY_PAIR.EXTERNAL_ID_A;
        return dsl.update(ENTITY_PAIR)
                .set(ENTITY_PAIR.SKIP_CONFIG_VERSION, configVersion)
                .where(ENTITY_PAIR.FLOW_ID.eq(flowId))
                .and(ENTITY_PAIR.STATE.eq(PairState.SKIPPED.name()))
                .and(ENTITY_PAIR.SKIP_CONFIG_VERSION.ne(configVersion))
                .and(named.isNotNull())
                .and(other.isNull())
                .execute();
    }

    /**
     * Re-stamps a suppressed pair with the configuration version it has now
     * been evaluated under, leaving its state and {@code state_entered_at}
     * alone — the pair did not move, so "how long has it been here" must not
     * be rewritten.
     */
    public Optional<EntityPair> updateSkipConfigVersion(
            DSLContext dsl, UUID pairId, long configVersion) {
        return dsl.update(ENTITY_PAIR)
                .set(ENTITY_PAIR.SKIP_CONFIG_VERSION, configVersion)
                .where(ENTITY_PAIR.ID.eq(pairId))
                .and(ENTITY_PAIR.STATE.eq(PairState.SKIPPED.name()))
                .returning(COLUMNS)
                .fetchOptional()
                .map(EntityPairRepository::toPair);
    }

    /**
     * Writes one state change, guarded on the state the caller believed the
     * pair was in.
     *
     * @return the row as it now stands, or empty if the pair had already moved
     *         off {@code from}
     */
    public Optional<EntityPair> updateState(
            DSLContext dsl,
            UUID pairId,
            PairState from,
            PairState to,
            PairState deferredFrom,
            Long skipConfigVersion,
            Instant at) {

        return dsl.update(ENTITY_PAIR)
                .set(ENTITY_PAIR.STATE, to.name())
                .set(ENTITY_PAIR.DEFERRED_FROM, deferredFrom == null ? null : deferredFrom.name())
                .set(ENTITY_PAIR.SKIP_CONFIG_VERSION, skipConfigVersion)
                .set(ENTITY_PAIR.STATE_ENTERED_AT, atUtc(at))
                .where(ENTITY_PAIR.ID.eq(pairId))
                .and(ENTITY_PAIR.STATE.eq(from.name()))
                .returning(COLUMNS)
                .fetchOptional()
                .map(EntityPairRepository::toPair);
    }

    /**
     * Records that a poll tick read {@code side} of this pair standing apart
     * from the snapshot (CD-22, D76).
     *
     * <p><b>Whose column this is.</b> {@code change-detection} owns the fact and
     * {@code deletions} is its one reader; it lives on {@code entity_pair}
     * because it is a property of the pair, and it is written through this
     * repository because that is where the row's non-snapshot columns are
     * written. It is deliberately <em>not</em> a state transition: it says
     * nothing about what the pair is doing, only when its side was last seen to
     * have moved.
     *
     * <p><b>A moment and not a flag</b>, and never cleared by a write. What
     * quenches it is a comparison against the last successful reconciliation of
     * that (selection, side) — cleared by the transfer of the change instead, it
     * would mean "there is an unsettled observed change", which is almost a
     * restatement of the pair's own state and no answer at all to D76's
     * question about the period <em>between</em> reconciliations.
     *
     * <p>Monotonic, like the watermark and for a related reason: a tick that
     * re-reads a record inside the overlap window may observe it at an earlier
     * clock reading than a tick that already marked it, and a mark walked
     * backwards is a deletion let through on the strength of an older
     * observation.
     */
    public void recordObservedChange(DSLContext dsl, UUID pairId, SideLabel side, Instant observedAt) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(observedAt, "observedAt");
        Field<OffsetDateTime> column = observedChangeColumn(side);
        dsl.update(ENTITY_PAIR)
                .set(column, DSL.coalesce(
                        DSL.greatest(column, DSL.val(atUtc(observedAt))), DSL.val(atUtc(observedAt))))
                .where(ENTITY_PAIR.ID.eq(pairId))
                .execute();
    }

    /**
     * When a poll tick last read {@code side} of this pair standing apart from
     * the snapshot, or empty if it never has (CD-22).
     *
     * <p>Empty means "no observation", which is not the same as "no change":
     * a side the cycle does not read produces no mark however much it moves
     * (CD-22.4). What the reader does with that is DEL-7's.
     */
    public Optional<Instant> observedChangeOn(DSLContext dsl, UUID pairId, SideLabel side) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.select(observedChangeColumn(side))
                .from(ENTITY_PAIR)
                .where(ENTITY_PAIR.ID.eq(pairId))
                .fetchOptional()
                .map(row -> row.value1())
                .map(OffsetDateTime::toInstant);
    }

    /**
     * Moves a bare reservation to {@code ERROR} and gives it the permit to
     * create back, in one statement (PAIR-25.1): the receiving system said by
     * name that nothing was written.
     *
     * <p>One statement because the two are one fact: apart, they give either a
     * pair in {@code ERROR} that a retry returns to the uncertainty of IL-8.2,
     * or a permit on a pair nobody counted as refused. The conditions are in the
     * statement, as {@link #deleteReservation}'s are: a pair that has moved or
     * gained a counterpart since is not a refused creation.
     *
     * @return the row as it now stands, or empty if it was not a bare
     *         {@code PENDING} reservation
     */
    public Optional<EntityPair> markCreationRefused(DSLContext dsl, UUID pairId, Instant at) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.update(ENTITY_PAIR)
                .set(ENTITY_PAIR.STATE, PairState.ERROR.name())
                .set(ENTITY_PAIR.STATE_ENTERED_AT, atUtc(at))
                .set(ENTITY_PAIR.CREATE_PERMITTED_AT, atUtc(at))
                .setNull(ENTITY_PAIR.CREATE_RETRY_UNREAD_AT)
                .where(ENTITY_PAIR.ID.eq(pairId))
                .and(ENTITY_PAIR.STATE.eq(PairState.PENDING.name()))
                .and(ENTITY_PAIR.EXTERNAL_ID_A.isNull().or(ENTITY_PAIR.EXTERNAL_ID_B.isNull()))
                .returning(COLUMNS)
                .fetchOptional()
                .map(EntityPairRepository::toPair);
    }

    /**
     * The reservations of one flow and selection that carry the permit to
     * create — {@code PENDING}, permitted, and naming one side only (IL-21) —
     * longest-waiting first, so a pass stopped by its deadline takes the pairs
     * that have waited longest. Wherever the permit came from: a refusal a
     * retry has put back to work, a release from {@code SKIPPED} whose creation
     * did not happen in the delivery that released it, a reservation that
     * outlived an interruption before its {@code create} was issued.
     *
     * <p>A pair whose source record the pass could not read goes to the back,
     * after every pair it has not failed to read, and among its kind by the
     * oldest failure. Ordered by the permit alone, the same unreadable pairs
     * head every selection, and a batch whose budget they fill never reaches
     * the pairs behind them.
     *
     * <p>A permitted pair in {@code ERROR} is waiting for a decision, one in
     * {@code SKIPPED} for its rule to stop matching, and one in {@code PENDING}
     * without the permit is the uncertainty of IL-8.2: none may be created
     * now, and none is selected.
     */
    public List<EntityPair> awaitingPermittedCreation(DSLContext dsl, UUID flowId, String selection, int limit) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.select(COLUMNS)
                .from(ENTITY_PAIR)
                .where(ENTITY_PAIR.FLOW_ID.eq(flowId))
                .and(ENTITY_PAIR.SELECTION.eq(selection))
                .and(ENTITY_PAIR.STATE.eq(PairState.PENDING.name()))
                .and(ENTITY_PAIR.CREATE_PERMITTED_AT.isNotNull())
                .and(ENTITY_PAIR.EXTERNAL_ID_A.isNull().or(ENTITY_PAIR.EXTERNAL_ID_B.isNull()))
                .orderBy(ENTITY_PAIR.CREATE_RETRY_UNREAD_AT.asc().nullsFirst(),
                        ENTITY_PAIR.CREATE_PERMITTED_AT, ENTITY_PAIR.ID)
                .limit(limit)
                .fetch(EntityPairRepository::toPair);
    }

    /**
     * Takes the permit away — what the creation path does in a commit of its
     * own immediately <em>before</em> it issues {@code create} (PAIR-25): from
     * then on the pair is the uncertainty of IL-8.2 until the counterpart is
     * recorded or the connector says nothing was written.
     */
    public void clearCreatePermit(DSLContext dsl, UUID pairId) {
        Objects.requireNonNull(dsl, "dsl");
        dsl.update(ENTITY_PAIR)
                .setNull(ENTITY_PAIR.CREATE_PERMITTED_AT)
                .setNull(ENTITY_PAIR.CREATE_RETRY_UNREAD_AT)
                .where(ENTITY_PAIR.ID.eq(pairId))
                .execute();
    }

    /**
     * Gives the permit back to a bare {@code PENDING} reservation whose
     * {@code create} was, it turned out, never issued — or was refused by
     * credentials before anything was written (PAIR-25.8).
     *
     * @return whether the row was such a reservation and now carries the permit
     */
    public boolean grantCreatePermit(DSLContext dsl, UUID pairId, Instant at) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.update(ENTITY_PAIR)
                .set(ENTITY_PAIR.CREATE_PERMITTED_AT, atUtc(at))
                .where(ENTITY_PAIR.ID.eq(pairId))
                .and(ENTITY_PAIR.STATE.eq(PairState.PENDING.name()))
                .and(ENTITY_PAIR.EXTERNAL_ID_A.isNull().or(ENTITY_PAIR.EXTERNAL_ID_B.isNull()))
                .execute() > 0;
    }

    /**
     * {@code SKIPPED -> PENDING} with the permit to create, in one statement
     * (PAIR-7, PAIR-25.9): a suppressed pair is always one for which no
     * {@code create} was issued, because the skip decision is taken before it.
     * Apart, the released pair would read as a creation that may have written.
     *
     * @return the row as it now stands, or empty if the pair was not
     *         {@code SKIPPED}
     */
    public Optional<EntityPair> releaseSkipped(DSLContext dsl, UUID pairId, Instant at) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.update(ENTITY_PAIR)
                .set(ENTITY_PAIR.STATE, PairState.PENDING.name())
                .setNull(ENTITY_PAIR.SKIP_CONFIG_VERSION)
                .set(ENTITY_PAIR.STATE_ENTERED_AT, atUtc(at))
                .set(ENTITY_PAIR.CREATE_PERMITTED_AT, atUtc(at))
                .setNull(ENTITY_PAIR.CREATE_RETRY_UNREAD_AT)
                .where(ENTITY_PAIR.ID.eq(pairId))
                .and(ENTITY_PAIR.STATE.eq(PairState.SKIPPED.name()))
                .returning(COLUMNS)
                .fetchOptional()
                .map(EntityPairRepository::toPair);
    }

    /**
     * The pair's own row of a rebinding for a restore (PAIR-27, PAIR-25.10,
     * RST-4, D152), in one statement: the number of {@code lost} is cleared, the
     * snapshot is reset whole — values, hashes, the links part and the canon
     * version, so the pair reads as never canonized — together with everything
     * the row said about the record it no longer names (the observed-change
     * marks, the re-read debts, the return state of a deferral), the permit to
     * create is set, and the pair moves to {@code PENDING}.
     *
     * <p>One statement because the parts are one fact: apart, the next tick reads
     * either a pair that "has its counterpart" with the number already gone, or
     * a permit on a pair still carrying the old baseline. The state the caller
     * read is in the condition, as every guarded write here has it.
     *
     * @return the row as it now stands, or empty if the pair had moved off
     *         {@code from}
     */
    public Optional<EntityPair> rebindForRestore(
            DSLContext dsl, UUID pairId, PairState from, SideLabel lost, Instant at) {

        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(lost, "lost");
        return dsl.update(ENTITY_PAIR)
                .set(sideColumn(lost), (String) null)
                .set(ENTITY_PAIR.FIELDS, JSONB.valueOf("{}"))
                .set(ENTITY_PAIR.FIELD_HASHES, JSONB.valueOf("{}"))
                .set(ENTITY_PAIR.CANON_VERSION, 0)
                .setNull(ENTITY_PAIR.LINKS)
                .setNull(ENTITY_PAIR.VERSION_A)
                .setNull(ENTITY_PAIR.VERSION_B)
                .setNull(ENTITY_PAIR.OBSERVED_CHANGE_A)
                .setNull(ENTITY_PAIR.OBSERVED_CHANGE_B)
                .setNull(ENTITY_PAIR.REREAD_OWED_A)
                .setNull(ENTITY_PAIR.REREAD_OWED_B)
                .setNull(ENTITY_PAIR.DEFERRED_FROM)
                .setNull(ENTITY_PAIR.SKIP_CONFIG_VERSION)
                .set(ENTITY_PAIR.CREATE_PERMITTED_AT, atUtc(at))
                .setNull(ENTITY_PAIR.CREATE_RETRY_UNREAD_AT)
                .set(ENTITY_PAIR.STATE, PairState.PENDING.name())
                .set(ENTITY_PAIR.STATE_ENTERED_AT, atUtc(at))
                .where(ENTITY_PAIR.ID.eq(pairId))
                .and(ENTITY_PAIR.STATE.eq(from.name()))
                .returning(COLUMNS)
                .fetchOptional()
                .map(EntityPairRepository::toPair);
    }

    /**
     * Takes {@code target} out of the links part of every snapshot of this flow
     * that names it, returning the pairs whose baseline changed (RST-7, D152).
     *
     * <p>The one change to a pair's links baseline that is not the composition of
     * an applied change (the caveat D152 puts on D151): the record the target
     * named on the lost side is gone, and a baseline still naming it would read
     * the surviving side's link as agreed rather than as an addition the
     * comparison has to carry once the target has a number again (LINK-21).
     *
     * <p>One statement for the flow, under its lock and once per restore. A field
     * that named only the target is kept, empty — an established empty set, which
     * is what the side it pointed from now holds. A pair whose links were never
     * written has nothing to change and is not touched.
     */
    public List<UUID> withdrawLinkTarget(DSLContext dsl, UUID flowId, UUID target) {
        Objects.requireNonNull(dsl, "dsl");
        String id = target.toString();
        Field<JSONB> withoutTarget = DSL.field(
                "(select jsonb_object_agg(e.key, coalesce("
                        + "(select jsonb_agg(t) from jsonb_array_elements(e.value) t where t #>> '{}' <> {0}),"
                        + " '[]'::jsonb)) from jsonb_each({1}) e)",
                JSONB.class, DSL.val(id), ENTITY_PAIR.LINKS);
        Condition namesTarget = DSL.condition(
                "exists (select 1 from jsonb_each({0}) e, jsonb_array_elements_text(e.value) t where t = {1})",
                ENTITY_PAIR.LINKS, DSL.val(id));
        return dsl.update(ENTITY_PAIR)
                .set(ENTITY_PAIR.LINKS, withoutTarget)
                .where(ENTITY_PAIR.FLOW_ID.eq(flowId))
                .and(ENTITY_PAIR.ID.ne(target))
                .and(ENTITY_PAIR.LINKS.isNotNull())
                .and(namesTarget)
                .returning(ENTITY_PAIR.ID)
                .fetch(ENTITY_PAIR.ID);
    }

    /**
     * Records that the pass creating permitted pairs could not read this
     * pair's source record, which sends the pair to the back of
     * {@link #awaitingPermittedCreation}. It orders and nothing else: the pair
     * keeps its permit and its state (IL-21, CONN-23).
     */
    public void recordRetryUnread(DSLContext dsl, UUID pairId, Instant at) {
        Objects.requireNonNull(dsl, "dsl");
        dsl.update(ENTITY_PAIR)
                .set(ENTITY_PAIR.CREATE_RETRY_UNREAD_AT, atUtc(at))
                .where(ENTITY_PAIR.ID.eq(pairId))
                .and(ENTITY_PAIR.CREATE_PERMITTED_AT.isNotNull())
                .execute();
    }

    /**
     * Since when this pair may have a {@code create} issued for it, or empty if
     * it may not — a {@code create} was issued and its outcome is unknown, or
     * its counterpart has been recorded (PAIR-25).
     */
    public Optional<Instant> createPermittedAt(DSLContext dsl, UUID pairId) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.select(ENTITY_PAIR.CREATE_PERMITTED_AT)
                .from(ENTITY_PAIR)
                .where(ENTITY_PAIR.ID.eq(pairId))
                .fetchOptional()
                .map(row -> row.value1())
                .map(OffsetDateTime::toInstant);
    }

    /**
     * Owes a pass through the applying half to {@code side} of these pairs —
     * both sides where {@code side} is null — from {@code at} (PAIR-26, D150).
     *
     * <p>One statement over every pair, whatever their number: it makes no
     * external call, so it needs no share of a tick's budget. The states that
     * may owe are in the statement rather than at a caller — {@code SYNCED} and
     * {@code DEFERRED}; a pair in {@code PENDING} or {@code SKIPPED} has an
     * executor of its own, and a tombstone has nothing to read — and a standing
     * debt keeps its moment ({@code coalesce}), or every new decision would send
     * the pair to the back of the queue.
     *
     * @return how many pairs now owe
     */
    public int recordRereadOwed(DSLContext dsl, UUID flowId, Collection<UUID> pairIds, SideLabel side, Instant at) {
        Objects.requireNonNull(dsl, "dsl");
        if (pairIds.isEmpty()) {
            return 0;
        }
        OffsetDateTime owed = atUtc(at);
        var update = dsl.update(ENTITY_PAIR);
        var set = side == SideLabel.B
                ? update.set(ENTITY_PAIR.REREAD_OWED_B, DSL.coalesce(ENTITY_PAIR.REREAD_OWED_B, DSL.val(owed)))
                : update.set(ENTITY_PAIR.REREAD_OWED_A, DSL.coalesce(ENTITY_PAIR.REREAD_OWED_A, DSL.val(owed)));
        if (side == null) {
            set = set.set(ENTITY_PAIR.REREAD_OWED_B, DSL.coalesce(ENTITY_PAIR.REREAD_OWED_B, DSL.val(owed)));
        }
        return set.where(ENTITY_PAIR.FLOW_ID.eq(flowId))
                .and(ENTITY_PAIR.ID.in(pairIds))
                .and(ENTITY_PAIR.STATE.in(PairState.SYNCED.name(), PairState.DEFERRED.name()))
                .execute();
    }

    /**
     * Owes {@code side} of one pair a re-read from {@code at}, moving a standing
     * debt forward rather than keeping its moment (LINK-14.3).
     *
     * <p>The one debt a pass owes <em>itself</em>: master's set names a record
     * with no pair yet, so nothing is decided on this delivery and the record,
     * behind the watermark, has to be read again on a later tick. Owed by the
     * delivery that is about to settle the pair's debt, it has to stand after
     * the moment that delivery read at — kept at its old moment, it would be
     * settled by the very delivery that found the wait still standing.
     */
    public int recordRereadOwedFrom(DSLContext dsl, UUID pairId, SideLabel side, Instant at) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.update(ENTITY_PAIR)
                .set(rereadColumn(side), atUtc(at))
                .where(ENTITY_PAIR.ID.eq(pairId))
                .and(ENTITY_PAIR.STATE.in(PairState.SYNCED.name(), PairState.DEFERRED.name()))
                .execute();
    }

    /** {@link PairLifecycle#oweRereadOfATombstone}: a debt on a pair in {@code DELETED} only. */
    public int recordRereadOwedOfATombstone(DSLContext dsl, UUID pairId, SideLabel side, Instant at) {
        Objects.requireNonNull(dsl, "dsl");
        Field<OffsetDateTime> column = rereadColumn(side);
        return dsl.update(ENTITY_PAIR)
                .set(column, DSL.coalesce(column, DSL.val(atUtc(at))))
                .where(ENTITY_PAIR.ID.eq(pairId))
                .and(ENTITY_PAIR.STATE.eq(PairState.DELETED.name()))
                .execute();
    }

    /**
     * Settles the debt of {@code side}, if the record was read no earlier than
     * the debt was set (CD-23.7, CD-23.8).
     *
     * <p>The condition is a property of the read and not of the order of a
     * tick's steps: a debt set after a record was read is not answered by that
     * read, however the steps are arranged. What spends a debt is an answer —
     * the record went through, or the read ended in an outcome that repeating
     * would not change — never an attempt (PAIR-26).
     *
     * @return whether a debt was settled
     */
    public boolean settleReread(DSLContext dsl, UUID pairId, SideLabel side, Instant readAt) {
        Objects.requireNonNull(dsl, "dsl");
        Field<OffsetDateTime> column = rereadColumn(side);
        return dsl.update(ENTITY_PAIR)
                .setNull(column)
                .where(ENTITY_PAIR.ID.eq(pairId))
                .and(column.le(atUtc(readAt)))
                .execute() > 0;
    }

    /**
     * Both sides' debts of one pair, in one statement — what the pair card
     * shows (INSP-16); a side that owes nothing is absent.
     */
    public Map<SideLabel, Instant> rereadsOwed(DSLContext dsl, UUID pairId) {
        Objects.requireNonNull(dsl, "dsl");
        Map<SideLabel, Instant> owed = new LinkedHashMap<>();
        dsl.select(ENTITY_PAIR.REREAD_OWED_A, ENTITY_PAIR.REREAD_OWED_B)
                .from(ENTITY_PAIR)
                .where(ENTITY_PAIR.ID.eq(pairId))
                .fetchOptional()
                .ifPresent(row -> {
                    if (row.value1() != null) {
                        owed.put(SideLabel.A, row.value1().toInstant());
                    }
                    if (row.value2() != null) {
                        owed.put(SideLabel.B, row.value2().toInstant());
                    }
                });
        return owed;
    }

    /** Since when {@code side} of this pair owes a re-read, or empty if it owes none (INSP-16). */
    public Optional<Instant> rereadOwed(DSLContext dsl, UUID pairId, SideLabel side) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.select(rereadColumn(side))
                .from(ENTITY_PAIR)
                .where(ENTITY_PAIR.ID.eq(pairId))
                .fetchOptional()
                .map(row -> row.value1())
                .map(OffsetDateTime::toInstant);
    }

    /**
     * The debts of this flow, oldest first — the pairs owing one of at most
     * {@code limit} of them (CD-23).
     *
     * <p>Bounded in the query, for the reason every queue read under a flow's
     * lock is: one decision over a large cause owes the whole of it, and the
     * reader gets through a few dozen per tick. A pair owing both sides gives
     * two debts, oldest first.
     */
    public List<OwedReread> owedRereads(DSLContext dsl, UUID flowId, int limit) {
        Objects.requireNonNull(dsl, "dsl");
        if (limit <= 0) {
            return List.of();
        }
        Field<OffsetDateTime> oldest = DSL.least(ENTITY_PAIR.REREAD_OWED_A, ENTITY_PAIR.REREAD_OWED_B);
        List<OwedReread> owed = new ArrayList<>();
        dsl.select(COLUMNS).select(ENTITY_PAIR.REREAD_OWED_A, ENTITY_PAIR.REREAD_OWED_B)
                .from(ENTITY_PAIR)
                .where(ENTITY_PAIR.FLOW_ID.eq(flowId))
                .and(ENTITY_PAIR.REREAD_OWED_A.isNotNull().or(ENTITY_PAIR.REREAD_OWED_B.isNotNull()))
                .orderBy(oldest, ENTITY_PAIR.ID)
                .limit(limit)
                .forEach(row -> owed.addAll(debtsOf(row)));
        return owed.stream()
                .sorted(java.util.Comparator.comparing(OwedReread::owedSince))
                .limit(limit)
                .toList();
    }

    /**
     * Every debt of this flow — for a tick that settles them as records pass
     * through, and reads them once rather than per record (CD-23.7). In a flow
     * nobody decided anything about it is empty, and the test it feeds is free.
     */
    public List<OwedReread> allOwedRereads(DSLContext dsl, UUID flowId) {
        Objects.requireNonNull(dsl, "dsl");
        List<OwedReread> owed = new ArrayList<>();
        dsl.select(COLUMNS).select(ENTITY_PAIR.REREAD_OWED_A, ENTITY_PAIR.REREAD_OWED_B)
                .from(ENTITY_PAIR)
                .where(ENTITY_PAIR.FLOW_ID.eq(flowId))
                .and(ENTITY_PAIR.REREAD_OWED_A.isNotNull().or(ENTITY_PAIR.REREAD_OWED_B.isNotNull()))
                .forEach(row -> owed.addAll(debtsOf(row)));
        return List.copyOf(owed);
    }

    private static List<OwedReread> debtsOf(Record row) {
        EntityPair pair = toPair(row);
        List<OwedReread> debts = new ArrayList<>(2);
        OffsetDateTime a = row.get(ENTITY_PAIR.REREAD_OWED_A);
        OffsetDateTime b = row.get(ENTITY_PAIR.REREAD_OWED_B);
        if (a != null) {
            debts.add(new OwedReread(pair, SideLabel.A, a.toInstant()));
        }
        if (b != null) {
            debts.add(new OwedReread(pair, SideLabel.B, b.toInstant()));
        }
        return debts;
    }

    private static Field<OffsetDateTime> rereadColumn(SideLabel side) {
        Objects.requireNonNull(side, "side");
        return side == SideLabel.A ? ENTITY_PAIR.REREAD_OWED_A : ENTITY_PAIR.REREAD_OWED_B;
    }

    private static Field<OffsetDateTime> observedChangeColumn(SideLabel side) {
        Objects.requireNonNull(side, "side");
        return side == SideLabel.A ? ENTITY_PAIR.OBSERVED_CHANGE_A : ENTITY_PAIR.OBSERVED_CHANGE_B;
    }

    /**
     * The pair of this flow and selection that names {@code externalId} on
     * {@code side}, if any.
     *
     * <p>At most one, which is F13's 1:1 identity read back rather than a
     * separate guarantee: the per-side unique index is what makes this a
     * lookup instead of a scan.
     */
    public Optional<EntityPair> findBySideId(
            DSLContext dsl, UUID flowId, String selection, SideLabel side, String externalId) {

        Objects.requireNonNull(externalId, "externalId");
        return dsl.select(COLUMNS).from(ENTITY_PAIR)
                .where(ENTITY_PAIR.FLOW_ID.eq(flowId))
                .and(ENTITY_PAIR.SELECTION.eq(selection))
                .and(sideColumn(side).eq(externalId))
                .fetchOptional()
                .map(EntityPairRepository::toPair);
    }

    /**
     * The pairs of this flow naming any of {@code externalIds} on {@code side},
     * whatever selection they belong to, keyed by the id they were asked for.
     *
     * <p>Without the selection, because the caller — link resolution — no
     * longer knows one: a link field declares the cardinality of its targets and
     * not their type, so that a parent may be a record of any type the flow
     * carries. What makes an identifier enough to select a record is an
     * assumption about the systems the platform synchronizes, not something this
     * table enforces (D-U2).
     *
     * <p>So the answer is a <em>list</em> per id, and a caller that finds two
     * has met a system where the assumption does not hold. Reporting that is
     * theirs (D-U3): a repository that returned one of the two would resolve a
     * link to an arbitrary record and leave nothing to notice.
     *
     * <p>One statement for the whole set rather than {@link #findBySideId} per
     * id. The caller asks about every target of every link field of an entity —
     * a point lookup each turns one attachment pass over a page into thousands
     * of round trips held under the flow's advisory lock (D34).
     *
     * <p><b>Derived from the deployment-wide answer rather than asked for on
     * its own</b>, since {@code link-change-propagation}: the caller needs both
     * halves of that answer and one statement is what D34 is worth here. The
     * index it goes by is therefore {@code entity_pair_lookup_a}/{@code _b}
     * (V24) and no longer {@code entity_pair_target_a}/{@code _b} (V12), which
     * this path was the only reader of — left in place rather than dropped,
     * because dropping an index is a migration of its own and this one costs
     * only its writes.
     *
     * <p>An id no pair names is simply absent from the answer; the caller
     * distinguishes "no pair" from "a pair naming no counterpart" itself.
     */
    public Map<String, List<EntityPair>> findAllBySideIds(
            DSLContext dsl, UUID flowId, SideLabel side, Collection<String> externalIds) {

        Map<String, List<EntityPair>> everywhere = findAllBySideIdsAcrossFlows(dsl, side, externalIds);
        Map<String, List<EntityPair>> mine = new LinkedHashMap<>();
        everywhere.forEach((externalId, claimants) -> {
            List<EntityPair> ours = claimants.stream()
                    .filter(pair -> pair.identity().flowId().equals(flowId))
                    .toList();
            if (!ours.isEmpty()) {
                mine.put(externalId, ours);
            }
        });
        return mine;
    }

    /**
     * The same, across every flow of this deployment — because "this flow does
     * not pair the target" has two causes that lead to opposite actions
     * (LINK-21, LINK-23).
     *
     * <p>Either the target has not been loaded yet, and the wait ends when it
     * is (F11, D28); or another flow pairs it perfectly well, and no amount of
     * waiting will ever produce a pair of <em>this</em> flow for it — a pair
     * deferred on that would sit until the TTL and go to {@code ERROR} (D30),
     * stopping a record from synchronizing at all over a link this flow does
     * not carry.
     *
     * <p><b>One statement, and that is why the flow-scoped answer is derived
     * from this one rather than asked for separately.</b> The caller runs this
     * for every row of an attachment pass while holding the flow's advisory
     * lock: a second statement for the unresolved remainder is a second round
     * trip per entity, on the path where D34 already costs the most.
     *
     * <p>Goes by {@code entity_pair_lookup_a}/{@code _b} (V24) — the
     * deployment-wide indexes {@code pair-inspection} added so that a search
     * could start from a record's identifier rather than from a flow. No index
     * of its own is needed, and none should be added.
     *
     * <p><b>What it assumes, and the platform does not check.</b> An identifier
     * is compared across flows on the same side <em>label</em>, and a label
     * belongs to the flow (D79): two flows may legitimately put different
     * connectors under {@code B}, and then one system's {@code 42} and
     * another's {@code 42} meet here as the same record. Every flow in this
     * repository spans the same pair of systems under the same labels, which is
     * what makes the comparison meaningful; a deployment that mixes pairs would
     * see a link reported as another flow's where it is merely unloaded.
     */
    public Map<String, List<EntityPair>> findAllBySideIdsAcrossFlows(
            DSLContext dsl, SideLabel side, Collection<String> externalIds) {

        Objects.requireNonNull(externalIds, "externalIds");
        if (externalIds.isEmpty()) {
            return Map.of();
        }
        TableField<?, String> column = sideColumn(side);
        Map<String, List<EntityPair>> found = new LinkedHashMap<>();
        dsl.select(COLUMNS).from(ENTITY_PAIR)
                .where(column.in(externalIds))
                .orderBy(ENTITY_PAIR.SELECTION, ENTITY_PAIR.ID)
                .fetch()
                .forEach(record -> found
                        .computeIfAbsent(record.get(column), ignored -> new ArrayList<>())
                        .add(toPair(record)));
        return found;
    }

    /**
     * Whether this flow has any pair of {@code selection} in {@code state}.
     *
     * <p>A predicate rather than {@link #findByState} filtered in memory: the
     * caller asking it — "is this selection's load finished" — is asked per
     * selection per poll, and the list form drags back every deferred pair of
     * every selection of the flow to answer a boolean.
     */
    public boolean existsByState(DSLContext dsl, UUID flowId, String selection, PairState state) {
        return dsl.fetchExists(
                dsl.selectOne().from(ENTITY_PAIR)
                        .where(ENTITY_PAIR.FLOW_ID.eq(flowId))
                        .and(ENTITY_PAIR.SELECTION.eq(selection))
                        .and(ENTITY_PAIR.STATE.eq(state.name())));
    }

    /**
     * Whether this flow has any pair at all, in any state and any selection.
     *
     * <p>The one question {@code flow-admin-api} asks of this table (FAPI-9):
     * a flow behind which a single pair stands cannot be deleted, because
     * {@code entity_pair} is the only record of what is paired with what and
     * nothing can rebuild it from the two systems (F13). Asked as an existence
     * check rather than by listing pairs, so the answer costs the same for a
     * flow with one pair and a flow with a million.
     */
    public boolean existsForFlow(DSLContext dsl, UUID flowId) {
        return dsl.fetchExists(
                dsl.selectOne().from(ENTITY_PAIR).where(ENTITY_PAIR.FLOW_ID.eq(flowId)));
    }

    /**
     * Records which record the pair's counterpart turned out to be, on a side
     * that names none yet.
     *
     * <p>Not a transition: the pair stays in the state it is in. This closes
     * the gap a creation opens — the pair is written before the counterpart is
     * created, so that an interruption between the two leaves a pair naming a
     * created-or-not counterpart rather than an entity no pair names (F13).
     *
     * @throws IllegalStateException       if that side already names a record —
     *         a pair silently changing which record it is about is worse than a
     *         failed write
     * @throws DuplicateEntityPairException if another pair of this flow and
     *         selection already names that record (F13)
     * @throws UnknownEntityPairException  if no such pair exists
     */
    public EntityPair recordCounterpart(DSLContext dsl, UUID pairId, SideLabel side, String externalId) {
        Objects.requireNonNull(externalId, "externalId");
        EntityPair pair = find(dsl, pairId).orElseThrow(() -> new UnknownEntityPairException(pairId));
        String named = pair.identity().idOn(side);
        if (named != null) {
            throw new IllegalStateException(
                    "Pair " + pairId + " already names '" + named + "' on side " + side
                            + "; recording '" + externalId + "' would change which record it is about");
        }

        try {
            return dsl.update(ENTITY_PAIR)
                    .set(sideColumn(side), externalId)
                    // The creation path took the permit away before issuing
                    // the create; cleared here too, because a pair naming its
                    // counterpart may never carry one (PAIR-25.3).
                    .setNull(ENTITY_PAIR.CREATE_PERMITTED_AT)
                    .setNull(ENTITY_PAIR.CREATE_RETRY_UNREAD_AT)
                    .where(ENTITY_PAIR.ID.eq(pairId))
                    .returning(COLUMNS)
                    .fetchOptional()
                    .map(EntityPairRepository::toPair)
                    .orElseThrow(() -> new UnknownEntityPairException(pairId));
        } catch (DataAccessException e) {
            if (UNIQUE_VIOLATION.equals(e.sqlState())) {
                throw new DuplicateEntityPairException(
                        side == SideLabel.A
                                ? new EntityPairIdentity(pair.identity().flowId(), pair.identity().selection(),
                                        externalId, pair.identity().externalIdB())
                                : new EntityPairIdentity(pair.identity().flowId(), pair.identity().selection(),
                                        pair.identity().externalIdA(), externalId),
                        e);
            }
            throw e;
        }
    }

    /**
     * Deletes a pair that was reserved for a creation which then never reached
     * the external system: still {@code PENDING}, and still naming only the
     * record it was created for.
     *
     * <p>The one deletion of an {@code entity_pair} row there is, and
     * deliberately not a state transition — the pair never came to stand for
     * anything, so D12 has nothing to say about it. The two conditions are in
     * the statement rather than checked before it: a pair that has moved state
     * or gained a counterpart in the meantime is a pair something else owns,
     * and deleting it would take a real counterpart's identity with it.
     *
     * @return whether a row was deleted
     */
    public boolean deleteReservation(DSLContext dsl, UUID pairId) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.deleteFrom(ENTITY_PAIR)
                .where(ENTITY_PAIR.ID.eq(pairId))
                .and(ENTITY_PAIR.STATE.eq(PairState.PENDING.name()))
                .and(ENTITY_PAIR.EXTERNAL_ID_A.isNull().or(ENTITY_PAIR.EXTERNAL_ID_B.isNull()))
                .execute() > 0;
    }

    /**
     * The flow's tombstones whose retention has run out — a pair in
     * {@code DELETED} that entered it before {@code cutoff} (D23, DEL-2).
     *
     * <p>Ordered oldest-first so a sweep that runs out of time takes the pairs
     * that have waited longest, and bounded by the caller, because the pass this
     * runs inside holds the flow's advisory lock throughout.
     */
    public List<EntityPair> expiredTombstones(
            DSLContext dsl, UUID flowId, Instant cutoff, int limit) {

        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(cutoff, "cutoff");
        return dsl.select(COLUMNS).from(ENTITY_PAIR)
                .where(ENTITY_PAIR.FLOW_ID.eq(flowId))
                .and(ENTITY_PAIR.STATE.eq(PairState.DELETED.name()))
                .and(ENTITY_PAIR.STATE_ENTERED_AT.lessThan(atUtc(cutoff)))
                .orderBy(ENTITY_PAIR.STATE_ENTERED_AT, ENTITY_PAIR.ID)
                .limit(limit)
                .fetch(EntityPairRepository::toPair);
    }

    /**
     * Cleans up one tombstone whose retention has run out (D23, DEL-2.2).
     *
     * <p><b>Not a transition, and deliberately so.</b> No state machine edge
     * deletes an {@code entity_pair} row — that invariant is this capability's
     * and is not weakened here — so the cleanup is a step of another
     * capability's lifecycle, reached outside the transition path. What it still
     * owes D34 is the flow's advisory lock, which it gets from running inside
     * the reconciliation pass and writing through that job's own context.
     *
     * <p>The state is in the statement rather than checked before it: a pair
     * that came back out of {@code DELETED} in the meantime — a restoration — is
     * a pair something else now owns, and deleting it would take a live record's
     * identity with it.
     *
     * <p><b>It takes the pair's incident rows with it, and that is a second,
     * unnamed way rows leave {@code sync_incident}.</b> {@code
     * sync_incident.pair_id} is declared {@code on delete cascade} (V18), so the
     * history an operator would have read about this deletion goes when the row
     * does — and an incident still <em>open</em> would stop being counted by the
     * threshold that stops a flow (OPS-11), silently. Two things keep that from
     * being a hole rather than a consequence: the reconciliation pass runs
     * {@code IncidentClosing} like every other job that moves a pair, so a pair
     * that becomes a tombstone has its incidents closed by the tick that made it
     * (OPS-9); and a tombstone lives out its retention — thirty days by default
     * — before this is reached at all. What is gone at the end of it is closed
     * history about a pair that no longer exists. A capability that needs that
     * history to outlive the pair owes a decision about where it lives, not a
     * second store (OPS-6.3).
     *
     * @return whether a row was deleted
     */
    public boolean deleteTombstone(DSLContext dsl, UUID pairId) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.deleteFrom(ENTITY_PAIR)
                .where(ENTITY_PAIR.ID.eq(pairId))
                .and(ENTITY_PAIR.STATE.eq(PairState.DELETED.name()))
                .execute() > 0;
    }

    private static TableField<?, String> sideColumn(SideLabel side) {
        return side == SideLabel.A ? ENTITY_PAIR.EXTERNAL_ID_A : ENTITY_PAIR.EXTERNAL_ID_B;
    }

    private static OffsetDateTime atUtc(Instant at) {
        return Objects.requireNonNull(at, "at").atOffset(ZoneOffset.UTC);
    }

    private static EntityPair toPair(Record record) {
        String deferredFrom = record.get(ENTITY_PAIR.DEFERRED_FROM);
        return new EntityPair(
                record.get(ENTITY_PAIR.ID),
                new EntityPairIdentity(
                        record.get(ENTITY_PAIR.FLOW_ID),
                        record.get(ENTITY_PAIR.SELECTION),
                        record.get(ENTITY_PAIR.EXTERNAL_ID_A),
                        record.get(ENTITY_PAIR.EXTERNAL_ID_B)),
                PairState.valueOf(record.get(ENTITY_PAIR.STATE)),
                deferredFrom == null ? null : PairState.valueOf(deferredFrom),
                record.get(ENTITY_PAIR.STATE_ENTERED_AT).toInstant(),
                record.get(ENTITY_PAIR.SKIP_CONFIG_VERSION));
    }
}
