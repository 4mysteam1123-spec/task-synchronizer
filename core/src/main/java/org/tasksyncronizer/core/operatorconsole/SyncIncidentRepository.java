package org.tasksyncronizer.core.operatorconsole;

import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.JSONB;
import org.jooq.Record;
import org.jooq.impl.DSL;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.pair.PairState;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.tasksyncronizer.core.jooq.tables.EntityPair.ENTITY_PAIR;
import static org.tasksyncronizer.core.jooq.tables.SyncIncident.SYNC_INCIDENT;

/**
 * Reads and writes {@code sync_incident} — the one operator-facing record of
 * work that stuck (D67, OPS-2).
 *
 * <p>Takes the {@link DSLContext} it is handed and holds none of its own, for
 * the reason every writer of a flow's rows does: the context a
 * {@link org.tasksyncronizer.core.orchestration.FlowJobHandler} is given is the
 * connection holding that flow's advisory lock, and a write issued over any
 * other connection is outside it (D34).
 */
public final class SyncIncidentRepository {

    /**
     * Records one firing of a cause: a new row the first time, and a bump of
     * the count and the last-seen time every time after (OPS-4).
     *
     * <p>One statement, with no read before the write. A read-then-write would
     * be two round trips per refusal on a path that fires once per record per
     * tick per retry — which is the volume this table's whole shape is arranged
     * against.
     *
     * <p>The conflict target is chosen by level rather than by an expression
     * over the pair column: an incident with no pair collides with nothing
     * under a plain unique index, because Postgres treats nulls as distinct, so
     * the two levels have an index each and this picks the one that applies.
     */
    public void raise(DSLContext dsl, RaisedIncident incident, Instant at) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(incident, "incident");
        Objects.requireNonNull(at, "at");

        OffsetDateTime seenAt = atUtc(at);
        var insert = dsl.insertInto(SYNC_INCIDENT)
                .set(SYNC_INCIDENT.ID, UUID.randomUUID())
                .set(SYNC_INCIDENT.FLOW_ID, incident.flowId())
                .set(SYNC_INCIDENT.SELECTION, incident.selection())
                .set(SYNC_INCIDENT.PAIR_ID, incident.pairId())
                .set(SYNC_INCIDENT.SIDE, incident.side() == null ? null : incident.side().name())
                .set(SYNC_INCIDENT.EXTERNAL_ID_A, incident.externalIdA())
                .set(SYNC_INCIDENT.EXTERNAL_ID_B, incident.externalIdB())
                .set(SYNC_INCIDENT.URL_A, incident.urlA())
                .set(SYNC_INCIDENT.URL_B, incident.urlB())
                .set(SYNC_INCIDENT.CLASSIFIER, incident.classifier().name())
                .set(SYNC_INCIDENT.CAUSE_DETAIL, JSONB.valueOf(incident.detail().canonicalJson()))
                .set(SYNC_INCIDENT.CAUSE_FINGERPRINT, incident.detail().fingerprint())
                .set(SYNC_INCIDENT.OCCURRENCES, 1L)
                .set(SYNC_INCIDENT.FIRST_SEEN_AT, seenAt)
                .set(SYNC_INCIDENT.LAST_SEEN_AT, seenAt)
                .set(SYNC_INCIDENT.OPEN, true)
                .set(SYNC_INCIDENT.CONFIG_VERSION, incident.configVersion());

        var onConflict = incident.level() == IncidentLevel.PAIR
                ? insert.onConflict(SYNC_INCIDENT.FLOW_ID, SYNC_INCIDENT.PAIR_ID,
                        SYNC_INCIDENT.CLASSIFIER, SYNC_INCIDENT.CAUSE_FINGERPRINT)
                        .where(SYNC_INCIDENT.OPEN.isTrue().and(SYNC_INCIDENT.PAIR_ID.isNotNull()))
                : insert.onConflict(SYNC_INCIDENT.FLOW_ID,
                        SYNC_INCIDENT.CLASSIFIER, SYNC_INCIDENT.CAUSE_FINGERPRINT)
                        .where(SYNC_INCIDENT.OPEN.isTrue().and(SYNC_INCIDENT.PAIR_ID.isNull()));

