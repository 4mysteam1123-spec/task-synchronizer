package org.tasksyncronizer.core.initialload;

import org.tasksyncronizer.core.enumdictionary.EnumDictionaries;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.usermapping.UserIdentityResolvers;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task 10.2/10.3: what a load reports about itself is counted in <em>writes</em>
 * to the target system, not in entities (D89).
 *
 * <p>The two differ by the depth of the source's history, which is the whole
 * risk §11 names: an estimate per entity under-counts a deep history by an
 * order of magnitude, and an operator plans a maintenance window from it.
 */
class LoadProgressReportingTest extends AbstractInitialLoadPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";

    private final FlowConfigRepository configs = new FlowConfigRepository();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    @Test
    void oneEntityWithThreeRevisionsCountsAsThreeWrites() {
        UUID flowId = flowMapping();
        RevisionCapableFake system = new RevisionCapableFake()
                .withRevision("r1", "first draft", "open")
                .withRevision("r2", "second draft", "open")
                .withRevision("r3", "third draft", "in-progress");

        creator(system).create(record(flowId, "EXT-1"), UUID.randomUUID(), CounterpartRecorder.ignoring(), dsl());

        assertThat(meters.get("initial_load.writes").tag("flow", flowId.toString()).counter().count())
                .as("one create and two updates, which is what the target system's rate limit sees")
                .isEqualTo(3.0);
    }

    @Test
    void anEntityWithoutHistoryCountsAsOneWrite() {
        UUID flowId = flowMapping();
        RevisionCapableFake system = new RevisionCapableFake().withRevision("r1", "only draft", "open");

        creator(system).create(record(flowId, "EXT-1"), UUID.randomUUID(), CounterpartRecorder.ignoring(), dsl());

        assertThat(meters.get("initial_load.writes").tag("flow", flowId.toString()).counter().count())
                .isEqualTo(1.0);
    }

    @Test
    void aRevisionThatChangesNothingThisFlowMapsIsNoWriteAtAll() {
        UUID flowId = flowMapping();
        RevisionCapableFake system = new RevisionCapableFake()
                .withRevision("r1", "first draft", "open")
                .withRevision("r2", "first draft", "in-progress");

        creator(system).create(record(flowId, "EXT-1"), UUID.randomUUID(), CounterpartRecorder.ignoring(), dsl());

        assertThat(meters.get("initial_load.writes").tag("flow", flowId.toString()).counter().count())
                .as("this flow maps no status, so the second revision has nothing to send; an empty "
                        + "update is a round trip that changes nothing (D99)")
                .isEqualTo(1.0);
    }

    private LoadCounterpartCreator creator(RevisionCapableFake system) {
        return new LoadCounterpartCreator(
                configs,
                Connectors.of(Map.of("own-system", system, "jira", system)),
                UserIdentityResolvers.empty(),
                EnumDictionaries.empty(),
                CrossFlowValueSource.noSubscriptions(),
                new RevisionReplayProgressRepository(),
                IncidentIntake.logging(),
                LoadMetrics.micrometer(meters));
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
                    "A": {"canonFields": {
                            "title": {"kind": "scalar"}
                          },
                          "read": {
                            "title": [{"nativeField": "name", "expression": "name"}]
                          },
                          "write": {
                            "title": [{"nativeField": "name", "expression": "$"}]
                          }},
                    "B": {"canonFields": {
                            "title": {"kind": "scalar"}
                          },
                          "read": {
                            "title": [{"nativeField": "summary", "expression": "summary"}]
                          },
                          "write": {
                            "title": [{"nativeField": "summary", "expression": "$"}]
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
}
