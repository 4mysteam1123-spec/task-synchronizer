package org.tasksyncronizer.core.links;

import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.impl.DSL;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.pair.DeferredOperation;
import org.tasksyncronizer.core.pair.DeferredOperations;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import static org.tasksyncronizer.core.jooq.tables.EntityPair.ENTITY_PAIR;
import static org.tasksyncronizer.core.jooq.tables.PendingOperation.PENDING_OPERATION;

/**
 * The {@code pending_operation} table entity-pair-lifecycle's
 * {@link DeferredOperations} was written against (F11, D28).
 *
 * <p>Every method takes the caller's {@link DSLContext}, and none opens a
 * connection or a transaction of its own: a pair's state and the rows behind it
 * are one unit of work, scoped by {@code PairLifecycle}, over the connection
 * holding the flow's advisory lock (D34).
 *
 * <p>Beyond the interface it implements, this class answers the question the
 * dependency's <em>producer</em> asks — "whose wait does this record end"
 * ({@link #resolveDependency}) — which is a query by key rather than by pair
 * and belongs to whoever owns the table.
 */
public final class PendingOperations implements DeferredOperations {

    @Override
    public DeferredOperation record(DSLContext dsl, UUID pairId, String dependency, Instant recordedAt) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(pairId, "pairId");
        Objects.requireNonNull(dependency, "dependency");
        Objects.requireNonNull(recordedAt, "recordedAt");