        onConflict.doUpdate()
                .set(SYNC_INCIDENT.OCCURRENCES, SYNC_INCIDENT.OCCURRENCES.plus(1L))
                .set(SYNC_INCIDENT.LAST_SEEN_AT, seenAt)
                // The counterpart may have appeared, and the address with it,
                // since the row opened: a CREATE_UNCONFIRMED that an operator
                // then located is the case this is for. Never unset by a later
                // firing that happens not to carry one.
                .set(SYNC_INCIDENT.EXTERNAL_ID_A,
                        DSL.coalesce(DSL.val(incident.externalIdA()), SYNC_INCIDENT.EXTERNAL_ID_A))
                .set(SYNC_INCIDENT.EXTERNAL_ID_B,
                        DSL.coalesce(DSL.val(incident.externalIdB()), SYNC_INCIDENT.EXTERNAL_ID_B))
                .set(SYNC_INCIDENT.URL_A, DSL.coalesce(DSL.val(incident.urlA()), SYNC_INCIDENT.URL_A))
                .set(SYNC_INCIDENT.URL_B, DSL.coalesce(DSL.val(incident.urlB()), SYNC_INCIDENT.URL_B))
                // The version the cause was last seen under, so the pull
                // (OPS-10) compares against the latest firing rather than
                // against the one that opened the row months ago.
                .set(SYNC_INCIDENT.CONFIG_VERSION, incident.configVersion())
                .execute();
    }

    /** Every open incident of one flow, most recently seen first. */
    public List<SyncIncident> open(DSLContext dsl, UUID flowId) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.select(SYNC_INCIDENT.fields())
                .from(SYNC_INCIDENT)
                .where(SYNC_INCIDENT.FLOW_ID.eq(flowId))
                .and(SYNC_INCIDENT.OPEN.isTrue())
                .orderBy(SYNC_INCIDENT.LAST_SEEN_AT.desc())
                .fetch(SyncIncidentRepository::toIncident);
    }

    /**
     * The open pair-level incidents of these causes — for a job that closes its
     * own causes itself (LINK-33, CMT-10) and reads them once per execution
     * rather than once per pair it carries.
     *
     * <p>Narrowed to the causes rather than {@link #open} filtered in memory:
     * a flow with a thousand open field incidents would otherwise hydrate all of
     * them on every tick of a job that can close none.
     */
    public List<SyncIncident> openOf(
            DSLContext dsl, UUID flowId, Collection<IncidentClassifier> classifiers) {

        Objects.requireNonNull(dsl, "dsl");
        if (classifiers.isEmpty()) {
            return List.of();
        }
        return dsl.select(SYNC_INCIDENT.fields())
                .from(SYNC_INCIDENT)
                .where(SYNC_INCIDENT.FLOW_ID.eq(flowId))
                .and(SYNC_INCIDENT.OPEN.isTrue())
                .and(SYNC_INCIDENT.PAIR_ID.isNotNull())
                .and(SYNC_INCIDENT.CLASSIFIER.in(classifiers.stream().map(IncidentClassifier::name).toList()))
                .fetch(SyncIncidentRepository::toIncident);
    }

    /**
     * Open incidents this flow raised under a configuration version other than
     * the one it is running now — the pull's queue (OPS-10).
     *
     * <p>The bound reaches the query rather than the loop. A rule written to
     * hold back a whole category holds back a whole category, so an unbounded
     * select hydrates the flow's entire open population on every tick, under
     * the advisory lock the backfill is competing for. The same lesson the
     * suppressed-pair sweep already paid for.
     *
     * <p>Oldest first, so that a flow with more of them than one tick can take
     * makes progress through them rather than re-offering the same head.
     */
    public List<SyncIncident> openRaisedUnderAnotherVersion(
            DSLContext dsl, UUID flowId, long runningVersion, int limit) {

        Objects.requireNonNull(dsl, "dsl");
        if (limit <= 0) {
            return List.of();
        }
        return dsl.select(SYNC_INCIDENT.fields())
                .from(SYNC_INCIDENT)
                .where(SYNC_INCIDENT.FLOW_ID.eq(flowId))
                .and(SYNC_INCIDENT.OPEN.isTrue())
                .and(SYNC_INCIDENT.CONFIG_VERSION.ne(runningVersion))
                // Out in the query itself (OPS-26): offered and not stamped, such
                // a cause would eat the pull's budget every tick; stamped, it
                // would read as reviewed when nothing could be done about it. A
                // restore's report is out for the other reason: an edit of the
                // document is not somebody reading it (RST-9, OPS-10.11).
                .and(SYNC_INCIDENT.CLASSIFIER.notIn(IncidentClassifier.notOfferedByThePull()))
                .orderBy(SYNC_INCIDENT.FIRST_SEEN_AT.asc(), SYNC_INCIDENT.ID.asc())
                .limit(limit)
                .fetch(SyncIncidentRepository::toIncident);
    }

    /**
     * The open incidents of this flow standing on the same cause as
     * {@code incident} — same classifier, same cause detail — whose pair is
     * stuck in {@code ERROR} or {@code NEEDS_ATTENTION}, and so has to pass the
     * retry's entry point one at a time (PAIR-24).
     *
     * <p>Not «everything the cause holds»: a cause need not stop its pairs at
     * all — an unmapped value drops out of the canon and the pair stays in
     * {@code SYNCED} — and a verdict owes those a re-read by
     * {@link #openPairsOfTheCause}, in one statement and without a bound. What
     * the state is still good for is this: a pair put back to work drops out,
     * so a cause spanning more stuck pairs than one tick can take finishes on
     * the next page rather than re-reading the same head for ever.
     *
     * <p>Bounded, because a cause can hold the whole population of a flow and
     * this runs under its advisory lock. A caller that gets back as many rows as
     * it asked for has to assume there are more, and come back next tick.
     */
    public List<SyncIncident> openOnTheSameCauseInStuckPairs(
            DSLContext dsl, SyncIncident incident, int limit) {

        Objects.requireNonNull(dsl, "dsl");
        if (limit <= 0) {
            return List.of();
        }
        return dsl.select(SYNC_INCIDENT.fields())
                .from(SYNC_INCIDENT)
                .where(sameCauseAs(incident))
                .and(DSL.exists(dsl.selectOne()
                        .from(ENTITY_PAIR)
                        .where(ENTITY_PAIR.ID.eq(SYNC_INCIDENT.PAIR_ID))
                        .and(ENTITY_PAIR.STATE.in(
                                PairState.ERROR.name(), PairState.NEEDS_ATTENTION.name()))))
                .orderBy(SYNC_INCIDENT.FIRST_SEEN_AT.asc(), SYNC_INCIDENT.ID.asc())
                .limit(limit)
                .fetch(SyncIncidentRepository::toIncident);
    }

    /**
     * Every pair the same cause as {@code incident} holds open in this flow,
     * with the side each of its incidents names — what a verdict owes a re-read
     * to (OPS-10, D150).
     *
     * <p>By cause and not by state: the pair a cause holds may stand in
     * {@code SYNCED}. Two columns per row rather than the incidents themselves,
     * because it is unbounded — owing is one statement and no external call —
     * and a cause of eight hundred pairs is eight hundred details nobody reads.
     */
    public List<PairOfACause> openPairsOfTheCause(DSLContext dsl, SyncIncident incident) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.select(SYNC_INCIDENT.PAIR_ID, SYNC_INCIDENT.SIDE)
                .from(SYNC_INCIDENT)
                .where(sameCauseAs(incident))
                .and(SYNC_INCIDENT.PAIR_ID.isNotNull())
                .fetch(row -> new PairOfACause(
                        row.value1(), row.value2() == null ? null : SideLabel.valueOf(row.value2())));
    }

    /**
     * One pair a cause holds, and the side its incident names — null for an
     * incident that names none.
     */
    public record PairOfACause(UUID pairId, SideLabel side) {
    }

    private static Condition sameCauseAs(SyncIncident incident) {
        return SYNC_INCIDENT.FLOW_ID.eq(incident.flowId())
                .and(SYNC_INCIDENT.OPEN.isTrue())
                .and(SYNC_INCIDENT.CLASSIFIER.eq(incident.classifier().name()))
                .and(SYNC_INCIDENT.CAUSE_FINGERPRINT.eq(incident.detail().fingerprint()));
    }

    /**
     * The pairs of this flow held by an open incident of {@code classifier} that
     * no applied decision has yet answered.
     *
     * <p>Here rather than in the capability that asks, for the reason every
     * other read of this table is: there is one incident store and one class
     * that reaches it (OPS-6.3), so that "what is open" has one answer and a
     * second query cannot drift into a second one. What the caller does with the
     * answer is its own — the first of them is rebasing, which must leave a pair
     * stopped in the middle of a per-revision replay exactly where it is (D116).
     *
     * <p><b>A decision releases the pair only once it has been applied, and only
     * until the cause fires again.</b> Both halves of that are load-bearing, and
     * the earlier reading — any {@code resolution} row at all — got each of them
     * wrong in the dangerous direction.
     *
     * <p>An <em>accepted</em> decision is an intention: what puts the pair back
     * to work is the tick that applies it (OPS-8), and a stopped flow has no
     * ticks at all. Between the two, {@code last_applied_revision} has not moved
     * and the pair still holds its unplayed remainder — so a pass reading the
     * row as an answer would realign a snapshot over a history that is half
     * carried, which is the second route to losing D111 that this query exists
     * to close.
     *
     * <p>And a decision is an answer to the firing it was written for. {@code
     * raise} reuses the open row for a repeat of the same cause (OPS-4), so a
     * replay that blocks again after a {@code RETRY_CAUSE} bumps a row that
     * already has a decision on it: read as "decided", that pair would be
     * invisible to the hold for ever. Compared against {@code last_seen_at}, the
     * repeat re-holds it, and the operator's next decision releases it again.
     *
     * <p><b>And a {@code RETRY_CAUSE} answers the cause, not the row</b>
     * (OPS-10.4). The row is per pair (OPS-4.2) and the decision names one of
     * them, so read per row the operator's one press released one record of
     * the eight hundred a refused right held. The poll tick's fan-out cannot
     * make up for it here: it puts back to work pairs stuck in {@code ERROR} or
     * {@code NEEDS_ATTENTION}, and a job that moves no pair state holds its
     * pairs in {@code SYNCED}. {@code SKIP_REVISION} stays about its own row —
     * it names one revision of one record's history.
     */
    public List<UUID> pairsWithAnUndecidedIncident(
            DSLContext dsl, UUID flowId, IncidentClassifier classifier) {

        Objects.requireNonNull(classifier, "classifier");
        return undecided(dsl, flowId, List.of(classifier)).stream()
                .map(SyncIncident::pairId)
                .toList();
    }

    /**
     * The same over several causes at once, in one statement (LINK-33.2).
     *
     * <p>One query rather than one per cause, because the caller asks this once
     * per execution and then decides in memory: a job that asked per pair would
     * be reading this table at the volume the table's whole shape is arranged
     * against.
     */
    public Set<UUID> pairsWithAnUndecidedIncident(
            DSLContext dsl, UUID flowId, Collection<IncidentClassifier> classifiers) {

        return Set.copyOf(undecided(dsl, flowId, classifiers).stream()
                .map(SyncIncident::pairId)
                .toList());
    }

    /**
     * The incidents behind {@link #pairsWithAnUndecidedIncident} themselves —
     * for a caller whose hold is narrower than a pair.
     *
     * <p>The comment job is the first: a side that refused to be read is not
     * read again until somebody decides (CMT-10), while the opposite side of the
     * same pair still is, and only the incident says which side it is about.
     * The same statement as the pair-level reading, so that the two can never
     * disagree about what «undecided» means.
     */
    public List<SyncIncident> undecided(
            DSLContext dsl, UUID flowId, Collection<IncidentClassifier> classifiers) {

        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(flowId, "flowId");
        if (classifiers.isEmpty()) {
            return List.of();
        }
        List<String> names = classifiers.stream().map(IncidentClassifier::name).toList();
        return dsl.select(SYNC_INCIDENT.fields())
                .from(SYNC_INCIDENT)
                .where(SYNC_INCIDENT.FLOW_ID.eq(flowId))
                .and(SYNC_INCIDENT.CLASSIFIER.in(names))
                .and(SYNC_INCIDENT.OPEN.isTrue())
                .and(SYNC_INCIDENT.PAIR_ID.isNotNull())
                .and(answeredByNoAppliedDecision())
                .fetch(SyncIncidentRepository::toIncident);
    }

    /**
     * No decision applied after this row last fired answers it — neither one
     * written against the row itself, nor a {@code RETRY_CAUSE} written against
     * any row of the same cause (OPS-10.4).
     *
     * <p>The condition itself lives in the database, as
     * {@code sync_incident_is_decided} (V40), and not here: the summary by
     * cause counts the pairs that fired again after a decision by the same rule
     * (OPS-23), and two spellings of «decided» — one in Java, one in a view —
     * would part company on the first edit to either, in silence.
     */
    private static Condition answeredByNoAppliedDecision() {
        return DSL.condition("not sync_incident_is_decided({0}, {1}, {2}, {3}, {4})",
                SYNC_INCIDENT.FLOW_ID, SYNC_INCIDENT.ID, SYNC_INCIDENT.CLASSIFIER,
                SYNC_INCIDENT.CAUSE_FINGERPRINT, SYNC_INCIDENT.LAST_SEEN_AT);
    }

    /**
     * Records that this incident has now been considered under
     * {@code runningVersion}, so the next tick's query passes over it (OPS-10).
     *
     * <p>The stamp does not claim the cause is gone — the incident's own open
     * flag says that. It claims the tick reached a verdict, which is what stops
     * the queue being re-read for ever. An incident the tick could <em>not</em>
     * reach a verdict on is deliberately left unstamped, so the next tick offers
     * it again (OPS-10.3).
     */
    public void stampConsideredUnder(DSLContext dsl, UUID incidentId, long runningVersion) {
        Objects.requireNonNull(dsl, "dsl");
        dsl.update(SYNC_INCIDENT)
                .set(SYNC_INCIDENT.CONFIG_VERSION, runningVersion)
                .where(SYNC_INCIDENT.ID.eq(incidentId))
                .execute();
    }

    /**
     * The open cause of this flow that holds the most distinct pairs, if any.
     *
     * <p>What the threshold reads (OPS-11). Grouped by cause rather than
     * counted whole: a flow with a hundred unrelated single-pair incidents is
     * not stuck on anything, whereas one cause holding a hundred pairs is a
     * flow doing the same futile thing to every record it touches.
     *
     * <p>Counted over the <em>open</em> rows alone, which is what makes a closed
     * cause stop counting without anything having to reset a total.
     */
    public Optional<OpenCause> worstOpenCause(DSLContext dsl, UUID flowId) {
        Objects.requireNonNull(dsl, "dsl");
        Field<Integer> pairs = DSL.countDistinct(SYNC_INCIDENT.PAIR_ID).as("pairs");
        return dsl.select(SYNC_INCIDENT.CLASSIFIER, SYNC_INCIDENT.CAUSE_FINGERPRINT, pairs)
                .from(SYNC_INCIDENT)
                .where(SYNC_INCIDENT.FLOW_ID.eq(flowId))
                .and(SYNC_INCIDENT.OPEN.isTrue())
                .and(SYNC_INCIDENT.PAIR_ID.isNotNull())
                .groupBy(SYNC_INCIDENT.CLASSIFIER, SYNC_INCIDENT.CAUSE_FINGERPRINT)
                .orderBy(pairs.desc())
                .limit(1)
                .fetchOptional()
                .map(row -> new OpenCause(
                        IncidentClassifier.valueOf(row.get(SYNC_INCIDENT.CLASSIFIER)),
                        row.get(SYNC_INCIDENT.CAUSE_FINGERPRINT),
                        row.get(pairs)));
    }

    /**
     * The flow's oldest open incident that belongs to no record (OPS-3).
     *
     * <p>Oldest rather than newest, so that an operator reading the reason for a
     * stop is pointed at the refusal that started it rather than at whichever
     * one happened last.
     */
    public Optional<SyncIncident> oldestOpenFlowLevel(DSLContext dsl, UUID flowId) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.select(SYNC_INCIDENT.fields())
                .from(SYNC_INCIDENT)
                .where(SYNC_INCIDENT.FLOW_ID.eq(flowId))
                .and(SYNC_INCIDENT.OPEN.isTrue())
                .and(SYNC_INCIDENT.PAIR_ID.isNull())
                .orderBy(SYNC_INCIDENT.FIRST_SEEN_AT.asc(), SYNC_INCIDENT.ID.asc())
                .limit(1)
                .fetchOptional()
                .map(SyncIncidentRepository::toIncident);
    }

    /**
     * One cause of a flow and how many of its pairs are stuck on it.
     *
     * @param fingerprint the hash of the canonical cause detail — the half of
     *                    the idempotency key that distinguishes two causes of
     *                    one classifier
     */
    public record OpenCause(IncidentClassifier classifier, String fingerprint, int pairs) {
    }

    /**
     * Открытые инциденты, называющие эту запись на любой из двух сторон, — по
     * всему развёртыванию, без потока на входе (INSP-4).
     *
     * <p>Здесь, а не во второй читающей класс способности: хранилище инцидентов
     * одно, и словарь того, что считать открытым, тоже один (OPS-1). Второе
     * место, спрашивающее {@code sync_incident} своим запросом, — это второй
     * ответ на «что открыто», который разойдётся с этим на первой же правке.
     *
     * <p>Инцидент <b>уровня потока</b> этим путём не находится и не может: обе
     * колонки внешних идентификаторов у него пусты вместе с колонкой пары
     * (OPS-3). Это названное ограничение поиска (INSP-4.2), а не пробел, и
     * называет его вызывающий — здесь оно просто не выражено запросом.
     *
     * <p>Только открытые: индексы под этот поиск частичные по признаку
     * открытости, как и соседние.
     */
    public List<SyncIncident> openByExternalId(DSLContext dsl, String externalId) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(externalId, "externalId");
        return dsl.select(SYNC_INCIDENT.fields())
                .from(SYNC_INCIDENT)
                .where(SYNC_INCIDENT.OPEN.isTrue())
                .and(SYNC_INCIDENT.EXTERNAL_ID_A.eq(externalId)
                        .or(SYNC_INCIDENT.EXTERNAL_ID_B.eq(externalId)))
                .orderBy(SYNC_INCIDENT.FLOW_ID, SYNC_INCIDENT.LAST_SEEN_AT.desc())
                .fetch(SyncIncidentRepository::toIncident);
    }

    /** Открытые инциденты одной пары, новейшее первым (INSP-12). */
    public List<SyncIncident> openForPair(DSLContext dsl, UUID pairId) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.select(SYNC_INCIDENT.fields())
                .from(SYNC_INCIDENT)
                .where(SYNC_INCIDENT.PAIR_ID.eq(pairId))
                .and(SYNC_INCIDENT.OPEN.isTrue())
                .orderBy(SYNC_INCIDENT.LAST_SEEN_AT.desc())
                .fetch(SyncIncidentRepository::toIncident);
    }

    /**
     * Закрытые инциденты одной пары, новейшее первым — история, которую
     * карточка подаёт числом и раскрывает по требованию (INSP-12.1).
     *
     * <p>Отдельным чтением, а не частью сборки карточки: инцидент закрывается
     * успехом повторной обработки (OPS-9), поэтому закрытых у долго живущей
     * пары может быть много, и грузить их на каждое открытие карточки не за
     * что.
     */
    public List<SyncIncident> closedForPair(DSLContext dsl, UUID pairId) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.select(SYNC_INCIDENT.fields())
                .from(SYNC_INCIDENT)
                .where(SYNC_INCIDENT.PAIR_ID.eq(pairId))
                .and(SYNC_INCIDENT.OPEN.isFalse())
                .orderBy(SYNC_INCIDENT.LAST_SEEN_AT.desc())
                .fetch(SyncIncidentRepository::toIncident);
    }

    /** Сколько инцидентов этой пары закрыто — число, за которым стоит {@link #closedForPair}. */
    public int closedCountForPair(DSLContext dsl, UUID pairId) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.fetchCount(SYNC_INCIDENT,
                SYNC_INCIDENT.PAIR_ID.eq(pairId).and(SYNC_INCIDENT.OPEN.isFalse()));
    }

    /** One incident by id, open or closed. */
    public Optional<SyncIncident> find(DSLContext dsl, UUID id) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.select(SYNC_INCIDENT.fields())
                .from(SYNC_INCIDENT)
                .where(SYNC_INCIDENT.ID.eq(id))
                .fetchOptional()
                .map(SyncIncidentRepository::toIncident);
    }

    /**
     * The pairs this flow has open incidents against — read once per job
     * execution, so that closing costs a set membership test per processed
     * record instead of a query per record (OPS-9).
     *
     * <p>In the healthy case the set is empty and the test is free, which is
     * the whole reason the read is shaped this way round.
     */
    public List<UUID> pairsWithOpenIncidents(DSLContext dsl, UUID flowId) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.selectDistinct(SYNC_INCIDENT.PAIR_ID)
                .from(SYNC_INCIDENT)
                .where(SYNC_INCIDENT.FLOW_ID.eq(flowId))
                .and(SYNC_INCIDENT.OPEN.isTrue())
                .and(SYNC_INCIDENT.PAIR_ID.isNotNull())
                .fetch(SYNC_INCIDENT.PAIR_ID);
    }

    /**
     * Closes every open incident standing against these pairs, because the
     * pairs went through (OPS-9).
     *
     * <p>Closing on success rather than on the operator's insertion is what
     * keeps a failed fix legible: a re-evaluation that hit the same refusal
     * leaves the row open and moves its count, instead of closing one row and
     * opening a second under a new id, which an operator reads as a new problem
     * rather than as their own fix not having worked.
     *
     * <p><b>Except the causes a pair going through is no evidence about</b>
     * ({@link IncidentClassifier#notEvidencedByAPairGoingThrough()}). This
     * closes on one fact — the pair reached a healthy state — and a capability
     * that moves no pair state never puts its outcome there, so its causes
     * would be closed by an unrelated field change carried in the same tick.
     * The exception lives here rather than in the one caller so that a second
     * reader of «a pair went through» inherits it: written on the caller, the
     * rule would hold for the pass that has it and silently not for the next.
     *
     * <p><b>And except a cause that fired in this same job</b> (OPS-9). The
     * pass that raised it again is evidence the cause is alive, not that it was
     * fixed: a record in which one field did not resolve and another travelled
     * would close its incident in the tick that raised it, and the next delivery
     * would open a new row — the failed fix read as a new problem, which is
     * what closing on success exists to prevent — while the summary by cause
     * never saw that a decision did not work (OPS-23). Here beside the list
     * above, and required rather than defaulted, for the same reason the list
     * is here.
     *
     * @param jobStartedAt when the job doing the closing began; an incident
     *                     last seen at or after it fired in this job
     */
    public int closeFor(
            DSLContext dsl, UUID flowId, Collection<UUID> pairIds, Instant jobStartedAt, Instant at) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(jobStartedAt, "jobStartedAt");
        if (pairIds.isEmpty()) {
            return 0;
        }
        return close(dsl, SYNC_INCIDENT.FLOW_ID.eq(flowId)
                .and(SYNC_INCIDENT.PAIR_ID.in(pairIds))
                .and(SYNC_INCIDENT.LAST_SEEN_AT.lt(atUtc(jobStartedAt)))
                .and(SYNC_INCIDENT.CLASSIFIER.notIn(
                        IncidentClassifier.notEvidencedByAPairGoingThrough())), at);
    }

    /**
     * Closes one incident by id, because a verdict was reached on it and no
     * pair's success ever will be (OPS-3, OPS-9).
     *
     * <p><b>The one closing path that is not "a pair went through", and it
     * exists because for a flow-level incident there is no pair.</b>
     * {@link #closeFor} matches on {@code pair_id IN (…)}, which a row with a
     * null pair can never satisfy, so without this a flow-level incident stays
     * open for ever — and since {@link OpenCauseThreshold} stops a flow while
     * one is open, the first transient refusal would take the flow out of
     * service permanently: every start would be undone by the next tick, with
     * no way back through the API, the shell or the runbook.
     *
     * <p>It closes on a <em>verdict</em> and not on an operator's insertion:
     * what calls it is a tick applying an accepted decision under the flow's
     * lock (OPS-8), and if the cause is still live the same tick's failure
     * raises it again. That is what OPS-9 asks of a fix that did not work —
     * evidence, not a claim.
     */
    public int closeById(DSLContext dsl, UUID incidentId, Instant at) {
        Objects.requireNonNull(dsl, "dsl");
        return close(dsl, SYNC_INCIDENT.ID.eq(incidentId), at);
    }

    /**
     * Closes every open row of {@code incident}'s cause in its flow — same
     * classifier, same cause detail — because a verdict was reached on the
     * cause (RST-9.3, OPS-10).
     *
     * <p>For a cause only a person's reading closes ({@link
     * IncidentClassifier#closedByAVerdict()}): one press answers the cause, not
     * the row, as every {@code RETRY_CAUSE} does (OPS-10.2), and there is no
     * pair going through that would close the rest.
     */
    public int closeTheCause(DSLContext dsl, SyncIncident incident, Instant at) {
        Objects.requireNonNull(dsl, "dsl");
        return close(dsl, SYNC_INCIDENT.FLOW_ID.eq(incident.flowId())
                .and(SYNC_INCIDENT.CLASSIFIER.eq(incident.classifier().name()))
                .and(SYNC_INCIDENT.CAUSE_FINGERPRINT.eq(incident.detail().fingerprint())), at);
    }

    private int close(DSLContext dsl, Condition which, Instant at) {
        return dsl.update(SYNC_INCIDENT)
                .set(SYNC_INCIDENT.OPEN, false)
                .set(SYNC_INCIDENT.CLOSED_AT, atUtc(at))
                .where(which)
                .and(SYNC_INCIDENT.OPEN.isTrue())
                .execute();
    }

    private static OffsetDateTime atUtc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    private static SyncIncident toIncident(Record row) {
        IncidentClassifier classifier = IncidentClassifier.valueOf(row.get(SYNC_INCIDENT.CLASSIFIER));
        String side = row.get(SYNC_INCIDENT.SIDE);
        OffsetDateTime closedAt = row.get(SYNC_INCIDENT.CLOSED_AT);
        return new SyncIncident(
                row.get(SYNC_INCIDENT.ID),
                row.get(SYNC_INCIDENT.FLOW_ID),
                row.get(SYNC_INCIDENT.SELECTION),
                row.get(SYNC_INCIDENT.PAIR_ID),
                side == null ? null : SideLabel.valueOf(side),
                row.get(SYNC_INCIDENT.EXTERNAL_ID_A),
                row.get(SYNC_INCIDENT.EXTERNAL_ID_B),
                row.get(SYNC_INCIDENT.URL_A),
                row.get(SYNC_INCIDENT.URL_B),
                classifier,
                IncidentDetail.fromStoredJson(classifier, row.get(SYNC_INCIDENT.CAUSE_DETAIL).data()),
                row.get(SYNC_INCIDENT.OCCURRENCES),
                row.get(SYNC_INCIDENT.FIRST_SEEN_AT).toInstant(),
                row.get(SYNC_INCIDENT.LAST_SEEN_AT).toInstant(),
                row.get(SYNC_INCIDENT.OPEN),
                closedAt == null ? null : closedAt.toInstant(),
                row.get(SYNC_INCIDENT.CONFIG_VERSION));
    }
}
