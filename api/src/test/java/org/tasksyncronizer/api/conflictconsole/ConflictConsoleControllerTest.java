package org.tasksyncronizer.api.conflictconsole;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.tasksyncronizer.api.ApiErrors;
import org.tasksyncronizer.core.changeapplication.DiscardedValue;
import org.tasksyncronizer.core.conflictconsole.DiscardedValueRead;
import org.tasksyncronizer.core.conflictresolution.DiscardedValueRepository;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.orchestration.FlowRepository;
import org.tasksyncronizer.core.pair.EntityPairIdentity;
import org.tasksyncronizer.core.pair.EntityPairRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * What the conflict console hands out over HTTP (OCC-1), over the real read and
 * the real migrated schema — the shape the browser gets.
 */
class ConflictConsoleControllerTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Instant NOON = Instant.parse("2026-09-23T12:00:00Z");

    private DSLContext dsl;
    private DiscardedValueRepository journal;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        journal = new DiscardedValueRepository(Clock.fixed(NOON, ZoneOffset.UTC));
        mvc = MockMvcBuilders.standaloneSetup(new ConflictConsoleController(
                        dsl, new DiscardedValueRead(), Clock.fixed(NOON.plusSeconds(60), ZoneOffset.UTC)))
                .setControllerAdvice(new ApiErrors())
                .build();
    }

    @Test
    @DisplayName("OCC-1.1/OCC-1.2: a pair's journal names the value and whether its write was confirmed")
    void aPairsJournal() throws Exception {
        UUID flowId = newFlow();
        UUID pairId = newPair(flowId);
        DiscardedValue row = DiscardedValue.resolvedByMaster(
                flowId, "task", pairId, "title", TextNode.valueOf("lost"), NOON);
        journal.record(dsl, row);

        JsonNode body = body(mvc.perform(get("/api/console/pairs/{id}/discarded", pairId)));

        assertThat(body).hasSize(1);
        assertThat(body.get(0).path("canonField").asText()).isEqualTo("title");
        assertThat(body.get(0).path("kind").asText()).isEqualTo("MASTER_RESOLUTION");
        assertThat(body.get(0).path("value").asText()).isEqualTo("lost");
        assertThat(body.get(0).has("confirmed"))
                .as("the shell reads this key; an absent one reads as false on every row")
                .isTrue();
        assertThat(body.get(0).path("confirmed").asBoolean()).isFalse();
        assertThat(body.get(0).path("pairExists").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("CR-8.2: a row whose write was confirmed is handed out as confirmed")
    void aConfirmedRowReadsConfirmed() throws Exception {
        UUID flowId = newFlow();
        UUID pairId = newPair(flowId);
        DiscardedValue row = DiscardedValue.resolvedByMaster(
                flowId, "task", pairId, "title", TextNode.valueOf("lost"), NOON);
        journal.record(dsl, row);
        journal.confirm(dsl, List.of(row));

        JsonNode body = body(mvc.perform(get("/api/console/pairs/{id}/discarded", pairId)));

        assertThat(body.get(0).path("confirmed").isBoolean()).isTrue();
        assertThat(body.get(0).path("confirmed").asBoolean()).isTrue();
        assertThat(body.get(0).path("confirmedAt").isNull()).isFalse();
    }

    @Test
    @DisplayName("OCC-1: the flow's list defaults to a period and takes a named one")
    void aFlowsJournalOverAPeriod() throws Exception {
        UUID flowId = newFlow();
        UUID pairId = newPair(flowId);
        journal.record(dsl, DiscardedValue.replayStopped(flowId, "task", pairId, "status", NOON));

        JsonNode byDefault = body(mvc.perform(get("/api/console/flows/{id}/discarded", flowId)));
        JsonNode later = body(mvc.perform(get("/api/console/flows/{id}/discarded", flowId)
                .param("since", NOON.plusSeconds(1).toString())));

        assertThat(byDefault.path("fields").get(0).path("canonField").asText()).isEqualTo("status");
        assertThat(byDefault.path("totalRows").asLong()).isEqualTo(1);
        assertThat(later.path("fields")).isEmpty();
        assertThat(later.has("since"))
                .as("the answer names the period it covers")
                .isTrue();
    }

    @Test
    @DisplayName("OCC-1: a period that is not an instant is the caller's mistake, not the service's")
    void aMalformedPeriodIsABadRequest() throws Exception {
        int status = mvc.perform(get("/api/console/flows/{id}/discarded", UUID.randomUUID())
                .param("since", "yesterday")).andReturn().getResponse().getStatus();

        assertThat(status).isEqualTo(400);
    }

    private JsonNode body(ResultActions actions) throws Exception {
        MvcResult result = actions.andReturn();
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        return MAPPER.readTree(result.getResponse().getContentAsString());
    }

    private UUID newFlow() {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl).create(flowId);
        return flowId;
    }

    private UUID newPair(UUID flowId) {
        return new EntityPairRepository().createPending(dsl,
                new EntityPairIdentity(flowId, "task", null, "EXT-" + UUID.randomUUID()), NOON).id();
    }
}
