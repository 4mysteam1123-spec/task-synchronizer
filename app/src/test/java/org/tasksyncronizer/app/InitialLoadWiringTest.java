package org.tasksyncronizer.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.tasksyncronizer.core.flowconfig.FlowConfigSaveResult;
import org.tasksyncronizer.core.flowconfig.FlowConfigService;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.initialload.InitialLoadBatchBudget;
import org.tasksyncronizer.core.initialload.LoadedRecordSink;
import org.tasksyncronizer.core.orchestration.FlowJobHandlerRegistration;
import org.tasksyncronizer.core.orchestration.FlowRepository;
import org.tasksyncronizer.core.orchestration.FlowJobKind;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.InstanceOfAssertFactories.type;

/**
 * initial-load's plug into the deployed service: the batch handler the
 * scheduler routes under the flow's advisory lock (D34).
 *
 * <p>A job kind with no handler is one the scheduler refuses to run, so the
 * registration is part of the capability rather than an afterthought of the
 * assembly module — even though nothing schedules it yet.
 */
@Testcontainers
class InitialLoadWiringTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    void theDeployedServiceRegistersTheInitialLoadBatch() {
        try (ConfigurableApplicationContext context = start()) {
            assertThat(context.getBeansOfType(FlowJobHandlerRegistration.class).values())
                    .extracting(FlowJobHandlerRegistration::kind)
                    .contains(FlowJobKind.INITIAL_LOAD);
        }
    }

    /**
     * IL-18.3. The rejection is the general rule of the registry applied — a
     * key no capability claims is refused by name — and it is asserted through
     * the save path rather than through the registry, because "no descriptor is
     * registered" and "a document declaring it cannot be saved" are two claims
     * and only the second is the requirement.
     */
    @Test
    void aDocumentDeclaringTheRemovedMatchingSectionIsRejectedByTheNameOfItsKey() {
        try (ConfigurableApplicationContext context = start()) {
            DSLContext dsl = context.getBean(DSLContext.class);
            UUID flowId = UUID.randomUUID();
            new FlowRepository(dsl).create(flowId);

            FlowConfigSaveResult result = context.getBean(FlowConfigService.class).save(dsl, flowId, document("""
                    {"sides": {"A": {"connector": "sferaTasks", "own": true},
                               "B": {"connector": "msTfs"}},
                     "selections": {"task": {"initialLoad": {
                        "matchBy": [{"A": {"nativeField": "name"}, "B": {"nativeField": "System.Id"}}]}}}}"""), 0);

            assertThat(result)
                    .asInstanceOf(type(FlowConfigSaveResult.Rejected.class))
                    .satisfies(rejected -> assertThat(rejected.violations())
                            .as("a flow that pairs by a declared key is behavior no deployed capability "
                                    + "implements, and configuring it is refused rather than ignored")
                            .anySatisfy(violation -> assertThat(violation.toString())
                                    .contains("initialLoad")));
        }
    }

    @Test
    void aDeploymentWithNoConnectorsStillStartsAndServesNone() {
        try (ConfigurableApplicationContext context = start()) {
            assertThat(context.getBean(Connectors.class).byName("jira"))
                    .as("connectors are added as modules; a deployment running none is not broken")
                    .isEmpty();
        }
    }

    @Test
    void everyRecordReadGoesThroughMatching() {
        try (ConfigurableApplicationContext context = start()) {
            assertThat(context.getBean(LoadedRecordSink.class))
                    .as("the sink is the one seam; the deployment must not invent a second one")
                    .isInstanceOf(org.tasksyncronizer.core.initialload.LoadMatcher.class);
        }
    }

    @Test
    void theDeployedServiceCreatesCounterpartsThroughTheFlowsOwnMapping() {
        try (ConfigurableApplicationContext context = start()) {
            assertThat(context.getBean(org.tasksyncronizer.core.initialload.CounterpartCreator.class))
                    .as("a record with no counterpart is created through the flow's write expressions, "
                            + "replaying the source's history where the connector offers one (D84)")
                    .isInstanceOf(org.tasksyncronizer.core.initialload.LoadCounterpartCreator.class);
        }
    }

    @Test
    void theDeployedServiceFinishesInterruptedReplays() {
        try (ConfigurableApplicationContext context = start()) {
            assertThat(context.getBean(org.tasksyncronizer.core.initialload.ReplayResumer.class))
                    .as("without this pass an entity stays at the revision the process died on, "
                            + "and nothing ever looks at it again")
                    .isInstanceOf(org.tasksyncronizer.core.initialload.LoadReplayResumer.class);
        }
    }

    /**
     * #88. The batch budget is the deployment's, like every neighbouring budget
     * ({@code tasksyncronizer.deletions.reads}, {@code .coverage.records}): a
     * deployment that must read a fragile external system gently has to be able
     * to shrink a batch without rebuilding the artifact.
     */
    @Test
    void theBatchBudgetHasDocumentedDefaults() {
        try (ConfigurableApplicationContext context = start()) {
            assertThat(context.getBean(InitialLoadBatchBudget.class))
                    .isEqualTo(InitialLoadBatchBudget.of(500, Duration.ofMinutes(2), 200));
        }
    }

    @Test
    void theBatchBudgetIsSetByTheDeployment() {
        try (ConfigurableApplicationContext context = start(
                "tasksyncronizer.initial-load.records=5",
                "tasksyncronizer.initial-load.time=PT10S",
                "tasksyncronizer.initial-load.revisions=3")) {
            assertThat(context.getBean(InitialLoadBatchBudget.class))
                    .isEqualTo(InitialLoadBatchBudget.of(5, Duration.ofSeconds(10), 3));
        }
    }

    @Test
    void aBudgetThatCouldNeverFinishALoadStopsTheNodeFromStarting() {
        assertThatThrownBy(() -> start("tasksyncronizer.initial-load.records=0").close())
                .as("a batch that reads no records never finishes a load, and says so to nobody;"
                        + " refused at startup it is one line in front of the operator who set it")
                .hasStackTraceContaining("a batch that reads no records never finishes a load");
    }

    private static JsonNode document(String json) {
        try {
            return new ObjectMapper().readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static ConfigurableApplicationContext start(String... settings) {
        return new SpringApplicationBuilder(Application.class)
                .web(WebApplicationType.NONE)
                .properties(
                        "spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                        "spring.datasource.username=" + POSTGRES.getUsername(),
                        "spring.datasource.password=" + POSTGRES.getPassword())
                .properties(settings)
                .run();
    }
}
