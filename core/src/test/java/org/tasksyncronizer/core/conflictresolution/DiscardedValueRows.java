package org.tasksyncronizer.core.conflictresolution;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.jooq.Record;
import org.tasksyncronizer.core.changeapplication.DiscardedValue;

import java.io.UncheckedIOException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.tasksyncronizer.core.jooq.tables.DiscardedValue.DISCARDED_VALUE;

/**
 * Reading the journal of discarded values, for a test that has just written to
 * it.
 *
 * <p><b>Here and not on {@link DiscardedValueRepository}, deliberately.</b> That
 * class ships a writer and no read: the surface that shows a discarded value
 * belongs to {@code conflict-console}, and until it arrives the read an operator
 * actually performs is the SQL in {@code docs/deployment.md}. A read method
 * beside the writer would have had no caller but these tests — a method with no
 * caller being the same defect as a flag with no reader — and, worse, would have
 * been a second statement of the semantics the runbook states, free to part
 * company with it without a single failure. What the runbook's own queries mean
 * is pinned where they live, by {@link RunbookCountQueriesRunTest}.
 */
public final class DiscardedValueRows {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** Everything the journal holds about one pair, newest first. */
    public static List<DiscardedValue> of(DSLContext dsl, UUID pairId) {
        return dsl.selectFrom(DISCARDED_VALUE)
                .where(DISCARDED_VALUE.PAIR_ID.eq(pairId))
                .orderBy(DISCARDED_VALUE.AT.desc(), DISCARDED_VALUE.CANON_FIELD.asc())
                .fetch()
                .map(DiscardedValueRows::toDiscarded);
    }

    /**
     * When the row's external write was confirmed, or empty while it has not
     * been — the column {@link DiscardedValue} flattens into a boolean.
     */
    public static Optional<Instant> confirmedAt(DSLContext dsl, UUID pairId, String canonField) {
        return dsl.select(DISCARDED_VALUE.CONFIRMED_AT)
                .from(DISCARDED_VALUE)
                .where(DISCARDED_VALUE.PAIR_ID.eq(pairId))
                .and(DISCARDED_VALUE.CANON_FIELD.eq(canonField))
                .fetchOptional()
                .map(row -> row.value1())
                .map(OffsetDateTime::toInstant);
    }

    private static DiscardedValue toDiscarded(Record record) {
        JSONB stored = record.get(DISCARDED_VALUE.VALUE);
        return new DiscardedValue(
                record.get(DISCARDED_VALUE.FLOW_ID),
                record.get(DISCARDED_VALUE.SELECTION),
                record.get(DISCARDED_VALUE.PAIR_ID),
                record.get(DISCARDED_VALUE.CANON_FIELD),
                record.get(DISCARDED_VALUE.AT).toInstant(),
                stored == null ? null : readTree(stored),
                DiscardedValue.Kind.valueOf(record.get(DISCARDED_VALUE.KIND)),
                record.get(DISCARDED_VALUE.CONFIRMED_AT) != null);
    }

    private static JsonNode readTree(JSONB stored) {
        try {
            return MAPPER.readTree(stored.data());
        } catch (JsonProcessingException e) {
            throw new UncheckedIOException(e);
        }
    }

    private DiscardedValueRows() {
    }
}
