package org.tasksyncronizer.api.coverage;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.tasksyncronizer.api.ApiErrors;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.coverage.CoverageBudget;
import org.tasksyncronizer.core.coverage.CoverageDictionaries;
import org.tasksyncronizer.core.coverage.CoveragePassRepository;
import org.tasksyncronizer.core.coverage.CoveragePasses;
import org.tasksyncronizer.core.coverage.CoverageRetention;
import org.tasksyncronizer.core.coverage.CoverageReports;
import org.tasksyncronizer.core.coverage.CoverageUsers;
import org.tasksyncronizer.core.coverage.MappingCoverage;
import org.tasksyncronizer.core.coverage.RunningFlows;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.orchestration.FlowRepository;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * What the coverage surface answers over HTTP (COV-2, COV-4, COV-17, COV-18).
 *
 * <p>Over the real service and the real migrated schema, the shape every
 * surface test in this tree has and for the same reason: what is checked is
 * what the browser will get, not what an {@code ObjectMapper} with settings of
 * one's choosing would produce.
 */
class MappingCoverageControllerTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Instant NOON = Instant.parse("2026-09-15T12:00:00Z");
    private static final String TASK = "task";

    private static final String DOCUMENT = """
            {"sides": {"A": {"connector": "sferaTasks", "own": true},
                       "B": {"connector": "msTfs"}},
             "selections": {"task": {"mappings": {
                "A": {"enumMap": {}, "canonFields": {"title": {"kind": "scalar"}},
                      "read": {}, "write": {"title": "name"}},
                "B": {"enumMap": {},
                      "canonFields": {"title": {"kind": "scalar"},
                                      "status": {"kind": "enum", "onUnmapped": {"policy": "incident"}}},
                      "read": {"title": "summary",
                               "status": [{"nativeField": "state", "expression": "$mapEnum(state)"}]},
                      "write": {}}}}}}""";

    private DSLContext dsl;
    private UUID flowId;
    private MockMvc mvc;

    private String coverage() {
        return "/api/admin/flows/" + flowId + "/coverage/" + TASK + "/B";
    }

    @BeforeEach
    void setUp() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        flowId = UUID.randomUUID();
        new FlowRepository(dsl).create(flowId);
        FlowConfigRepository configs = new FlowConfigRepository();
        configs.save(dsl, flowId, json(DOCUMENT), 0);
        InMemoryConnector tfs = InMemoryConnector.builder().pageSize(10).build().seedAll(List.of(
                new ExternalEntity("EXT-1", NOON, false, json("""
                        {"summary": "веха", "state": "frozen"}"""))));
        mvc = mvcServing(configs, tfs, RunningFlows.none());
    }

    private MockMvc mvcServing(
            FlowConfigRepository configs, InMemoryConnector tfs, RunningFlows running) {

        CoveragePassRepository passes = new CoveragePassRepository();
        Connectors connectors = Connectors.of(Map.of(
                "sferaTasks", InMemoryConnector.builder().build(), "msTfs", tfs));
        MappingCoverage coverage = new MappingCoverage(
                dsl, configs, passes, connectors, running,
                CoverageUsers.empty(), CoverageDictionaries.none(),
                CrossFlowValueSource.noSubscriptions(),
                new CoverageBudget(200, Duration.ofSeconds(30)),
                Clock.fixed(NOON, ZoneOffset.UTC));
        CoverageReports reports = new CoverageReports(dsl, configs, passes,
                CoverageUsers.empty(), CoverageDictionaries.none(),
                CrossFlowValueSource.noSubscriptions(), 1000);
        CoveragePasses lifetimes = new CoveragePasses(passes,
                new CoverageRetention(Duration.ofMinutes(30), Duration.ofDays(7)),
                Clock.fixed(NOON, ZoneOffset.UTC));
        return MockMvcBuilders
                .standaloneSetup(new MappingCoverageController(
                        coverage, reports, configs, lifetimes, dsl))
                .setControllerAdvice(new ApiErrors())
                .build();
    }

    @Test
    @DisplayName("COV-2: starting and paging answer where the enumeration stands, and what a page costs")
    void startingAndPagingAnswerWhereTheEnumerationStands() throws Exception {
        JsonNode begun = body(mvc.perform(post(coverage())).andReturn());

        assertThat(begun.path("enumerationComplete").asBoolean()).isFalse();
        assertThat(begun.path("recordsEnumerated").asLong()).isZero();
        assertThat(begun.path("nextPageReadsAtMost").asInt())
                .as("each page names the cost of the next before it is spent (COV-2, DRY-8)")
                .isEqualTo(200);

        JsonNode paged = body(mvc.perform(post(coverage() + "/page")).andReturn());
        assertThat(paged.path("recordsEnumerated").asLong()).isEqualTo(1);
        assertThat(paged.path("enumerationComplete").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("COV-4/COV-17: the report names the asymmetry and all four caveats")
    void theReportNamesTheAsymmetryAndTheCaveats() throws Exception {
        mvc.perform(post(coverage()));
        mvc.perform(post(coverage() + "/page"));

        JsonNode report = body(mvc.perform(get(coverage())).andReturn());

        assertThat(report.path("enumerationComplete").asBoolean()).isTrue();
        assertThat(report.path("noUncoveredValuesFound").asBoolean()).isFalse();
        assertThat(report.path("uncoveredValues")).hasSize(1);
        assertThat(report.path("uncoveredValues").get(0).path("nativeValue").asText())
                .isEqualTo("frozen");
        assertThat(report.path("uncoveredValues").get(0).path("exampleExternalId").asText())
                .as("the row names a record the value was met on, so the next question — show"
                        + " me such a record — has an answer (COV-8)")
                .isEqualTo("EXT-1");
        assertThat(report.path("caveats"))
                .as("the four sentences come from the surface, never composed by the shell")
                .hasSize(4);
        assertThat(report.path("caveats").get(0).path("text").asText()).isNotBlank();
    }

    @Test
    @DisplayName("COV-4.1: a report read mid-enumeration says how many, never how many of how many")
    void aReportReadMidEnumerationNeverSaysHowManyOfHowMany() throws Exception {
        mvc.perform(post(coverage()));

        JsonNode report = body(mvc.perform(get(coverage())).andReturn());

        assertThat(report.path("enumerationComplete").asBoolean()).isFalse();
        assertThat(report.path("noUncoveredValuesFound").asBoolean()).isFalse();
        assertThat(report.has("recordsInSelection"))
                .as("no connector's Page carries a total, and inventing one would mean"
                        + " extending the D8 contract for a progress line (COV-4)")
                .isFalse();
    }

    @Test
    @DisplayName("COV-18.1: an enumeration is refused for a running flow, and the refusal says where to look")
    void anEnumerationIsRefusedForARunningFlow() throws Exception {
        FlowConfigRepository configs = new FlowConfigRepository();
        MockMvc running = mvcServing(configs,
                InMemoryConnector.builder().build(), Set.of(flowId)::contains);

        MvcResult result = running.perform(post(coverage())).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(409);
        JsonNode error = body(result);
        assertThat(error.path("reason").asText()).isEqualTo("FLOW_IS_ACTIVE");
        assertThat(error.path("message").asText())
                .as("at a running flow an unmapped value arrives on its own, as an incident"
                        + " about the value — the refusal has to say so (COV-18.1)")
                .contains("инцидент");
    }

    @Test
    @DisplayName("UI-23.1: what holds the document is read where the screen needs it")
    void whatHoldsTheDocumentIsReadWhereTheScreenNeedsIt() throws Exception {
        JsonNode idle = body(mvc.perform(
                get("/api/admin/flows/" + flowId + "/coverage")).andReturn());
        assertThat(idle.path("running")).isEmpty();
        assertThat(idle.path("nextPageReadsAtMost").asInt()).isEqualTo(200);

        mvc.perform(post(coverage()));

        JsonNode holding = body(mvc.perform(
                get("/api/admin/flows/" + flowId + "/coverage")).andReturn());
        assertThat(holding.path("running")).hasSize(1);
        assertThat(holding.path("running").get(0).path("selection").asText()).isEqualTo(TASK);
        assertThat(holding.path("running").get(0).path("side").asText()).isEqualTo("B");
    }

    @Test
    @DisplayName("COV-13.2: cancelling releases the enumeration, and a second cancel says there is none")
    void cancellingReleasesTheEnumeration() throws Exception {
        mvc.perform(post(coverage()));

        assertThat(mvc.perform(delete(coverage())).andReturn().getResponse().getStatus())
                .isEqualTo(204);
        assertThat(mvc.perform(delete(coverage())).andReturn().getResponse().getStatus())
                .isEqualTo(404);
        assertThat(mvc.perform(get(coverage())).andReturn().getResponse().getStatus())
                .as("no enumeration has run is not the same answer as nothing is uncovered")
                .isEqualTo(404);
    }

    @Test
    @DisplayName("COV-10.1: the static half is answered without reading any external system")
    void theStaticHalfIsAnsweredWithoutReadingAnything() throws Exception {
        JsonNode statically = body(mvc.perform(
                get("/api/admin/flows/" + flowId + "/coverage/static")).andReturn());

        assertThat(statically.path("selections")).hasSize(1);
        assertThat(statically.path("selections").get(0).path("selection").asText()).isEqualTo(TASK);
        assertThat(statically.path("selections").get(0).path("carriedByNoDirection"))
                .as("status is read on B and declared by nobody on A: no direction carries it")
                .hasSize(1);
    }

    private static JsonNode body(MvcResult result) {
        try {
            return MAPPER.readTree(result.getResponse().getContentAsString());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static JsonNode json(String value) {
        try {
            return MAPPER.readTree(value);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
