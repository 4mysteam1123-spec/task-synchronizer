package org.tasksyncronizer.core.pair;

import org.jooq.DSLContext;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Stands in for the {@code pending_operation} table links-attachments owns
 * (task 3.3a), so the coupling between those rows and pair state can be
 * exercised before that table exists.
 *
 * <p>Not a mock: the tests using it assert on pair state and on what is left
 * unresolved, never on which methods were called. Deliberately keeps abandoned
 * rows rather than deleting them, because "abandoned" and "resolved" are the
 * two different answers this capability's exit rule turns on.
 */
public final class InMemoryDeferredOperations implements DeferredOperations {

    private enum Status { UNRESOLVED, RESOLVED, ABANDONED }

    private record Row(DeferredOperation operation, Status status) {
    }

    private final Map<UUID, Row> rows = new LinkedHashMap<>();

    @Override
    public DeferredOperation record(DSLContext dsl, UUID pairId, String dependency, Instant recordedAt) {
        DeferredOperation operation =
                new DeferredOperation(UUID.randomUUID(), pairId, dependency, recordedAt);
        rows.put(operation.id(), new Row(operation, Status.UNRESOLVED));
        return operation;
    }

    @Override
    public void markResolved(DSLContext dsl, UUID operationId, Instant resolvedAt) {
        Row row = rows.get(operationId);
        if (row == null) {
            throw new IllegalArgumentException("no deferred operation " + operationId);
        }
        rows.put(operationId, new Row(row.operation(), Status.RESOLVED));
    }

    @Override
    public List<DeferredOperation> unresolvedFor(DSLContext dsl, UUID pairId) {
        List<DeferredOperation> unresolved = new ArrayList<>();
        rows.values().stream()
                .filter(row -> row.status() == Status.UNRESOLVED)
                .filter(row -> row.operation().pairId().equals(pairId))
                .map(Row::operation)
                .sorted(Comparator.comparing(DeferredOperation::recordedAt))
                .forEach(unresolved::add);
        return List.copyOf(unresolved);
    }

    @Override
    public Map<UUID, Instant> oldestUnresolvedByPair(DSLContext dsl, UUID flowId) {
        // The flow is not filtered on: this fake stands in for one flow's rows,
        // and the sweeps that call it intersect the answer with the pairs that
        // flow actually owns before acting on any of it.
        Map<UUID, Instant> oldest = new LinkedHashMap<>();
        rows.values().stream()
                .filter(row -> row.status() == Status.UNRESOLVED)
                .forEach(row -> oldest.merge(
                        row.operation().pairId(),
                        row.operation().recordedAt(),
                        (a, b) -> a.isBefore(b) ? a : b));
        return Map.copyOf(oldest);
    }

    @Override
    public Map<UUID, Instant> oldestUnresolvedFor(DSLContext dsl, Collection<UUID> pairIds) {
        Map<UUID, Instant> oldest = new LinkedHashMap<>(oldestUnresolvedByPair(dsl, null));
        oldest.keySet().retainAll(Set.copyOf(pairIds));
        return Map.copyOf(oldest);
    }

    @Override
    public void closeAsAbandoned(DSLContext dsl, UUID pairId, Instant abandonedAt) {
        rows.replaceAll((id, row) ->
                row.status() == Status.UNRESOLVED && row.operation().pairId().equals(pairId)
                        ? new Row(row.operation(), Status.ABANDONED)
                        : row);
    }

    /** Whether this operation was closed as abandoned rather than resolved. */
    boolean isAbandoned(UUID operationId) {
        return rows.get(operationId).status() == Status.ABANDONED;
    }

    /** Whether anything at all was ever recorded for this pair. */
    boolean hasAnyRecordFor(UUID pairId) {
        return rows.values().stream().anyMatch(row -> row.operation().pairId().equals(pairId));
    }
}
