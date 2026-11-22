package org.tasksyncronizer.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.tasksyncronizer.core.flowadmin.FlowState;
import org.tasksyncronizer.core.flowadmin.FlowStateRepository;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.FlowConfigSaveResult;
import org.tasksyncronizer.core.flowconfig.FlowConfigService;
import org.tasksyncronizer.core.flowconfig.FlowConfigStartupValidation;
import org.tasksyncronizer.core.flowconfig.FlowValidationReport;
import org.tasksyncronizer.core.flowconfig.SectionDescriptor;
import org.tasksyncronizer.core.flowconfig.SectionLevel;
import org.tasksyncronizer.core.flowconfig.SectionSchemaRegistry;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * D11 has to run in a deployment, not only in a test that constructs the
 * validator by hand. This pins the wiring: the save path and the startup pass
 * are beans of the running service, and a capability's registered section
 * reaches the registry the service validates against.
 */
@Testcontainers
class FlowConfigWiringTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * Startup validation's subject is "every active flow", so each test needs
     * the set of flows to be exactly the ones it created. The container is
     * shared for the class; the rows are not.
     */
    @BeforeEach
    void clearFlows() throws SQLException {
        try (Connection connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("truncate table flow cascade");
        } catch (SQLException e) {
            // No context has started yet, so Flyway has not created the table.
            if (!"42P01".equals(e.getSQLState())) {
                throw e;
            }
        }
    }

    private static final String VALID = """
            {
              "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
              "selections": {"task": {"scopes": [{"name": "project-x"}]}}
            }
            """;

    @Test
    void theSavePathAndTheStartupPassAreBothWiredIntoTheRunningService() {
        try (ConfigurableApplicationContext context = startWithDatabase()) {
            // V5__flow_config.sql ran as part of startup, or none of this works.
            DSLContext dsl = context.getBean(DSLContext.class);
            UUID flowId = UUID.randomUUID();
            dsl.execute("insert into flow (id) values (?)", flowId);

            FlowConfigSaveResult result = context.getBean(FlowConfigService.class)
                    .save(dsl, flowId, document(VALID), 0L);
            assertThat(result).isInstanceOf(FlowConfigSaveResult.Saved.class);
            // Валидация при старте покрывает потоки, чьё желаемое состояние —
            // активное (FC-6): у остановленного документ не исполняется ни
            // одним заданием.
            activate(context, flowId);

            List<FlowValidationReport> reports =
                    context.getBean(FlowConfigStartupValidation.class).validateActiveFlows();
            assertThat(reports)
                    .as("the startup half of D11 runs against what the save path stored")
                    .singleElement()
                    .satisfies(report -> {
                        assertThat(report.flowId()).isEqualTo(flowId);
                        assertThat(report.valid()).isTrue();
                    });
        }
    }

    /**
     * Желаемое состояние — {@code ACTIVE}, записанное единственной точкой входа
     * (FAPI-4): валидация при старте отбирает потоки по нему, а не по наличию
     * документа.
     */
    private static void activate(ConfigurableApplicationContext context, UUID flowId) {
        context.getBean(FlowStateRepository.class)
                .transitionTo(context.getBean(DSLContext.class), flowId, FlowState.ACTIVE);
    }

    @Test
    void aCapabilitysRegisteredSectionReachesTheRegistryTheServiceValidatesAgainst() {
        try (ConfigurableApplicationContext context = startWithDatabase()) {
            assertThat(context.getBean(SectionSchemaRegistry.class).find("scopes"))
                    .as("a capability registers its section as a bean next to the code that reads it;"
                            + " the wiring module never names it")
                    .isPresent();

            DSLContext dsl = context.getBean(DSLContext.class);
            UUID flowId = UUID.randomUUID();
            dsl.execute("insert into flow (id) values (?)", flowId);

            FlowConfigSaveResult result = context.getBean(FlowConfigService.class).save(dsl, flowId, document("""
                    {
                      "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                      "selections": {"task": {"scopes": [{"name": 42}]}}
                    }
                    """), 0L);

            assertThat(result)
                    .as("the registered schema is enforced by the deployed service, not only in its"
                            + " owner's unit tests")
                    .isInstanceOf(FlowConfigSaveResult.Rejected.class);
        }
    }

    @Test
    void aStoredDocumentInvalidatedUnderneathIsReportedAtStartup() {
        UUID flowId = UUID.randomUUID();
        try (ConfigurableApplicationContext context = startWithDatabase()) {
            DSLContext dsl = context.getBean(DSLContext.class);
            dsl.execute("insert into flow (id) values (?)", flowId);
            // Stored without going through the save path: the document was
            // acceptable when it was written, and the deployment changed
            // underneath it — here, the capability owning `scopes` is gone.
            new FlowConfigRepository().save(dsl, flowId, document(VALID), 0L);
            activate(context, flowId);
        }

        // Restarted without the capability that registered `scopes`.
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(Application.class)
                .web(WebApplicationType.NONE)
                .properties(databaseProperties().toArray(String[]::new))
                .run()) {

            assertThat(context.getBean(FlowConfigStartupValidation.class).validateActiveFlows())
                    .as("a section no deployed capability owns is surfaced at startup, not deferred to"
                            + " that flow's next poll")
                    .singleElement()
                    .satisfies(report -> assertThat(report.valid()).isFalse());
        }
    }

    @Test
    void theApplicationStartsWithNoDatabaseConfiguredAndValidatesNothing() {
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(Application.class)
                .web(WebApplicationType.NONE)
                .run()) {

            assertThat(context.getBeanNamesForType(FlowConfigStartupValidation.class))
                    .as("an unconfigured JAR must still boot — there is no flow table to read")
                    .isEmpty();
        }
    }

    private ConfigurableApplicationContext startWithDatabase() {
        return new SpringApplicationBuilder(Application.class, ScopesSectionOwner.class)
                .web(WebApplicationType.NONE)
                .properties(databaseProperties().toArray(String[]::new))
                .run();
    }

    private static List<String> databaseProperties() {
        return new ArrayList<>(List.of(
                "spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "spring.datasource.username=" + POSTGRES.getUsername(),
                "spring.datasource.password=" + POSTGRES.getPassword()));
    }

    /**
     * Stands in for multi-scope, or any other capability that needs per-flow
     * configuration: it contributes one {@link SectionDescriptor}, and the
     * registry picks it up without this module knowing what a scope is.
     *
     * <p>Deliberately not {@code @Configuration}: it sits in the package
     * {@link Application} component-scans, so the annotation would put it in
     * every context started here — including the restart below, which exists
     * precisely to observe a deployment that no longer has it.
     */
    static class ScopesSectionOwner {

        @Bean
        SectionDescriptor scopes() {
            return SectionDescriptor.of("scopes", SectionLevel.SELECTION, """
                    {"type": "array", "items": {"type": "object", "required": ["name"],
                     "properties": {"name": {"type": "string"}}}}
                    """);
        }
    }

    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (Exception e) {
            throw new IllegalArgumentException(json, e);
        }
    }
}
