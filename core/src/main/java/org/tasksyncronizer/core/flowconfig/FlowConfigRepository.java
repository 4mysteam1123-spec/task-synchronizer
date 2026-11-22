package org.tasksyncronizer.core.flowconfig;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.JSONB;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

import static org.tasksyncronizer.core.jooq.tables.Flow.FLOW;

/**
 * Reads and writes the two {@code flow} columns this capability owns:
 * {@code config} and {@code config_version} (§8.3). Never touches
 * {@code lock_key} — that is orchestration's, and the advisory lock built on
 * it is what keeps two nodes' jobs for one flow from overlapping (D34).
 *
 * <p>Every method takes the {@link DSLContext} it is handed rather than
 * holding one: the save path validates and writes inside a single transaction
 * (D11), and a context bound at construction would issue the write over a
 * different connection than the one the transaction runs on — the document
 * would then be persisted outside the transaction whose validation cleared it.
 *
 * <p>This class validates nothing. What makes a document acceptable is
 * {@link FlowConfigValidator}'s, and the save path runs it before reaching
 * here.
 */
public final class FlowConfigRepository {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** The stored document and its version, or empty if the flow has none. */
    public Optional<StoredFlowConfig> find(DSLContext dsl, UUID flowId) {
        return dsl.select(FLOW.CONFIG, FLOW.CONFIG_VERSION)
                .from(FLOW)
                .where(FLOW.ID.eq(flowId))
                .and(FLOW.CONFIG.isNotNull())
                .fetchOptional()
                .map(record -> new StoredFlowConfig(
                        flowId, readTree(record.value1()), record.value2()));
    }

    /**
     * Every flow of this deployment that carries a document, with it.
     *
     * <p>One query rather than a listing plus a read per flow: the caller that
     * needs this needs <em>all</em> the documents (which connectors each flow
     * spans is written in its envelope and nowhere else), so reading them one at
     * a time is an N+1 over rows a single query already returns — and, on the
     * dictionary's write path, an N+1 paid once per value recorded.
     *
     * <p>Ordered by {@code lock_key}, the same order {@code FlowStateRepository}
     * lists in, so a caller joining the two walks them the same way round.
     */
    public List<StoredFlowConfig> allConfigured(DSLContext dsl) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.select(FLOW.ID, FLOW.CONFIG, FLOW.CONFIG_VERSION)
                .from(FLOW)
                .where(FLOW.CONFIG.isNotNull())
                .orderBy(FLOW.LOCK_KEY)
                .fetch(record -> new StoredFlowConfig(
                        record.value1(), readTree(record.value2()), record.value3()));
    }

    /**
     * Whether this flow carries a document at all, without reading it.
     *
     * <p>Separate from {@link #find} because the surface asks the question far
     * more often than it needs the answer's content: listing flows, refusing to
     * start an unconfigured one (FAPI-4.4), refusing to delete a configured one
     * (FAPI-9). Reading every flow's document to learn that it has one would
     * pull the whole configuration of a deployment through a listing.
     *
     * <p>{@code false} for a flow that does not exist either — a caller that
     * has to tell the two apart asks {@link #versionOf}.
     */
    public boolean hasConfiguration(DSLContext dsl, UUID flowId) {
        return dsl.fetchExists(dsl.selectOne()
                .from(FLOW)
                .where(FLOW.ID.eq(flowId))
                .and(FLOW.CONFIG.isNotNull()));
    }

    /**
     * Whether this flow carries a document and which version it stands at, in
     * one read of the row — what a listing needs of every flow it shows.
     *
     * <p>{@link StoredConfigState#ABSENT} for a flow that does not exist, which
     * is the same answer as for one that was never configured: a caller that
     * has to tell those apart asks {@link #versionOf}.
     */
    public StoredConfigState stateOf(DSLContext dsl, UUID flowId) {
        return dsl.select(FLOW.CONFIG.isNotNull(), FLOW.CONFIG_VERSION)
                .from(FLOW)
                .where(FLOW.ID.eq(flowId))
                .fetchOptional()
                .map(record -> new StoredConfigState(record.value1(), record.value2()))
                .orElse(StoredConfigState.ABSENT);
    }

    /**
     * The version an editor should save against, present for any existing flow
     * — including one that has never been configured, which sits at 0.
     */
    public OptionalLong versionOf(DSLContext dsl, UUID flowId) {
        return dsl.select(FLOW.CONFIG_VERSION)
                .from(FLOW)
                .where(FLOW.ID.eq(flowId))
                .fetchOptional()
                .map(record -> OptionalLong.of(record.value1()))
                .orElseGet(OptionalLong::empty);
    }

    /**
     * Compare-and-set: writes {@code document} only if the flow is still at
     * {@code expectedVersion}.
     *
     * <p>Deliberately not the flow's advisory lock (D34). That lock is held for
     * the duration of a job, so a save would queue behind a running poll cycle
     * for an unbounded time — and the rule it would be honoring is about
     * {@code entity_pair} mutation, which saving a configuration does not
     * perform.
     *
     * @return the new version, or empty if the flow does not exist or its
     * version has moved since it was read — in which case nothing is written
     */
    public OptionalLong save(DSLContext dsl, UUID flowId, JsonNode document, long expectedVersion) {
        return dsl.update(FLOW)
                .set(FLOW.CONFIG, toJsonb(document))
                .set(FLOW.CONFIG_VERSION, expectedVersion + 1)
                .where(FLOW.ID.eq(flowId))
                .and(FLOW.CONFIG_VERSION.eq(expectedVersion))
                .returningResult(FLOW.CONFIG_VERSION)
                .fetchOptional()
                .map(record -> OptionalLong.of(record.value1()))
                .orElseGet(OptionalLong::empty);
    }

    private static JSONB toJsonb(JsonNode document) {
        try {
            return JSONB.valueOf(MAPPER.writeValueAsString(document));
        } catch (JsonProcessingException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static JsonNode readTree(JSONB jsonb) {
        try {
            return MAPPER.readTree(jsonb.data());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
