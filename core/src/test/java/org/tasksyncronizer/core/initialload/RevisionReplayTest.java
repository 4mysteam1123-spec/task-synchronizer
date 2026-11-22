package org.tasksyncronizer.core.initialload;

import org.tasksyncronizer.core.enumdictionary.EnumDictionaries;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.usermapping.UserIdentityResolvers;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tasks 6.2, 6.6 and 8.2: creation replays the source's history in order —
 * first revision creates, every later one is an update of its own (D84, F17) —
 * and records what it applied as it goes (D86).
 */
class RevisionReplayTest extends AbstractInitialLoadPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";

    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final RevisionReplayProgressRepository replayProgress = new RevisionReplayProgressRepository();
    private final List<RaisedIncident> incidents = new ArrayList<>();

    @Test
    void anEntityWithThreeRevisionsIsCreatedFromTheFirstAndUpdatedTwice() {
        UUID flowId = flowMapping();
        RevisionCapableFake system = history();

        creator(system).create(record(flowId, "EXT-1"), UUID.randomUUID(), CounterpartRecorder.ignoring(), dsl());

        assertThat(system.writes())
                .as("creating at the latest state discards the history F17 exists to keep")
                .containsExactly("create", "update own-1", "update own-1");
        assertThat(system.drafts()).singleElement().satisfies(draft ->
                assertThat(draft.values()).anySatisfy(value -> {
                    assertThat(value.canonField()).isEqualTo("title");
                    assertThat(value.nativeValue().asText())
                            .as("the first revision's state, not the latest")
                            .isEqualTo("first draft");
                }));
    }

    @Test
    void eachUpdateCarriesOnlyWhatThatRevisionChanged() {
        UUID flowId = flowMapping();
        RevisionCapableFake system = history();

        creator(system).create(record(flowId, "EXT-1"), UUID.randomUUID(), CounterpartRecorder.ignoring(), dsl());

        assertThat(system.patches().get(0).changes())
                .as("D99: an update is a patch of what changed, never the whole entity")
                .extracting(change -> change.canonField())
                .containsExactly("title");
        assertThat(system.patches().get(1).changes())
                .extracting(change -> change.canonField())
                .containsExactly("status");
    }

    @Test
    void progressIsRecordedAfterEachAppliedRevisionAndCompletedAtTheEnd() {
        UUID flowId = flowMapping();

        creator(history()).create(record(flowId, "EXT-1"), UUID.randomUUID(), CounterpartRecorder.ignoring(), dsl());

        assertThat(replayProgress.find(dsl(), flowId, TASK, "EXT-1"))
                .hasValueSatisfying(progress -> {
                    assertThat(progress.lastAppliedRevision()).isEqualTo("r3");
                    assertThat(progress.creationComplete()).isTrue();
                });
    }

    @Test
    void aReplayInterruptedMidHistoryLeavesTheRevisionsItApplied() {
        UUID flowId = flowMapping();
        RevisionCapableFake system = new RevisionCapableFake() {
            @Override
            public void update(String id, org.tasksyncronizer.core.connector.EntityPatch patch) {
                super.update(id, patch);
                throw new IllegalStateException("node killed mid-replay");
            }
        }.withRevision("r1", "first draft", "open")
                .withRevision("r2", "second draft", "open")
                .withRevision("r3", "second draft", "in-progress");

        try {
            creator(system).create(record(flowId, "EXT-1"), UUID.randomUUID(), CounterpartRecorder.ignoring(), dsl());
        } catch (IllegalStateException expected) {
            // the node died; what matters is what survived
        }

        assertThat(replayProgress.find(dsl(), flowId, TASK, "EXT-1"))
                .hasValueSatisfying(progress -> {
                    assertThat(progress.lastAppliedRevision())
                            .as("the revision that was applied before the failure is not applied again")
                            .isEqualTo("r1");
                    assertThat(progress.creationComplete()).isFalse();
                });
    }

    @Test
    void aConnectorWithoutRevisionSupportCreatesFromCurrentStateOnly() {
        UUID flowId = flowMapping();
        CurrentStateOnlyFake system = new CurrentStateOnlyFake();

        creator(system).create(record(flowId, "EXT-1"), UUID.randomUUID(), CounterpartRecorder.ignoring(), dsl());

        assertThat(system.writes()).containsExactly("create");
        assertThat(replayProgress.find(dsl(), flowId, TASK, "EXT-1"))
                .as("D88: nothing about a connector without history is replayed, or recorded")
                .isEmpty();
    }

    @Test
    void aRevisionCapableConnectorWithNoHistoryForTheEntityStillCreatesIt() {
        UUID flowId = flowMapping();
        RevisionCapableFake empty = new RevisionCapableFake();

        creator(empty).create(record(flowId, "EXT-1"), UUID.randomUUID(), CounterpartRecorder.ignoring(), dsl());

        assertThat(empty.writes())
                .as("an entity its system happens to keep no history for is still an entity to create")
                .containsExactly("create");
    }

    @Test
    void eachRevisionCarriesItsOwnAuthorThroughTheAnalystsMapping() {
        UUID flowId = flowMappingCarryingRevisionAuthor();
        RevisionCapableFake system = new RevisionCapableFake()
                .withRevisionBy("r1", "first draft", "open", "kim")
                .withRevisionBy("r2", "second draft", "open", "sasha");

        creator(system).create(record(flowId, "EXT-1"), UUID.randomUUID(), CounterpartRecorder.ignoring(), dsl());

        assertThat(system.drafts()).singleElement().satisfies(draft ->
                assertThat(draft.values()).anySatisfy(value -> {
                    assertThat(value.canonField()).isEqualTo("lastEditor");
                    assertThat(value.nativeValue().asText())
                            .as("D85: the metadata of the revision being applied, not of the entity's "
                                    + "latest state, and mapped by the analyst rather than by the core")
                            .isEqualTo("kim");
                }));
        assertThat(system.patches()).singleElement().satisfies(patch ->
                assertThat(patch.changes()).anySatisfy(change ->
                        assertThat(((org.tasksyncronizer.core.connector.CanonFieldChange.ResolvedValue) change)
                                .nativeValue().asText()).isEqualTo("sasha")));
    }

    @Test
    void aRevisionWithNoRecordedAuthorCarriesNothingRatherThanNull() {
        UUID flowId = flowMappingCarryingRevisionAuthor();
        RevisionCapableFake system = new RevisionCapableFake()
                .withRevisionBy("r1", "first draft", "open", "kim")
                .withRevision("r2", "second draft", "open");

        creator(system).create(record(flowId, "EXT-1"), UUID.randomUUID(), CounterpartRecorder.ignoring(), dsl());

        assertThat(system.patches()).singleElement().satisfies(patch ->
                assertThat(patch.changes()).extracting(change -> change.canonField())
                        .as("D10: nothing means the field is not in this revision, which is not the "
                                + "same as the system having cleared it")
                        .containsExactly("title"));
    }

    @Test
    void theCreatedIdIsRecordedBeforeTheRevisionsAppliedOnTopOfIt() {
        UUID flowId = flowMapping();
        RevisionCapableFake system = history();
        List<String> order = new ArrayList<>();

        creator(new RecordingWrites(system, order))
                .create(record(flowId, "EXT-1"), UUID.randomUUID(),
                        id -> order.add("recorded " + id), dsl());

        assertThat(order)
                .as("recorded only at the end, an interruption mid-replay leaves a pair naming no "
                        + "counterpart — which the resume pass cannot update and matching never "
                        + "reads again, so the entity stays at that revision for good (D86)")
                .containsExactly("create", "recorded own-1", "update own-1", "update own-1");
    }

    @Test
    void aHistoryDeeperThanTheBatchesRevisionBudgetYieldsInsteadOfHoldingTheLock() {
        UUID flowId = flowMapping();
        RevisionCapableFake system = history();

        CreatedCounterpart created = creator(system, 2)
                .create(record(flowId, "EXT-1"), UUID.randomUUID(), CounterpartRecorder.ignoring(), dsl());

        assertThat(created.complete())
                .as("the pair stays PENDING and the resume pass finishes it; one entity must not "
                        + "hold the flow's advisory lock for as many writes as it has history (D34)")
                .isFalse();
        assertThat(system.writes()).containsExactly("create", "update own-1");
        assertThat(replayProgress.find(dsl(), flowId, TASK, "EXT-1"))
                .hasValueSatisfying(progress -> {
                    assertThat(progress.lastAppliedRevision()).isEqualTo("r2");
                    assertThat(progress.creationComplete())
                            .as("a replay that yielded is not a replay that finished")
                            .isFalse();
                });
    }

    @Test
    @DisplayName("IL-22: a gap still standing when the replay finishes is read from the target, once")
    void aGapStandingAtTheEndIsReadFromTheTargetOnce() {
        UUID flowId = flowMapping();
        RevisionCapableFake system = new RevisionCapableFake()
                .withRevision("r1", "first draft", "open")
                .withRevision("r2", "first draft", "blocked")
                .withRevision("r3", "second draft", "blocked");

        CreatedCounterpart created = creator(system)
                .create(record(flowId, "EXT-1"), UUID.randomUUID(), CounterpartRecorder.ignoring(), dsl());

        assertThat(created.complete()).isTrue();
        assertThat(system.reads()).containsExactly("own-1");
        assertThat(created.applied().fields().get("status").asText())
                .as("the target's own, not BLOCKED, which no patch carried")
                .isEqualTo("OPEN");
        assertThat(created.applied().fields().get("title").asText()).isEqualTo("second draft");
    }

    @Test
    @DisplayName("IL-22: a replay that yields at its budget reads nothing; the resume recomputes the gaps")
    void aYieldingReplayReadsNothing() {
        UUID flowId = flowMapping();
        RevisionCapableFake system = new RevisionCapableFake()
                .withRevision("r1", "first draft", "blocked")
                .withRevision("r2", "second draft", "blocked")
                .withRevision("r3", "third draft", "blocked");

        CreatedCounterpart created = creator(system, 2)
                .create(record(flowId, "EXT-1"), UUID.randomUUID(), CounterpartRecorder.ignoring(), dsl());

        assertThat(created.complete()).isFalse();
        assertThat(system.reads()).isEmpty();
    }

    @Test
    @DisplayName("IL-22.5: a value that resolves on a later revision is carried by its patch; nothing is read")
    void aValueResolvingLaterIsCarriedByThatRevision() {
        UUID flowId = flowMapping();
        RevisionCapableFake system = new RevisionCapableFake()
                .withRevision("r1", "first draft", "blocked")
                .withRevision("r2", "second draft", "blocked")
                .withRevision("r3", "second draft", "open");

        CreatedCounterpart created = creator(system)
                .create(record(flowId, "EXT-1"), UUID.randomUUID(), CounterpartRecorder.ignoring(), dsl());

        assertThat(system.reads()).isEmpty();
        assertThat(system.patches().get(1).changes())
                .extracting(change -> change.canonField())
                .containsExactly("status");
        assertThat(created.applied().fields().get("status").asText()).isEqualTo("OPEN");
    }

    /** Records the order of the target system's writes against the id callback. */
    private static final class RecordingWrites extends FakeConnectorBase {

        private final RevisionCapableFake delegate;
        private final List<String> order;

        private RecordingWrites(RevisionCapableFake delegate, List<String> order) {
            this.delegate = delegate;
            this.order = order;
        }

        @Override
        public org.tasksyncronizer.core.connector.ConnectorCapabilities capabilities() {
            return delegate.capabilities();
        }

        @Override
        public List<org.tasksyncronizer.core.connector.RevisionRef> listRevisions(
                String id, java.util.Optional<String> sinceRevision) {
            return delegate.listRevisions(id, sinceRevision);
        }

        @Override
        public ExternalEntity getAtRevision(String id, String revision) {
            return delegate.getAtRevision(id, revision);
        }

        @Override
        public String create(org.tasksyncronizer.core.connector.EntityDraft draft) {
            order.add("create");
            return delegate.create(draft);
        }

        @Override
        public void update(String id, org.tasksyncronizer.core.connector.EntityPatch patch) {
            order.add("update " + id);
            delegate.update(id, patch);
        }
    }

    private UUID flowMappingCarryingRevisionAuthor() {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, document("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {"mappings": {
                    "A": {"canonFields": {
                            "title": {"kind": "scalar"},
                            "lastEditor": {"kind": "scalar"}
                          },
                          "read": {
                            "title": [{"nativeField": "name", "expression": "name"}],
                            "lastEditor": [{"nativeField": "editor", "expression": "editor"}]
                          },
                          "write": {
                            "title": [{"nativeField": "name", "expression": "$"}],
                            "lastEditor": [{"nativeField": "editor", "expression": "$"}]
                          }},
                    "B": {"canonFields": {
                            "title": {"kind": "scalar"},
                            "lastEditor": {"kind": "scalar"}
                          },
                          "read": {
                            "title": [{"nativeField": "summary", "expression": "summary"}],
                            "lastEditor": [{"nativeField": "revisionAuthor", "expression": "revisionAuthor"}]
                          },
                          "write": {
                            "title": [{"nativeField": "summary", "expression": "$"}],
                            "lastEditor": [{"nativeField": "revisionAuthor", "expression": "$"}]
                          }}}}}}"""), 0);
        return flowId;
    }

    private RevisionCapableFake history() {
        return new RevisionCapableFake()
                .withRevision("r1", "first draft", "open")
                .withRevision("r2", "second draft", "open")
                .withRevision("r3", "second draft", "in-progress");
    }

    private LoadCounterpartCreator creator(org.tasksyncronizer.core.connector.Connector system) {
        return creator(system, InitialLoadBatchBudget.DEFAULT_REVISIONS);
    }

    private LoadCounterpartCreator creator(
            org.tasksyncronizer.core.connector.Connector system, int revisionsPerBatch) {
        return new LoadCounterpartCreator(
                configs,
                Connectors.of(Map.of("own-system", system, "jira", system)),
                UserIdentityResolvers.empty(),
                EnumDictionaries.empty(),
                CrossFlowValueSource.noSubscriptions(),
                replayProgress,
                (ctx, incident) -> incidents.add(incident),
                LoadMetrics.none(),
                revisionsPerBatch);
    }

    private static LoadedRecord record(UUID flowId, String id) {
        return new LoadedRecord(flowId, TASK, SideLabel.B,
                new ExternalEntity(id, Instant.parse("2026-01-01T00:00:00Z"), false,
                        document("""
                                {"summary": "second draft", "state": "in-progress"}""")));
    }

    private UUID flowMapping() {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, document("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {"mappings": {
                    "A": {"enumMap": {"status": {"todo": "OPEN", "doing": "IN_PROGRESS"}},
                          "canonFields": {
                            "title": {"kind": "scalar"},
                            "status": {"kind": "enum",
                                       "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}}
                          },
                          "read": {
                            "title": [{"nativeField": "name", "expression": "name"}],
                            "status": [{"nativeField": "phase", "expression": "$mapEnum(phase)"}]
                          },
                          "write": {
                            "title": [{"nativeField": "name", "expression": "$"}],
                            "status": [{"nativeField": "phase", "expression": "$mapEnum($)"}]
                          }},
                    "B": {"enumMap": {"status": {"open": "OPEN", "in-progress": "IN_PROGRESS", "blocked": "BLOCKED"}},
                          "canonFields": {
                            "title": {"kind": "scalar"},
                            "status": {"kind": "enum",
                                       "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}}
                          },
                          "read": {
                            "title": [{"nativeField": "summary", "expression": "summary"}],
                            "status": [{"nativeField": "state", "expression": "$mapEnum(state)"}]
                          },
                          "write": {
                            "title": [{"nativeField": "summary", "expression": "$"}],
                            "status": [{"nativeField": "state", "expression": "$mapEnum($)"}]
                          }}}}}}"""), 0);
        return flowId;
    }

    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A system with no history at all — D88's path. */
    private static final class CurrentStateOnlyFake extends FakeConnectorBase {

        private final List<String> writes = new ArrayList<>();

        List<String> writes() {
            return List.copyOf(writes);
        }

        @Override
        public String create(org.tasksyncronizer.core.connector.EntityDraft draft) {
            writes.add("create");
            return "own-1";
        }
    }
}
