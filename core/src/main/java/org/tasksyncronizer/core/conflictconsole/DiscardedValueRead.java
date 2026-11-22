package org.tasksyncronizer.core.conflictconsole;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.JSONB;
import org.jooq.Record;
import org.jooq.impl.DSL;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import static org.tasksyncronizer.core.jooq.tables.DiscardedValue.DISCARDED_VALUE;
import static org.tasksyncronizer.core.jooq.tables.EntityPair.ENTITY_PAIR;

/**
 * The one Java read of the journal of what the platform destroyed (OCC-1, D52,
 * CR-8).
 *
 * <p><b>A read and never a writer.</b> {@code DiscardedValueRepository} is the
 * journal's one writer; this answers "why does this field hold this value" where
 * the platform discarded something, and only there — there is no log of every
 * application (D52, D132).
 *
 * <p><b>The journal outlives the pair</b> (CR-8.3, no foreign key by V35), so
 * every row is read with whether its pair still has a row. A carried deletion's
 * journal is looked for exactly after the tombstone sweep removed the pair, and a
 * list that dropped such rows would lose them at the moment they are wanted.
 *
 * <p>Pooled connection, no flow advisory lock (D34), not one write.
 */
public final class DiscardedValueRead {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** The most rows the flow's list hands out in one answer. */
    public static final int MAX_FLOW_PAGE = 1000;

    private static final Field<Boolean> PAIR_EXISTS = DSL.field(DSL.exists(
            DSL.selectOne().from(ENTITY_PAIR).where(ENTITY_PAIR.ID.eq(DISCARDED_VALUE.PAIR_ID))))
            .as("pair_exists");

    /** Every row of one pair, newest first; empty for a pair the platform never discarded from. */
    public List<DiscardedEntry> ofPair(DSLContext dsl, UUID pairId) {
        Objects.requireNonNull(pairId, "pairId");
        return dsl.select(DISCARDED_VALUE.asterisk(), PAIR_EXISTS)
                .from(DISCARDED_VALUE)
                .where(DISCARDED_VALUE.PAIR_ID.eq(pairId))
                .orderBy(DISCARDED_VALUE.AT.desc(), DISCARDED_VALUE.CANON_FIELD)
                .fetch(DiscardedValueRead::entryOf);
    }

    /**
     * A flow's rows since {@code since}, grouped by field — the field with most
     * rows first, each field's rows newest first.
     *
     * <p>The page is cut newest first and says so; the count per field is the
     * database's over the whole period, so a field whose rows the page cut is not
     * shown as rarer than it is.
     */
    public FlowDiscards ofFlow(DSLContext dsl, UUID flowId, Instant since, int limit) {
        Objects.requireNonNull(flowId, "flowId");
        Objects.requireNonNull(since, "since");
        int page = Math.clamp(limit, 1, MAX_FLOW_PAGE);
        OffsetDateTime from = since.atOffset(ZoneOffset.UTC);

        Field<Integer> rows = DSL.count().as("rows");
        Map<String, Long> counts = new LinkedHashMap<>();
        dsl.select(DISCARDED_VALUE.CANON_FIELD, rows)
                .from(DISCARDED_VALUE)
                .where(DISCARDED_VALUE.FLOW_ID.eq(flowId))
                .and(DISCARDED_VALUE.AT.ge(from))
                .groupBy(DISCARDED_VALUE.CANON_FIELD)
                .orderBy(rows.desc(), DISCARDED_VALUE.CANON_FIELD)
                .forEach(row -> counts.put(row.value1(), row.value2().longValue()));
        long total = counts.values().stream().mapToLong(Long::longValue).sum();

        Map<String, List<DiscardedEntry>> byField = new LinkedHashMap<>();
        counts.keySet().forEach(field -> byField.put(field, new ArrayList<>()));
        List<DiscardedEntry> newest = dsl.select(DISCARDED_VALUE.asterisk(), PAIR_EXISTS)
                .from(DISCARDED_VALUE)
                .where(DISCARDED_VALUE.FLOW_ID.eq(flowId))
                .and(DISCARDED_VALUE.AT.ge(from))
                .orderBy(DISCARDED_VALUE.AT.desc(), DISCARDED_VALUE.CANON_FIELD)
                .limit(page)
                .fetch(DiscardedValueRead::entryOf);
        // A row written between the two statements is on no count; it is
        // dropped rather than shown under a field the counts never named.
        newest.forEach(entry -> {
            List<DiscardedEntry> field = byField.get(entry.canonField());
            if (field != null) {
                field.add(entry);
            }
        });

        List<FieldDiscards> fields = new ArrayList<>();
        counts.forEach((field, count) -> fields.add(new FieldDiscards(field, count, byField.get(field))));
        return new FlowDiscards(flowId, since, total, total > newest.size(), fields);
    }

    private static DiscardedEntry entryOf(Record row) {
        return new DiscardedEntry(
                row.get(DISCARDED_VALUE.PAIR_ID),
                row.get(DISCARDED_VALUE.SELECTION),
                row.get(DISCARDED_VALUE.CANON_FIELD),
                row.get(DISCARDED_VALUE.AT).toInstant(),
                row.get(DISCARDED_VALUE.KIND),
                valueOf(row.get(DISCARDED_VALUE.VALUE)),
                moment(row.get(DISCARDED_VALUE.CONFIRMED_AT)),
                Boolean.TRUE.equals(row.get(PAIR_EXISTS.getName(), Boolean.class)));
    }

    private static JsonNode valueOf(JSONB value) {
        if (value == null || value.data() == null) {
            return null;
        }
        try {
            return MAPPER.readTree(value.data());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Instant moment(OffsetDateTime at) {
        return at == null ? null : at.toInstant();
    }
}
