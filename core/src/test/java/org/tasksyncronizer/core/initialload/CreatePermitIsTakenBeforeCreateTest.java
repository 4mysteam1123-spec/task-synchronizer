package org.tasksyncronizer.core.initialload;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.canon.CanonEntity;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.pair.DeferredOperations;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairIdentity;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.pair.PairState;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * PAIR-25, IL-8.1, IL-21: at the moment any {@code create} is issued, the pair
 * it is issued for carries no permit — and that is <em>committed</em>, not
 * merely written.
 *
 * <p>Behavioural rather than a source search, and stronger for it: the
 * creator stands for the target system and reads the pair over a connection of
 * its own, so it sees only what has committed. That catches a reordering of
 * the two lines, and also the subtler defect of consuming the permit inside a
 * transaction that is rolled back together with the {@code create} — which
 * would hand the permit back to a pair whose creation may have written.
 *
 * <p>The matcher itself runs on one plain connection, as a locked job does
 * ({@code FlowLock}).
 */
class CreatePermitIsTakenBeforeCreateTest extends AbstractInitialLoadPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final Instant NOON = Instant.parse("2026-09-29T12:00:00Z");

    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final EntityPairRepository pairs = new EntityPairRepository();
    private final PairLifecycle lifecycle = new PairLifecycle(
            Clock.fixed(NOON, ZoneOffset.UTC), DeferredOperations.unavailable());

    /** What the permit was, over a separate connection, each time a create was issued. */
    private final List<Optional<Instant>> permitAtCreate = new ArrayList<>();

    @Test
    @DisplayName("IL-8.1: a first creation issues its create with the permit already taken away")
    void aFirstCreation() {
        UUID flowId = flow(false);

        onOneConnection(locked -> matcher().accept(record(flowId, "EXT-1", "backlog"), locked));

        assertThat(permitAtCreate).containsExactly(Optional.empty());
    }

    @Test
    @DisplayName("IL-8.9: the door issues its create onto a permitted reservation with the permit taken away")
    void theDoorOntoAPermittedReservation() {
        UUID flowId = flow(false);
        lifecycle.createPending(dsl(), new EntityPairIdentity(flowId, TASK, null, "EXT-1"));

        onOneConnection(locked -> matcher().accept(record(flowId, "EXT-1", "backlog"), locked));

        assertThat(permitAtCreate).containsExactly(Optional.empty());
    }

    @Test
    @DisplayName("IL-8.10: the door issues its create for a released SKIPPED pair with the permit taken away")
    void theDoorOntoAReleasedPair() {
        UUID flowId = flow(true);
        onOneConnection(locked -> matcher().accept(record(flowId, "EXT-1", "draft"), locked));
        assertThat(pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, "EXT-1").orElseThrow().state())
                .isEqualTo(PairState.SKIPPED);

        onOneConnection(locked -> matcher().accept(record(flowId, "EXT-1", "backlog"), locked));

        assertThat(permitAtCreate).containsExactly(Optional.empty());
    }

    @Test
    @DisplayName("IL-21: the pass issues its create with the permit taken away")
    void thePass() {
        UUID flowId = flow(false);
        InMemoryConnector external = InMemoryConnector.builder().build();
        external.seed("EXT-1", NOON, MAPPER.createObjectNode().put("state", "backlog"));
        Connectors connectors = Connectors.of(Map.of(
                "own-system", InMemoryConnector.builder().build(), "jira", external));
        lifecycle.createPending(dsl(), new EntityPairIdentity(flowId, TASK, null, "EXT-1"));

        onOneConnection(locked -> new PermittedCreationPass(configs, connectors, pairs, lifecycle, matcher(),
                Clock.fixed(NOON, ZoneOffset.UTC))
                .create(flowId, TASK, 10, NOON.plusSeconds(60), locked));

        assertThat(permitAtCreate).containsExactly(Optional.empty());
    }

    private LoadMatcher matcher() {
        return new LoadMatcher(configs, lifecycle, pairs,
                (record, pairId, recorder, context) -> {
                    permitAtCreate.add(pairs.createPermittedAt(dsl(), pairId));
                    recorder.created("own-" + record.entity().id());
                    return CreatedCounterpart.complete("own-" + record.entity().id(), canonOf(record));
                },
                (ctx, incident) -> { });
    }

    private static void onOneConnection(Consumer<DSLContext> work) {
        try (Connection connection = dataSource().getConnection()) {
            work.accept(DSL.using(connection, SQLDialect.POSTGRES));
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static CanonEntity canonOf(LoadedRecord record) {
        return new CanonEntity(record.entity().id(), record.selection(), record.entity().updatedAt(), false,
                Map.of(), Map.of("title", MAPPER.getNodeFactory().textNode("an issue")), 1);
    }

    private static LoadedRecord record(UUID flowId, String id, String state) {
        return new LoadedRecord(flowId, TASK, SideLabel.B,
                new ExternalEntity(id, NOON, false, MAPPER.createObjectNode().put("state", state)));
    }

    private UUID flow(boolean suppressingDrafts) {
        UUID flowId = newFlow();
        String rules = suppressingDrafts
                ? ", \"skipRules\": [{\"condition\": \"state = 'draft'\", \"appliesTo\": \"toOwn\"}]"
                : "";
        configs.save(dsl(), flowId, document("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {"mappings": {
                    "A": {"canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": [{"nativeField": "name", "expression": "name"}]},
                          "write": {"title": [{"nativeField": "name", "expression": "$"}]}},
                    "B": {"canonFields": {"title": {"kind": "scalar"}},
                          "read": {"title": [{"nativeField": "state", "expression": "state"}]}}}
                    %s}}}""".formatted(rules)), 0);
        return flowId;
    }

    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
