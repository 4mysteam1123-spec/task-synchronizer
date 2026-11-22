package org.tasksyncronizer.api.conflictdecisions;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.tasksyncronizer.api.ApiErrors;
import org.tasksyncronizer.core.conflictdecisions.PairDecisions;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.flowadmin.FlowStateRepository;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.IncidentDetail;
import org.tasksyncronizer.core.operatorconsole.OperatorJournal;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
import org.tasksyncronizer.core.operatorconsole.ResolutionRepository;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;
import org.tasksyncronizer.core.orchestration.FlowRepository;
import org.tasksyncronizer.core.pair.EntityPairIdentity;
import org.tasksyncronizer.core.pair.EntityPairRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * The four forms of decision about one pair over HTTP (DEC-2 … DEC-5, OPS-8),
 * over the real acceptance and the real migrated schema.
 */
class ConflictDecisionsControllerTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Instant NOON = Instant.parse("2026-10-01T12:00:00Z");

    private DSLContext dsl;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        PairDecisions decisions = new PairDecisions(dsl, new SyncIncidentRepository(),
                new ResolutionRepository(), OperatorJournal.none(), new FlowStateRepository(),
                new EntityPairRepository(), new FlowConfigRepository(),
                Connectors.of(Map.of("own-system", InMemoryConnector.builder().build(),
                        "jira", InMemoryConnector.builder().build())),
                "operator", Clock.fixed(NOON, ZoneOffset.UTC));
        mvc = MockMvcBuilders.standaloneSetup(new ConflictDecisionsController(decisions,
                        dsl, new ResolutionRepository()))
                .setControllerAdvice(new ApiErrors())
                .build();
    }

    @Test
    @DisplayName("OPS-8, DEC-2: a side taken is 202 — accepted and waiting for a tick — and the card reads it")
    void aSideTakenIsAccepted() throws Exception {
        UUID flowId = newFlow();
        UUID pairId = newPair(flowId);
        UUID incidentId = diverged(flowId, pairId, "NoMasterDeclared");

        JsonNode accepted = json(mvc.perform(post("/api/console/incidents/{id}/take-side", incidentId)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"side": "A", "shown": {"snapshot": "s", "a": "x", "b": "y"},
                         "reason": "A is right"}""")), 202);

        assertThat(accepted.path("flowIsRunning").asBoolean()).isFalse();
        assertThat(accepted.path("status").asText()).contains("will not be applied until");

        JsonNode decisions = json(mvc.perform(get("/api/console/pairs/{id}/decisions", pairId)), 200);
        assertThat(decisions).hasSize(1);
        assertThat(decisions.get(0).path("action").asText()).isEqualTo("TAKE_SIDE");
        assertThat(decisions.get(0).path("outcome").isNull())
                .as("accepted is not applied, and applied is not carried out (DEC-7)")
                .isTrue();
    }

    @Test
    @DisplayName("DEC-2.2: a refusal on submission is 409 with the refusal as the reason")
    void aRefusalIsAConflictNamingWhy() throws Exception {
        UUID flowId = newFlow();
        UUID pairId = newPair(flowId);
        UUID incidentId = diverged(flowId, pairId, "DirectionSuppressed");

        JsonNode refused = json(mvc.perform(post("/api/console/incidents/{id}/take-side", incidentId)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"side": "A", "shown": {"a": "x", "b": "y"}, "reason": "because"}""")), 409);

        assertThat(refused.path("reason").asText()).isEqualTo("DIRECTION_SUPPRESSED");
    }

    @Test
    @DisplayName("DEC-8: a destructive form without a reason is the caller's to fix — 400")
    void aMissingReasonIsIncomplete() throws Exception {
        UUID flowId = newFlow();
        UUID incidentId = diverged(flowId, newPair(flowId), "NoMasterDeclared");

        JsonNode refused = json(mvc.perform(post("/api/console/incidents/{id}/take-side", incidentId)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"side": "A", "shown": {"a": "x", "b": "y"}}""")), 400);

        assertThat(refused.path("reason").asText()).isEqualTo("INCOMPLETE_RESOLUTION");
    }

    @Test
    @DisplayName("DEC-5: a pair is re-read; a pair nobody has is 404")
    void aPairIsReread() throws Exception {
        UUID flowId = newFlow();
        UUID pairId = newPair(flowId);

        json(mvc.perform(post("/api/console/pairs/{id}/reread", pairId)), 202);
        JsonNode missing = json(mvc.perform(post("/api/console/pairs/{id}/reread", UUID.randomUUID())), 404);

        assertThat(missing.path("reason").asText()).isEqualTo("NO_SUCH_PAIR");
    }

    private static JsonNode json(ResultActions actions, int status) throws Exception {
        MvcResult result = actions.andReturn();
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(status);
        return MAPPER.readTree(result.getResponse().getContentAsString());
    }

    private UUID diverged(UUID flowId, UUID pairId, String errorType) {
        SyncIncidentRepository incidents = new SyncIncidentRepository();
        incidents.raise(dsl, RaisedIncident.onPair(flowId, "task", pairId, SideLabel.B, "EXT-1", "OWN-1",
                IncidentDetail.of(IncidentClassifier.BOTH_SIDES_DIVERGED, Map.of(
                        "canonField", "title", "errorType", errorType, "message", "m"))), NOON);
        return incidents.open(dsl, flowId).get(0).id();
    }

    private UUID newFlow() throws Exception {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl).create(flowId);
        new FlowConfigRepository().save(dsl, flowId, MAPPER.readTree("""
                {"sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                 "selections": {"task": {"mappings": {"A": {"canonFields": {}}, "B": {"canonFields": {}}}}}}"""),
                0);
        return flowId;
    }

    private UUID newPair(UUID flowId) {
        UUID id = new EntityPairRepository().createPending(dsl,
                new EntityPairIdentity(flowId, "task", "OWN-1", "EXT-" + UUID.randomUUID()), NOON).id();
        dsl.execute("update entity_pair set state = 'NEEDS_ATTENTION' where id = ?", id);
        return id;
    }
}