        UUID id = UUID.randomUUID();
        // The flow comes off the pair rather than from the caller: the caller
        // is entity-pair-lifecycle's entry point, whose interface names no
        // flow, and a row inserted with a flow the pair does not belong to
        // would be resolved by the wrong flow's job.
        int inserted = dsl.insertInto(PENDING_OPERATION,
                        PENDING_OPERATION.ID,
                        PENDING_OPERATION.FLOW_ID,
                        PENDING_OPERATION.PAIR_ID,
                        PENDING_OPERATION.DEPENDENCY,
                        PENDING_OPERATION.RECORDED_AT)
                .select(dsl.select(
                                DSL.val(id),
                                ENTITY_PAIR.FLOW_ID,
                                DSL.val(pairId),
                                DSL.val(dependency),
                                DSL.val(at(recordedAt)))
                        .from(ENTITY_PAIR)
                        .where(ENTITY_PAIR.ID.eq(pairId)))
                .execute();
        if (inserted == 0) {
            throw new IllegalStateException(
                    "Pair " + pairId + " does not exist; nothing can be deferred on its behalf");
        }
        return new DeferredOperation(id, pairId, dependency, recordedAt);
    }

    @Override
    public void markResolved(DSLContext dsl, UUID operationId, Instant resolvedAt) {
        Objects.requireNonNull(dsl, "dsl");
        dsl.update(PENDING_OPERATION)
                .set(PENDING_OPERATION.RESOLVED_AT, at(resolvedAt))
                .where(PENDING_OPERATION.ID.eq(operationId))
                .and(unresolved())
                .execute();
    }

    @Override
    public List<DeferredOperation> unresolvedFor(DSLContext dsl, UUID pairId) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.select(PENDING_OPERATION.ID, PENDING_OPERATION.DEPENDENCY, PENDING_OPERATION.RECORDED_AT)
                .from(PENDING_OPERATION)
                .where(PENDING_OPERATION.PAIR_ID.eq(pairId))
                .and(unresolved())
                .orderBy(PENDING_OPERATION.RECORDED_AT.asc(), PENDING_OPERATION.ID.asc())
                .fetch(row -> new DeferredOperation(
                        row.get(PENDING_OPERATION.ID),
                        pairId,
                        row.get(PENDING_OPERATION.DEPENDENCY),
                        row.get(PENDING_OPERATION.RECORDED_AT).toInstant()));
    }

    @Override
    public Map<UUID, Instant> oldestUnresolvedByPair(DSLContext dsl, UUID flowId) {
        Objects.requireNonNull(dsl, "dsl");
        Field<OffsetDateTime> oldest = DSL.min(PENDING_OPERATION.RECORDED_AT).as("oldest");
        Map<UUID, Instant> waits = new LinkedHashMap<>();
        dsl.select(PENDING_OPERATION.PAIR_ID, oldest)
                .from(PENDING_OPERATION)
                .where(PENDING_OPERATION.FLOW_ID.eq(flowId))
                .and(unresolved())
                .groupBy(PENDING_OPERATION.PAIR_ID)
                .fetch()
                .forEach(row -> waits.put(
                        row.get(PENDING_OPERATION.PAIR_ID), row.get(oldest).toInstant()));
        return waits;
    }

    @Override
    public Map<UUID, Instant> oldestUnresolvedFor(DSLContext dsl, Collection<UUID> pairIds) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(pairIds, "pairIds");
        if (pairIds.isEmpty()) {
            return Map.of();
        }
        Field<OffsetDateTime> oldest = DSL.min(PENDING_OPERATION.RECORDED_AT).as("oldest");
        Map<UUID, Instant> waits = new LinkedHashMap<>();
        dsl.select(PENDING_OPERATION.PAIR_ID, oldest)
                .from(PENDING_OPERATION)
                // По самим парам, а не по потоку: условие ложится на частичный
                // индекс (pair_id, recorded_at) — тот же, которым пользуются
                // возобновление и истечение, — и читает столько строк, сколько
                // названо, а не столько, сколько у потока незакрытых ожиданий.
                .where(PENDING_OPERATION.PAIR_ID.in(pairIds))
                .and(unresolved())
                .groupBy(PENDING_OPERATION.PAIR_ID)
                .fetch()
                .forEach(row -> waits.put(
                        row.get(PENDING_OPERATION.PAIR_ID), row.get(oldest).toInstant()));
        return waits;
    }

    @Override
    public void closeAsAbandoned(DSLContext dsl, UUID pairId, Instant abandonedAt) {
        Objects.requireNonNull(dsl, "dsl");
        dsl.update(PENDING_OPERATION)
                .set(PENDING_OPERATION.ABANDONED_AT, at(abandonedAt))
                .where(PENDING_OPERATION.PAIR_ID.eq(pairId))
                .and(unresolved())
                .execute();
    }

    /**
     * Ends every wait of this flow on {@code dependency}, because the record it
     * named now has a pair.
     *
     * <p>Resolution only records the fact. Nothing here touches an
     * {@code entity_pair} row: a pair leaves {@code DEFERRED} through
     * {@code PairLifecycle.resumeReadyPairs}, run by the flow's own job under
     * its lock (D28, D34) — including when, as during a backfill, that job is
     * the very one that just created the record.
     *
     * @return how many waits ended
     */
    public int resolveDependency(DSLContext dsl, UUID flowId, LinkDependency dependency, Instant resolvedAt) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.update(PENDING_OPERATION)
                .set(PENDING_OPERATION.RESOLVED_AT, at(resolvedAt))
                .where(PENDING_OPERATION.FLOW_ID.eq(flowId))
                .and(PENDING_OPERATION.DEPENDENCY.eq(dependency.key()))
                .and(unresolved())
                .execute();
    }

    /**
     * Ends every unresolved wait of this pair, recorded from {@code side}, that
     * {@code stillWanted} no longer names — the third outcome (LINK-26).
     *
     * <p><b>Withdrawn is not resolved and not abandoned, and the schema keeps
     * the three apart for the reason V10 kept the first two apart.</b> Resolved
     * means the dependency appeared, which is what lets a pair resume;
     * abandoned means the TTL ran out, which is what takes it to {@code ERROR}.
     * "Nobody asks for this link any more" is a third fact: resuming is right,
     * but nothing appeared, and the pair's card has to be able to say so
     * (INSP-5.1).
     *
     * <p>Scoped to the side the new reading came from, and to link waits. A
     * pair can be waiting on a cross-flow lookup (D93) or a recompute (D101) at
     * the same time, and a fresh reading of its links says nothing whatever
     * about those.
     *
     * @return how many waits were withdrawn
     */
    public int withdrawLinkWaitsExcept(
            DSLContext dsl,
            UUID pairId,
            SideLabel side,
            Collection<String> stillWanted,
            Instant withdrawnAt) {

        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(stillWanted, "stillWanted");
        List<String> keys = stillWanted.stream()
                .map(target -> LinkDependency.on(side, target).key())
                .toList();
        var withdrawing = dsl.update(PENDING_OPERATION)
                .set(PENDING_OPERATION.WITHDRAWN_AT, at(withdrawnAt))
                .where(PENDING_OPERATION.PAIR_ID.eq(pairId))
                .and(unresolved())
                .and(PENDING_OPERATION.DEPENDENCY.like(LinkDependency.prefixFor(side) + "%"));
        return (keys.isEmpty()
                ? withdrawing
                : withdrawing.and(PENDING_OPERATION.DEPENDENCY.notIn(keys)))
                .execute();
    }

    private static org.jooq.Condition unresolved() {
        return PENDING_OPERATION.RESOLVED_AT.isNull()
                .and(PENDING_OPERATION.ABANDONED_AT.isNull())
                .and(PENDING_OPERATION.WITHDRAWN_AT.isNull());
    }

    private static OffsetDateTime at(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
