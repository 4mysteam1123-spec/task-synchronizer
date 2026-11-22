package org.tasksyncronizer.core.initialload;

import org.tasksyncronizer.core.enumdictionary.EnumDictionaries;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.EntityDraft;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.usermapping.RegistryUserIdentityResolvers;
import org.tasksyncronizer.core.usermapping.UserDirectoryRecord;
import org.tasksyncronizer.core.usermapping.UserDirectorySnapshot;
import org.tasksyncronizer.core.usermapping.UserIdentityResolvers;
import org.tasksyncronizer.core.usermapping.UserMappingRepository;
import org.tasksyncronizer.core.usermapping.UserMappingService;
import org.tasksyncronizer.core.usermapping.UserMatchType;
import org.tasksyncronizer.core.usermapping.UserRegistryCache;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tasks 5.1, 5.2 / F10, D26. The whole path a person takes through a flow: the
 * source system's spelling of them is read into a canonical identity, and the
 * target system is written the spelling <em>it</em> knows them by — with the
 * two catalogues connected by nothing but an imported snapshot and one
 * inference run.
 *
 * <p>The second half matters as much: a person the target system has no record
 * of goes to the policy the field declares, per field, and to the one that
 * field declares rather than to a platform-wide answer.
 */
class UserFieldEndToEndTest extends AbstractInitialLoadPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final String OWN = "own-system";
    private static final String JIRA = "jira";

    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final List<RaisedIncident> incidents = new ArrayList<>();

    private UserMappingService registry;
    private UserIdentityResolvers resolvers;

    @BeforeEach
    void freshRegistry() {
        dsl().execute("delete from user_mapping");
        UserMappingRepository repository = new UserMappingRepository();
        UserRegistryCache cache = new UserRegistryCache(repository);
        registry = new UserMappingService(dsl(), repository, cache, Clock.systemUTC());
        resolvers = new RegistryUserIdentityResolvers(cache);
    }

    @Test
    void aPersonIsReadAsAnIdentityAndWrittenAsTheTargetSystemsIdentifier() {
        UUID flowId = flowMapping();
        UUID identity = bothDirectoriesImportedAndLinked();
        RecordingConnector target = new RecordingConnector();

        CreatedCounterpart created = creator(target).create(
                record(flowId, "EXT-1", """
                        {"summary": "an issue", "assigneeEmail": "Ivan.Ivanov@Example.com"}"""),
                UUID.randomUUID(), CounterpartRecorder.ignoring(), dsl());

        assertThat(created.applied().fields().get("assignee").asText())
                .as("the canonical value is the identity, not either system's identifier (UM-7)")
                .isEqualTo(identity.toString());
        assertThat(target.drafts()).singleElement().satisfies(draft ->
                assertThat(draft.values()).anySatisfy(value -> {
                    assertThat(value.canonField()).isEqualTo("assignee");
                    assertThat(value.nativeValue().asText())
                            .as("the own system is written the login it knows the person by")
                            .isEqualTo("iivanov");
                }));
        assertThat(incidents).isEmpty();
    }

    @Test
    void aPersonTheTargetSystemDoesNotKnowGoesToTheFieldsOwnPolicy() {
        UUID flowId = flowMapping();
        // Only the source side's directory is imported: the platform knows who
        // the person is and has nothing to call them in the own system.
        registry.importDirectory(new UserDirectorySnapshot(JIRA, List.of(
                new UserDirectoryRecord("j-1", Map.of(UserMatchType.EMAIL, "ivan.ivanov@example.com")))));
        RecordingConnector target = new RecordingConnector();

        CreatedCounterpart created = creator(target).create(
                record(flowId, "EXT-1", """
                        {"summary": "an issue", "assigneeEmail": "Ivan.Ivanov@Example.com",
                         "watcherEmail": "Ivan.Ivanov@Example.com"}"""),
                UUID.randomUUID(), CounterpartRecorder.ignoring(), dsl());

        assertThat(created.applied().fields())
                .as("IL-22: the read side resolved the person, the write had no answer, so the target"
                        + " never got them — a snapshot claiming it did reads the source as unmoved once"
                        + " the registry learns them")
                .doesNotContainKey("assignee");

        assertThat(incidents)
                .as("`assignee` declares the incident policy, so its failure to write is reported")
                .singleElement()
                .satisfies(incident -> assertThat(incident.classifier()).isEqualTo(IncidentClassifier.USER_NOT_MAPPED));

        assertThat(target.drafts()).singleElement().satisfies(draft -> {
            assertThat(draft.values()).extracting(value -> value.canonField())
                    .as("the reported field is left out of the create, and the rest still goes")
                    .doesNotContain("assignee");
            assertThat(draft.values()).anySatisfy(value -> {
                assertThat(value.canonField()).isEqualTo("watcher");
                assertThat(value.nativeValue().asText())
                        .as("`watcher` declares a default on the same unmapped person — per field, D26")
                        .isEqualTo("unassigned");
            });
        });
    }

    /**
     * A declared {@code code} naming a classifier that is real and does not
     * admit the fields the raiser has in hand.
     *
     * <p>Nothing constrains {@code onUnmapped.code} to the vocabulary — the
     * schema asks for a non-empty string — and {@code MATCH_AMBIGUOUS} takes no
     * {@code nativeField}. Put unconditionally, that raised out of the report,
     * out of {@code draftOf} and out of {@code create} as a
     * {@code CounterpartNotAttemptedException}: the record was never
     * transferred, the next batch repeated it word for word, and the incident
     * that would have explained it was the thing that fell over.
     */
    @Test
    void aDeclaredCodeThatCannotCarryTheReportsFieldsStillLeavesARecordCreated() {
        UUID flowId = flowMapping("MATCH_AMBIGUOUS");
        registry.importDirectory(new UserDirectorySnapshot(JIRA, List.of(
                new UserDirectoryRecord("j-1", Map.of(UserMatchType.EMAIL, "ivan.ivanov@example.com")))));
        RecordingConnector target = new RecordingConnector();

        CreatedCounterpart created = creator(target).create(
                record(flowId, "EXT-1", """
                        {"summary": "an issue", "assigneeEmail": "Ivan.Ivanov@Example.com"}"""),
                UUID.randomUUID(), CounterpartRecorder.ignoring(), dsl());

        assertThat(created.applied()).isNotNull();
        assertThat(target.drafts())
                .as("a report that cannot be filed must not cost the record it is about")
                .hasSize(1);
        assertThat(incidents).singleElement().satisfies(incident -> {
            assertThat(incident.classifier()).isEqualTo(IncidentClassifier.MATCH_AMBIGUOUS);
            assertThat(incident.detail().fields())
                    .as("the field this classifier does not admit is dropped, not refused")
                    .doesNotContainKey("nativeField")
                    .containsKey("canonField");
        });
    }

    /**
     * A failure on the <em>read</em> names the side the record was read from.
     *
     * <p>Derived one way for both directions, half the incidents send an
     * operator to the other system to look for a value that exists only in this
     * one: {@code $resolveUser} failed on side B's spelling of a person, and
     * side B's record is where it has to be corrected.
     */
    @Test
    void anIncidentRaisedWhileReadingNamesTheSideTheRecordCameFrom() {
        UUID flowId = flowMapping();
        // Neither directory imported: the person cannot be resolved on the read.
        RecordingConnector target = new RecordingConnector();

        creator(target).create(
                record(flowId, "EXT-1", """
                        {"summary": "an issue", "assigneeEmail": "Ivan.Ivanov@Example.com"}"""),
                UUID.randomUUID(), CounterpartRecorder.ignoring(), dsl());

        assertThat(incidents).singleElement().satisfies(incident ->
                assertThat(incident.detail().fields())
                        .as("the record is read from B, and B is where the value to correct is")
                        .containsEntry("side", SideLabel.B.name()));
    }

    /**
     * Both catalogues imported and linked the way an operator would: one
     * snapshot per system, then one inference run over the flow's two
     * connectors.
     *
     * @return the identity the two directories' records came to share
     */
    private UUID bothDirectoriesImportedAndLinked() {
        registry.importDirectory(new UserDirectorySnapshot(JIRA, List.of(
                new UserDirectoryRecord("j-1", Map.of(
                        UserMatchType.EMAIL, "ivan.ivanov@example.com",
                        UserMatchType.LOGIN, "ivanov")))));
        registry.importDirectory(new UserDirectorySnapshot(OWN, List.of(
                new UserDirectoryRecord("o-1", Map.of(
                        UserMatchType.EMAIL, "IVAN.IVANOV@example.com",
                        UserMatchType.LOGIN, "iivanov")))));
        assertThat(registry.infer(JIRA, OWN).identitiesLinked())
                .as("the two spellings of one address differ only in case (F10)")
                .isEqualTo(1);

        return new UserMappingRepository()
                .findIdentity(dsl(), OWN, UserMatchType.LOGIN, "iivanov")
                .orElseThrow();
    }

    private LoadCounterpartCreator creator(RecordingConnector target) {
        return new LoadCounterpartCreator(
                configs,
                Connectors.of(Map.of(OWN, target, JIRA, target)),
                resolvers,
                EnumDictionaries.empty(),
                CrossFlowValueSource.noSubscriptions(),
                new RevisionReplayProgressRepository(),
                (ctx, incident) -> incidents.add(incident));
    }

    private static LoadedRecord record(UUID flowId, String id, String payload) {
        return new LoadedRecord(flowId, TASK, SideLabel.B,
                new ExternalEntity(id, Instant.parse("2026-01-01T00:00:00Z"), false, document(payload)));
    }

    /**
     * Side B (jira) is read and side A (the own system) is written. The two
     * sides match on different kinds of identifier on purpose: jira identifies
     * people by address, the own system by login, and one directory serves both
     * channels of a field on the side it belongs to.
     */
    private UUID flowMapping() {
        return flowMapping("USER_NOT_MAPPED");
    }

    private UUID flowMapping(String declaredCodeOnWrite) {
        return flow("""
                {"sides": {"A": {"connector": "own-system", "own": true},
                           "B": {"connector": "jira"}},
                 "selections": {"task": {"mappings": {
                    "A": {"canonFields": {
                            "title": {"kind": "scalar"},
                            "assignee": {"kind": "user",
                                         "onUnmapped": {"policy": "incident", "code": "%s"}},
                            "watcher": {"kind": "user",
                                        "onUnmapped": {"policy": "defaultValue", "value": "unassigned"}}
                          },
                          "read": {
                            "title": [{"nativeField": "name", "expression": "name"}],
                            "assignee": [{"nativeField": "assigneeLogin",
                                          "expression": "$resolveUser(assigneeLogin, 'login')"}],
                            "watcher": [{"nativeField": "watcherLogin",
                                         "expression": "$resolveUser(watcherLogin, 'login')"}]
                          },
                          "write": {
                            "title": [{"nativeField": "name", "expression": "$"}],
                            "assignee": [{"nativeField": "assigneeLogin",
                                          "expression": "$resolveUser($, 'login', true)"}],
                            "watcher": [{"nativeField": "watcherLogin",
                                         "expression": "$resolveUser($, 'login', true)"}]
                          }},
                    "B": {"canonFields": {
                            "title": {"kind": "scalar"},
                            "assignee": {"kind": "user",
                                         "onUnmapped": {"policy": "incident", "code": "USER_NOT_MAPPED"}},
                            "watcher": {"kind": "user",
                                        "onUnmapped": {"policy": "defaultValue", "value": "unassigned"}}
                          },
                          "read": {
                            "title": [{"nativeField": "summary", "expression": "summary"}],
                            "assignee": [{"nativeField": "assigneeEmail",
                                          "expression": "$resolveUser(assigneeEmail, 'email')"}],
                            "watcher": [{"nativeField": "watcherEmail",
                                         "expression": "$resolveUser(watcherEmail, 'email')"}]
                          },
                          "write": {
                            "title": [{"nativeField": "summary", "expression": "$"}],
                            "assignee": [{"nativeField": "assigneeEmail",
                                          "expression": "$resolveUser($, 'email', true)"}],
                            "watcher": [{"nativeField": "watcherEmail",
                                         "expression": "$resolveUser($, 'email', true)"}]
                          }}}}}}""".formatted(declaredCodeOnWrite));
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
