package org.tasksyncronizer.core.initialload;

import org.tasksyncronizer.core.enumdictionary.EnumDictionaries;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.exception.DataAccessException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.CredentialRefusedException;
import org.tasksyncronizer.core.connector.PermissionDeniedException;
import org.tasksyncronizer.core.connector.TransientConnectorException;
import org.tasksyncronizer.core.connector.EntityDraft;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.usermapping.UserIdentityResolvers;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.pair.DeferredOperations;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tasks 6.1, 6.7 and 6.11: turning a source record into a counterpart — through
 * the flow's own mapping, never through anything this capability knows about the
 * two systems (D100, D104).
 */
class CounterpartCreationTest extends AbstractInitialLoadPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";

    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final List<RaisedIncident> incidents = new ArrayList<>();

    @Test
    void theCounterpartIsBuiltFromTheFlowsWriteExpressions() {
        UUID flowId = flowMapping();
        RecordingConnector target = new RecordingConnector();

        CreatedCounterpart created = creator(target).create(
                record(flowId, "EXT-1", """
                        {"summary": "an issue", "state": "open"}"""),
                UUID.randomUUID(), CounterpartRecorder.ignoring(), dsl());

        assertThat(created.externalId()).isEqualTo("own-1");
        assertThat(created.applied().fields())
                .as("the state the snapshot is built from, handed back with the id (D87)")
                .containsKey("title");
        assertThat(target.drafts()).singleElement().satisfies(draft -> {
            assertThat(draft.selection()).isEqualTo(TASK);
            assertThat(draft.values()).extracting(value -> value.canonField())
                    .containsExactlyInAnyOrder("title", "status");
            assertThat(draft.values()).anySatisfy(value -> {
                assertThat(value.canonField()).isEqualTo("title");
                assertThat(value.nativeValue().asText()).isEqualTo("an issue");
            });
        });
    }

    @Test
    void aReadOnlyFieldIsNeverWrittenToTheCounterpart() {
        UUID flowId = flowMapping();
        RecordingConnector target = new RecordingConnector();

        creator(target).create(record(flowId, "EXT-1", """
                {"summary": "an issue", "state": "open", "reporter": "kim"}"""),
                UUID.randomUUID(), CounterpartRecorder.ignoring(), dsl());

        assertThat(target.drafts()).singleElement().satisfies(draft ->
                assertThat(draft.values()).extracting(value -> value.canonField())
                        .as("D105: a readOnly field has no write channel at all")
                        .doesNotContain("reportedBy"));
    }

    @Test
    void aFieldThatCannotBeResolvedIsReportedAndTheRestIsStillCreated() {
        UUID flowId = flowMapping();
        RecordingConnector target = new RecordingConnector();

        creator(target).create(record(flowId, "EXT-1", """
                {"summary": "an issue", "state": "invented"}"""),
                UUID.randomUUID(), CounterpartRecorder.ignoring(), dsl());

        assertThat(incidents).singleElement().satisfies(incident ->
                assertThat(incident.classifier()).isEqualTo(IncidentClassifier.VALUE_NOT_MAPPED));
        assertThat(target.drafts()).singleElement().satisfies(draft ->
                assertThat(draft.values()).extracting(value -> value.canonField())
                        .as("one unmapped value must not cost the whole record")
                        .containsExactly("title"));
    }

    /**
     * Binding a side's user registry is a read of {@code user_mapping} over the
     * locked connection — the first record of a pass pays for it — so it can
     * fail the way any read can. It happens before anything is written to the
     * target system, which makes it a creation that was never attempted, and it
     * has to arrive as one: {@code LoadMatcher} releases the reservation it has
     * already committed only for {@link CounterpartNotAttemptedException}, and
     * a plain {@link RuntimeException} escaping instead leaves the pair in
     * {@code PENDING} naming no counterpart — reported {@code CREATE_UNCONFIRMED}
     * for a record that was never created, and never loaded again.
     */
    @Test
    void aRegistryThatCannotBeReadIsACreationThatWasNeverAttempted() {
        UUID flowId = flowMapping();
        RecordingConnector target = new RecordingConnector();
        LoadCounterpartCreator creator = new LoadCounterpartCreator(
                configs,
                Connectors.of(Map.of("own-system", target, "jira", target)),
                (pass, flow, side) -> {
                    throw new DataAccessException("the connection was closed under the pass");
                },
                EnumDictionaries.empty(),
                CrossFlowValueSource.noSubscriptions(),
                new RevisionReplayProgressRepository(),
                (ctx, incident) -> incidents.add(incident));

        assertThatThrownBy(() -> creator.create(
                record(flowId, "EXT-1", """
                        {"summary": "an issue", "state": "open"}"""),
                UUID.randomUUID(), CounterpartRecorder.ignoring(), dsl()))
                .isInstanceOf(CounterpartNotAttemptedException.class);

        assertThat(target.drafts())
                .as("nothing reached the target system, which is the whole claim the exception makes")
                .isEmpty();
    }

    @Test
    @DisplayName("IL-22.1: a value unmapped on write is not in the snapshot as the source's; the target's own is")
    void aValueUnmappedOnWriteTakesTheTargetsValueIntoTheSnapshot() {
        UUID flowId = flowMapping();
        RecordingConnector target = new RecordingConnector()
                .answering(document("""
                        {"name": "an issue", "phase": "todo", "author": "somebody else"}"""));

        CreatedCounterpart created = creator(target).create(
                record(flowId, "EXT-1", """
                        {"summary": "an issue", "state": "blocked", "reporter": "kim"}"""),
                UUID.randomUUID(), CounterpartRecorder.ignoring(), dsl());

        assertThat(target.drafts()).singleElement().satisfies(draft ->
                assertThat(draft.values()).extracting(value -> value.canonField()).containsExactly("title"));
        assertThat(incidents).singleElement().satisfies(incident ->
                assertThat(incident.classifier()).isEqualTo(IncidentClassifier.VALUE_NOT_MAPPED));
        assertThat(target.reads()).as("read once, by the id create returned").containsExactly("own-1");
        assertThat(created.applied().fields().get("status").asText())
                .as("what the target set by default, not BLOCKED, which it never received")
                .isEqualTo("OPEN");
        assertThat(created.applied().fields().get("reportedBy").asText())
                .as("IL-22.7: a field with no write channel keeps the source's value (D118)")
                .isEqualTo("kim");
    }

    @Test
    @DisplayName("IL-22.2: a gap the target does not read is not in the snapshot, and the target is not read")
    void aGapTheTargetDoesNotReadIsLeftOutWithoutReading() {
        UUID flowId = flowMappingTargetNotReadingStatus();
        RecordingConnector target = new RecordingConnector();

        CreatedCounterpart created = creator(target).create(
                record(flowId, "EXT-1", """
                        {"summary": "an issue", "state": "blocked"}"""),
                UUID.randomUUID(), CounterpartRecorder.ignoring(), dsl());

        assertThat(target.reads()).isEmpty();
        assertThat(created.applied().fields()).containsOnlyKeys("title");
    }

    @Test
    @DisplayName("IL-22.3: a draft that carried everything reads nothing and keeps the source's snapshot")
    void aDraftThatCarriedEverythingReadsNothing() {
        UUID flowId = flowMapping();
        RecordingConnector target = new RecordingConnector();

        CreatedCounterpart created = creator(target).create(
                record(flowId, "EXT-1", """
                        {"summary": "an issue", "state": "open", "reporter": "kim"}"""),
                UUID.randomUUID(), CounterpartRecorder.ignoring(), dsl());

        assertThat(target.reads()).isEmpty();
        assertThat(created.applied().fields()).containsOnlyKeys("title", "status", "reportedBy");
        assertThat(created.applied().fields().get("status").asText()).isEqualTo("OPEN");
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "{0}")
    @org.junit.jupiter.params.provider.MethodSource("refusalsOfTheReadAfterCreation")
    @DisplayName("IL-22.4: a refused read after creation lets nothing out and leaves the gap out of the snapshot")
    void aRefusedReadAfterCreationLetsNothingOut(String name, RecordingConnector target) {
        UUID flowId = flowMapping();

        CreatedCounterpart created = creator(target).create(
                record(flowId, "EXT-1", """
                        {"summary": "an issue", "state": "blocked", "reporter": "kim"}"""),
                UUID.randomUUID(), CounterpartRecorder.ignoring(), dsl());

        assertThat(created.externalId()).isEqualTo("own-1");
        assertThat(created.complete()).isTrue();
        assertThat(created.applied().fields()).containsOnlyKeys("title", "reportedBy");
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "{0}")
    @org.junit.jupiter.params.provider.MethodSource("refusalsOfTheReadAfterCreation")
    @DisplayName("IL-22.4 / PAIR-25: a refused read after creation gives the permit to create back to nobody")
    void aRefusedReadAfterCreationGivesNoPermitBack(String name, RecordingConnector target) {
        UUID flowId = flowMapping();
        EntityPairRepository pairs = new EntityPairRepository();
        LoadMatcher matcher = new LoadMatcher(configs,
                new PairLifecycle(java.time.Clock.systemUTC(), DeferredOperations.unavailable()),
                pairs, creator(target), (ctx, incident) -> incidents.add(incident));

        matcher.accept(record(flowId, "EXT-1", """
                {"summary": "an issue", "state": "blocked", "reporter": "kim"}"""), dsl());

        EntityPair pair = pairs.findBySideId(dsl(), flowId, TASK, SideLabel.B, "EXT-1").orElseThrow();
        assertThat(pair.identity().idOn(SideLabel.A))
                .as("the counterpart exists and its id is on the pair")
                .isEqualTo("own-1");
        assertThat(pairs.createPermittedAt(dsl(), pair.id()))
                .as("the read is evidence about the gaps and nothing else; a permit would create it twice")
                .isEmpty();
        assertThat(incidents).noneMatch(incident -> incident.classifier() == IncidentClassifier.CREATE_REFUSED
                || incident.classifier() == IncidentClassifier.CREATE_UNCONFIRMED);
    }

    static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> refusalsOfTheReadAfterCreation() {
        return java.util.stream.Stream.of(
                org.junit.jupiter.params.provider.Arguments.of("empty answer (APL-6.5)",
                        new RecordingConnector().answeringNothing()),
                org.junit.jupiter.params.provider.Arguments.of("transient",
                        new RecordingConnector().refusing(new TransientConnectorException("504"))),
                org.junit.jupiter.params.provider.Arguments.of("permanent",
                        new RecordingConnector().refusing(new PermissionDeniedException("403"))),
                org.junit.jupiter.params.provider.Arguments.of("credentials",
                        new RecordingConnector().refusing(new CredentialRefusedException("401"))));
    }

    private LoadCounterpartCreator creator(RecordingConnector target) {
        return new LoadCounterpartCreator(
                configs,
                Connectors.of(Map.of("own-system", target, "jira", target)),
                UserIdentityResolvers.empty(),
                EnumDictionaries.empty(),
                CrossFlowValueSource.noSubscriptions(),
                new RevisionReplayProgressRepository(),
                (ctx, incident) -> incidents.add(incident));
    }

    private static LoadedRecord record(UUID flowId, String id, String payload) {
        return new LoadedRecord(flowId, TASK, SideLabel.B,
                new ExternalEntity(id, Instant.parse("2026-01-01T00:00:00Z"), false, document(payload)));
    }

    /** Side B (jira) is read; side A (the own system) is written. */
    private UUID flowMapping() {
        return flow("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {"mappings": {
                    "A": {"enumMap": {"status": {"todo": "OPEN", "doing": "IN_PROGRESS"}},
                          "canonFields": {
                            "title": {"kind": "scalar"},
                            "status": {"kind": "enum",
                                       "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}},
                            "reportedBy": {"kind": "scalar"}
                          },
                          "read": {
                            "title": [{"nativeField": "name", "expression": "name"}],
                            "status": [{"nativeField": "phase", "expression": "$mapEnum(phase)"}],
                            "reportedBy": [{"nativeField": "author", "expression": "author"}]
                          },
                          "write": {
                            "title": [{"nativeField": "name", "expression": "$"}],
                            "status": [{"nativeField": "phase", "expression": "$mapEnum($)"}]
                          }},
                    "B": {"enumMap": {"status": {"open": "OPEN", "in-progress": "IN_PROGRESS", "blocked": "BLOCKED"}},
                          "canonFields": {
                            "title": {"kind": "scalar"},
                            "status": {"kind": "enum",
                                       "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}},
                            "reportedBy": {"kind": "scalar"}
                          },
                          "read": {
                            "title": [{"nativeField": "summary", "expression": "summary"}],
                            "status": [{"nativeField": "state", "expression": "$mapEnum(state)"}],
                            "reportedBy": [{"nativeField": "reporter", "expression": "reporter"}]
                          },
                          "write": {
                            "title": [{"nativeField": "summary", "expression": "$"}],
                            "status": [{"nativeField": "state", "expression": "$mapEnum($)"}]
                          }}}}}}""");
    }

    /** As {@link #flowMapping()}, with the own side declaring no read for {@code status}. */
    private UUID flowMappingTargetNotReadingStatus() {
        return flow("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {"mappings": {
                    "A": {"enumMap": {"status": {"todo": "OPEN"}},
                          "canonFields": {
                            "title": {"kind": "scalar"},
                            "status": {"kind": "enum",
                                       "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}}
                          },
                          "read": {
                            "title": [{"nativeField": "name", "expression": "name"}]
                          },
                          "write": {
                            "title": [{"nativeField": "name", "expression": "$"}],
                            "status": [{"nativeField": "phase", "expression": "$mapEnum($)"}]
                          }},
                    "B": {"enumMap": {"status": {"open": "OPEN", "blocked": "BLOCKED"}},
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
                            "title": [{"nativeField": "summary", "expression": "$"}]
                          }}}}}}""");
    }

    private UUID flow(String json) {
        UUID flowId = newFlow();
        configs.save(dsl(), flowId, document(json), 0);
        return flowId;
    }

    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A connector that records the drafts it was asked to create. */
    private static final class RecordingConnector extends FakeConnectorBase {

        private final List<EntityDraft> drafts = new ArrayList<>();
        private final List<String> reads = new ArrayList<>();
        private java.util.function.Function<String, Optional<ExternalEntity>> answer = id -> {
            throw new UnsupportedOperationException("not exercised here");
        };

        RecordingConnector answering(JsonNode payload) {
            answer = id -> Optional.of(new ExternalEntity(id, Instant.parse("2026-01-01T00:00:01Z"), false, payload));
            return this;
        }

        RecordingConnector answeringNothing() {
            answer = id -> Optional.empty();
            return this;
        }

        RecordingConnector refusing(RuntimeException refusal) {
            answer = id -> {
                throw refusal;
            };
            return this;
        }

        List<String> reads() {
            return List.copyOf(reads);
        }

        @Override
        public Optional<ExternalEntity> get(String id) {
            reads.add(id);
            return answer.apply(id);
        }

        List<EntityDraft> drafts() {
            return List.copyOf(drafts);
        }

        @Override
        public String create(EntityDraft draft) {
            drafts.add(draft);
            return "own-" + drafts.size();
        }

    }
}
