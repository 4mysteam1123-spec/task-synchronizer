package org.tasksyncronizer.core.canon;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.tasksyncronizer.core.jooq.tables.records.EntityPairRecord;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.tasksyncronizer.core.jooq.tables.EntityPair.ENTITY_PAIR;

/**
 * Reads and writes the snapshot columns of {@code entity_pair} that
 * canon-model owns: {@code fields}, {@code field_hashes}, {@code links}
 * (CANON-10) and {@code canon_version} (D47). Never touches identity, state, or per-side version columns —
 * those are entity-pair-lifecycle's responsibility on the same table, and it
 * is that capability, not this one, that brings a pair's row into existence.
 *
 * <p><b>A present snapshot is not the same as a canonized pair.</b>
 * entity-pair-lifecycle creates a pair with {@code fields} and
 * {@code field_hashes} empty and {@code canon_version} {@code 0} — 0 being
 * "never canonized", since {@link EntityPairSnapshot} numbers real canonical
 * forms from 1 (D47). {@link #findById} therefore answers with a *present*
 * {@code Optional} for such a pair, and an empty {@code Optional} means only
 * "no such pair", never "no baseline yet". Anything deciding whether a pair
 * has ever been canonized — {@link Rebaser#plan}'s {@code previousSnapshot}
 * among them, and any future sweep over {@code canon_version <} the current
 * one — reads {@code canonVersion() == 0}, not {@code Optional.isEmpty()}.
 *
 * <p><b>Construct this inside the job, with the handler's context.</b> Unlike
 * entity-pair-lifecycle's own repository, this one binds a {@link DSLContext}
 * at construction and cannot tell a locked connection from any other. It is
 * the one writer of an {@code entity_pair} row that does not take the caller's
 * context per call, so an instance injected as a shared, pool-bound bean would
 * be a route around the flow's advisory lock (D34). It is not a bean today and
 * must not become one: a job builds it from the {@code DSLContext} it was
 * handed.
 *
 * <p>Postgres's {@code jsonb} type stores numbers as {@code numeric}, which
 * has no negative-zero: a {@code DoubleNode(-0.0)} in {@link #save} reads
 * back from {@link #findById} as {@code DoubleNode(0.0)}, so the raw
 * {@code fields} map is not guaranteed byte-identical across a save/load
 * round trip for that edge case. {@code field_hashes} is unaffected — it is
 * computed via {@link CanonCodec#hashFieldValue}, which normalizes {@code
 * -0.0} to {@code 0} during RFC 8785 canonicalization before it ever reaches
 * this repository — so {@link EchoDetector}, which only ever compares
 * hashes, sees no difference.
 */
public final class EntityPairSnapshotRepository {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final DSLContext dsl;

    public EntityPairSnapshotRepository(DSLContext dsl) {
        this.dsl = dsl;
    }

    /**
     * Writes the snapshot of a pair that already exists.
     *
     * <p>An update, not an upsert. entity-pair-lifecycle's identity and state
     * columns sit on this same row and are NOT NULL, so an insert from a
     * snapshot alone would have to invent a flow, a selection and a state
     * for a pair — producing exactly the row F13 and D12 say cannot exist: one
     * no flow owns and no state machine governs. A pair is created by that
     * capability, in {@code PENDING}; a snapshot is a property of it.
     *
     * @throws IllegalStateException if no pair with this id exists
     */
    public void save(EntityPairSnapshot snapshot) {
        JSONB fields = toJsonb(snapshot.fields());
        JSONB fieldHashes = toJsonb(snapshot.fieldHashes());

        int updated = dsl.update(ENTITY_PAIR)
                .set(ENTITY_PAIR.FIELDS, fields)
                .set(ENTITY_PAIR.FIELD_HASHES, fieldHashes)
                // Null and an empty object are two different facts here, which
                // is why this writes the column rather than leaving it alone
                // when nothing was established: a save that skipped it would
                // make "these links were never written" unreachable once
                // anything had been (CANON-10).
                .set(ENTITY_PAIR.LINKS, toJsonbLinks(snapshot.links()))
                .set(ENTITY_PAIR.CANON_VERSION, snapshot.canonVersion())
                .where(ENTITY_PAIR.ID.eq(snapshot.id()))
                .execute();

        if (updated == 0) {
            throw new IllegalStateException(
                    "No entity_pair " + snapshot.id() + " to write a snapshot for;"
                            + " a snapshot belongs to a pair the lifecycle already created");
        }
    }

    /**
     * @return the pair's snapshot columns, or empty when there is no such pair.
     *         Present with {@code canonVersion == 0} for a pair the lifecycle
     *         created and nothing has canonized yet — see the class comment
     */
    public Optional<EntityPairSnapshot> findById(UUID id) {
        return dsl.selectFrom(ENTITY_PAIR)
                .where(ENTITY_PAIR.ID.eq(id))
                .fetchOptional()
                .map(EntityPairSnapshotRepository::fromRow);
    }

    /**
     * A pair's snapshot decoded from its row — the one decoder of these columns,
     * for a reader that selects the row itself and must not hold a writer
     * (OCC-5, INSP-14).
     */
    public static EntityPairSnapshot fromRow(EntityPairRecord record) {
        return new EntityPairSnapshot(
                record.getId(),
                fromJsonbValues(record.getFields()),
                fromJsonbStrings(record.getFieldHashes()),
                linksOf(record.getLinks()),
                record.getCanonVersion());
    }

    /**
     * The links part, or SQL {@code NULL} where the pair has none established.
     *
     * <p>The one column of this row whose null is load-bearing: it is the
     * difference between "this pair's links have not been written yet" and
     * "this record has no links", and reading the first as the second strips,
     * on the other side, everything the load's link phase wrote (CANON-10.1).
     */
    private static JSONB toJsonbLinks(SnapshotLinks links) {
        if (!links.written()) {
            return null;
        }
        Map<String, List<String>> asText = new LinkedHashMap<>();
        links.targets().forEach((field, pairs) -> {
            List<String> ids = new ArrayList<>();
            pairs.forEach(pair -> ids.add(pair.toString()));
            asText.put(field, ids);
        });
        return toJsonb(asText);
    }

    private static SnapshotLinks linksOf(JSONB stored) {
        if (stored == null) {
            return SnapshotLinks.notWritten();
        }
        Map<String, List<UUID>> targets = new LinkedHashMap<>();
        readTree(stored).properties().forEach(entry -> {
            List<UUID> pairs = new ArrayList<>();
            entry.getValue().forEach(id -> pairs.add(UUID.fromString(id.asText())));
            targets.put(entry.getKey(), pairs);
        });
        return SnapshotLinks.of(targets);
    }

    private static JSONB toJsonb(Map<String, ?> values) {
        try {
            return JSONB.valueOf(MAPPER.writeValueAsString(values));
        } catch (JsonProcessingException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Map<String, JsonNode> fromJsonbValues(JSONB jsonb) {
        Map<String, JsonNode> result = new LinkedHashMap<>();
        readTree(jsonb).properties().forEach(entry -> result.put(entry.getKey(), entry.getValue()));
        return result;
    }

    private static Map<String, String> fromJsonbStrings(JSONB jsonb) {
        Map<String, String> result = new LinkedHashMap<>();
        readTree(jsonb).properties().forEach(entry -> result.put(entry.getKey(), entry.getValue().asText()));
        return result;
    }

    private static JsonNode readTree(JSONB jsonb) {
        try {
            return MAPPER.readTree(jsonb.data());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
