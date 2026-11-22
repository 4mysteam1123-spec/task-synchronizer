package org.tasksyncronizer.core.initialload;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tasks 3.1-3.5: what the backfill enumerates, now that a flow can say.
 *
 * <p>Until this change the handler paged every side of every selection with
 * one hardcoded empty descriptor. Against the fixtures the platform had been
 * tested with — one flat kind of record apiece — that is invisible. Against a
 * system holding typed entities it is two defects at once: a flow cannot narrow
 * what it synchronizes at all, and a flow declaring two selections enumerates
 * the same full listing twice, pairing every record under each of them.
 *
 * <p>The external system here is {@link InMemoryConnector}, which really
 * applies the scope it is handed and refuses one it cannot honour (D98), behind
 * {@link ScopeRecordingConnector}, which remembers what it was asked for — a
 * pass that handed a connector the wrong side's expression, or none at all, has
 * no other symptom.
 */
class InitialLoadSelectionTest extends AbstractInitialLoadPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Instant SEEDED_AT = Instant.parse("2026-01-01T00:00:00Z");

    private final LoadProgressRepository progress = new LoadProgressRepository();
    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final List<LoadedRecord> loaded = new ArrayList<>();

    @Test
    void aFlowDeclaringTwoSelectionsLoadsEachRecordOnceUnderTheSelectionThatCoversIt() {
        ScopeRecordingConnector external = system(store -> store
                .seed("EXT-1", SEEDED_AT, typed("task"))
                .seed("EXT-2", SEEDED_AT, typed("task"))
                .seed("EXT-3", SEEDED_AT, typed("defect")));
        UUID flowId = flowWith("""
                {"task":   {"scope": {"B": {"match": {"type": "task"}}}},
                 "defect": {"scope": {"B": {"match": {"type": "defect"}}}}}""");

        batch(external, 10).run(flowId, dsl());

        assertThat(loaded)
                .as("both selections enumerating the whole system is the duplicate-pair defect: "
                        + "every record gets an entity_pair row under each selection declared")
                .extracting(record -> record.selection() + "/" + record.entity().id())
                .containsExactlyInAnyOrder("task/EXT-1", "task/EXT-2", "defect/EXT-3");
    }

    @Test
    void aPassEnumeratesOnlyWhatItsOwnSelectionCovers() {
        ScopeRecordingConnector external = system(store -> store
                .seed("EXT-1", SEEDED_AT, typed("task"))
                .seed("EXT-2", SEEDED_AT, typed("epic")));
        UUID flowId = flowWith("""
                {"task": {"scope": {"B": {"match": {"type": "task"}}}}}""");

        batch(external, 10).run(flowId, dsl());

        assertThat(loaded).extracting(record -> record.entity().id())
                .as("a record outside the declared selection is one the flow never asked to "
                        + "synchronize, and creating a counterpart for it cannot be undone")
                .containsExactly("EXT-1");
    }

    @Test
    void aSelectionOnANumericFieldSelectsTheRecordsCarryingThatNumber() {
        ScopeRecordingConnector external = system(store -> store
                .seed("EXT-1", SEEDED_AT, typed("task").put("board", 7L))
                .seed("EXT-2", SEEDED_AT, typed("task").put("board", 9L)));
        UUID flowId = flowWith("""
                {"task": {"scope": {"B": {"match": {"board": 7}}}}}""");

        batch(external, 10).run(flowId, dsl());

        assertThat(loaded).extracting(record -> record.entity().id())
                .as("a selection parsed from configuration JSON and the value a system stores are "
                        + "the same number in different node types; comparing them strictly reports "
                        + "the side drained having read nothing, and raises nothing")
                .containsExactly("EXT-1");
    }

    @Test
    void theCounterpartSidesSelectionIsHandedToNoConnectorBecauseTheLoadNeverReadsThatSide() {
        ScopeRecordingConnector external =
                system(store -> store.seed("EXT-1", SEEDED_AT, typed("task")));
        ScopeRecordingConnector own =
                system(store -> store.seed("OWN-1", SEEDED_AT, typed("own-side-only")));
        UUID flowId = flowWith("""
                {"task": {"scope": {"A": {"match": {"type": "own-side-only"}},
                                        "B": {"match": {"type": "task"}}}}}""");

        batch(own, external, 10).run(flowId, dsl());
        batch(own, external, 10).run(flowId, dsl());

        assertThat(own.scopesAskedFor())
                .as("IL-18.2: a counterpart is the one a pair row names, so there is nothing to "
                        + "enumerate the receiving system for — a declared selection on that side "
                        + "reaches no connector until steady state polls both (F17)")
                .isEmpty();
        assertThat(external.scopesAskedFor())
                .as("the load pass reads the source side, under the source side's expression")
                .isNotEmpty()
                .allSatisfy(scope -> assertThat(scope.asJson().path("match").path("type").asText())
                        .isEqualTo("task"));
    }

    @Test
    void aSelectionDeclaringNoScopeStillLoadsEverything() {
        ScopeRecordingConnector external = system(store -> store
                .seed("EXT-1", SEEDED_AT, typed("task"))
                .seed("EXT-2", SEEDED_AT, typed("defect")));
        UUID flowId = flowWith("""
                {"task": {}}""");

        batch(external, 10).run(flowId, dsl());

        assertThat(external.scopesAskedFor())
                .as("the empty descriptor is what every flow hands its connectors today; a document "
                        + "that declares no scope must behave exactly as it did")
                .isNotEmpty()
                .containsOnly(ScopeDescriptor.everything());
        assertThat(loaded).extracting(record -> record.entity().id())
                .containsExactly("EXT-1", "EXT-2");
    }

    @Test
    void aSelectionEditedMidBackfillRestartsThatSidesPassRatherThanResumingUnderIt() {
        ScopeRecordingConnector external = system(store -> store
                .seed("EXT-1", SEEDED_AT, typed("task"))
                .seed("EXT-2", SEEDED_AT, typed("task"))
                .seed("EXT-3", SEEDED_AT, typed("defect")));
        UUID flowId = flowWith("""
                {"task": {"scope": {"B": {"match": {"type": "task"}}}}}""");
        batch(external, 10).run(flowId, dsl());
        assertThat(loaded).extracting(record -> record.entity().id())
                .as("the first selection covers the two tasks, and this pass drains on them")
                .containsExactly("EXT-1", "EXT-2");

        reselect(flowId, """
                {"task": {"scope": {"B": {"match": {"type": "defect"}}}}}""");
        batch(external, 10).run(flowId, dsl());

        assertThat(loaded).extracting(record -> record.entity().id())
                .as("a cursor means nothing against a listing it was not computed over: resumed as "
                        + "it stands, this pass reports the side drained and EXT-3 is never read — "
                        + "silently, since the steady-state discovery that would find it (F17) does "
                        + "not exist yet")
                .containsExactly("EXT-1", "EXT-2", "EXT-3");
        assertThat(progress.find(dsl(), flowId, "task", SideLabel.B,
                InitialLoadBatchHandler.DEFAULT_SCOPE).map(LoadProgress::scopeDescriptor))
                .as("and the row now names the scope it was actually paged under")
                .contains(scopeOf("""
                        {"match": {"type": "defect"}}"""));
    }

    @Test
    void aConnectorThatCannotHonourTheSelectionFailsTheBatchRatherThanWideningIt() {
        ScopeRecordingConnector external =
                system(store -> store.seed("EXT-1", SEEDED_AT, typed("task")));
        UUID flowId = flowWith("""
                {"task": {"scope": {"B": {"board": 7}}}}""");

        assertThatThrownBy(() -> batch(external, 10).run(flowId, dsl()))
                .as("a load that fell back to enumerating everything would synchronize records the "
                        + "flow never selected, and report nothing (D98)")
                .isInstanceOf(ConnectorException.class);
        assertThat(loaded).isEmpty();
        assertThat(progress.find(dsl(), flowId, "task", SideLabel.B, InitialLoadBatchHandler.DEFAULT_SCOPE))
                .as("nothing was read, so nothing is committed as read")
                .isEmpty();
    }

    // ----------------------------------------------------------------- setup

    private InitialLoadBatchHandler batch(Connector external, int recordsPerBatch) {
        return batch(null, external, recordsPerBatch);
    }

    private InitialLoadBatchHandler batch(Connector own, Connector external, int recordsPerBatch) {
        return new InitialLoadBatchHandler(
                configs,
                connector -> switch (connector) {
                    case "external-tracker" -> Optional.of(external);
                    case "own-system" -> Optional.ofNullable(own);
                    default -> Optional.empty();
                },
                progress,
                (record, lockedContext) -> loaded.add(record),
                InitialLoadBatchBudget.of(recordsPerBatch, Duration.ofHours(1)),
                Clock.fixed(Instant.parse("2026-08-19T10:00:00Z"), ZoneOffset.UTC));
    }

    /** An external system holding the seeded records, recording what it is asked for. */
    private static ScopeRecordingConnector system(java.util.function.Consumer<InMemoryConnector> seeding) {
        InMemoryConnector store = InMemoryConnector.builder().pageSize(10).build();
        seeding.accept(store);
        return new ScopeRecordingConnector(store);
    }

    /** A record as the external system holds it: a native type and a summary. */
    private static ObjectNode typed(String nativeType) {
        return MAPPER.createObjectNode().put("type", nativeType).put("summary", "record of " + nativeType);
    }

    /** Edits the flow's document, as an operator does before restarting the service. */
    private void reselect(UUID flowId, String selections) {
        configs.save(dsl(), flowId, document("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "external-tracker"}},
                 "selections": %s}""".formatted(selections)), 1);
    }

    /** The stored form of a side's declared selection. */
    private static String scopeOf(String json) {
        return ScopeDescriptor.of(document(json)).fingerprint();
    }

    /** A flow whose own system is side A and whose external side B holds the records. */
    private UUID flowWith(String selections) {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, document("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "external-tracker"}},
                 "selections": %s}""".formatted(selections)), 0);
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
