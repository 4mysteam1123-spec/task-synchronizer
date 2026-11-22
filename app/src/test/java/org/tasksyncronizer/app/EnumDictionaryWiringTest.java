package org.tasksyncronizer.app;

import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.jooq.DSLContext;
import org.tasksyncronizer.core.enumdictionary.ConfiguredFlow;
import org.tasksyncronizer.core.enumdictionary.ConfiguredFlows;
import org.tasksyncronizer.core.enumdictionary.ConnectorPair;
import org.tasksyncronizer.core.enumdictionary.EnumDictionaries;
import org.tasksyncronizer.core.enumdictionary.EnumDictionaryEntry;
import org.tasksyncronizer.core.enumdictionary.EnumDictionaryService;
import org.tasksyncronizer.core.mapping.EnumDictionaryFields;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The dictionary has to be reachable in the deployed service and not only in
 * this capability's own tests: a deployment that wires the store but not the
 * port the save path asks through would accept a document declaring inline what
 * the dictionary already carries (MAP-3.9), and one that wires the port but not
 * the factory would leave every {@code enum} field resolving through inline
 * declarations alone — silently, since an unresolved value is an ordinary
 * incident.
 */
@Testcontainers
class EnumDictionaryWiringTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    void theDeployedServiceWiresTheStoreItsFactoryAndTheSavePathsPort() {
        try (ConfigurableApplicationContext context = start()) {
            assertThat(context.getBean(EnumDictionaries.class))
                    .as("what binds one side of one flow to its half of a pair's values (ENM-6)")
                    .isNotNull();
            assertThat(context.getBean(EnumDictionaryFields.class))
                    .as("what the save path asks its collision question through (MAP-3.9)")
                    .isNotNull();

            EnumDictionaryService service = context.getBean(EnumDictionaryService.class);
            ConnectorPair pair = ConnectorPair.of("sferaTasks", "msTfs");
            service.add(pair, "actualSprint", EnumDictionaryEntry.of(
                    pair, "msTfs", "MILESTONES\\2026\\Q3", "SPR-2026-Q3", "SPR-2026-Q3"));

            assertThat(service.valuesOf(pair, "actualSprint"))
                    .as("an operator adding a value calls this bean; the surface in front of it is"
                            + " operator-console's, and until it exists this is the whole entry point")
                    .singleElement()
                    .satisfies(value -> assertThat(value.canonValue()).isEqualTo("SPR-2026-Q3"));
            assertThat(context.getBean(EnumDictionaryFields.class).withValues("msTfs", "sferaTasks"))
                    .as("the pair is normalized whichever way round it is named (ENM-6.1)")
                    .containsExactly("actualSprint");
        }
    }

    @Test
    void theFlowsTheWritePathDecidesByAreReadWithoutAQueryPerFlow() {
        try (ConfigurableApplicationContext context = start()) {
            DSLContext dsl = context.getBean(DSLContext.class);
            UUID active = UUID.randomUUID();
            UUID stopped = UUID.randomUUID();
            UUID unconfigured = UUID.randomUUID();
            configure(dsl, active, "ACTIVE");
            configure(dsl, stopped, "STOPPED");
            dsl.execute("insert into flow (id) values (?)", unconfigured);

            List<ConfiguredFlow> flows = context.getBean(ConfiguredFlows.class).all(dsl);

            assertThat(flows)
                    .as("a flow with no document spans no pair of systems, so no dictionary edit"
                            + " can affect it and it has nothing to say about one")
                    .extracting(ConfiguredFlow::id)
                    .contains(active, stopped)
                    .doesNotContain(unconfigured);
            assertThat(flows).filteredOn(flow -> flow.id().equals(active))
                    .singleElement()
                    .satisfies(flow -> {
                        assertThat(flow.active())
                                .as("the state an operator asked for is what ENM-8 refuses on")
                                .isTrue();
                        assertThat(flow.document().at("/sides/B/connector").asText())
                                .as("the document is joined onto the right flow, which is the whole"
                                        + " of what the two queries have to get right")
                                .isEqualTo("msTfs");
                    });
            assertThat(flows).filteredOn(flow -> flow.id().equals(stopped))
                    .singleElement()
                    .satisfies(flow -> assertThat(flow.active()).isFalse());
        }
    }

    private static void configure(DSLContext dsl, UUID flowId, String state) {
        dsl.execute("insert into flow (id, state, config, config_version) values (?, ?, ?::jsonb, 1)",
                flowId, state, """
                        {"sides": {"A": {"connector": "sferaTasks", "own": true},
                                   "B": {"connector": "msTfs"}},
                         "selections": {"task": {}}}
                        """);
    }

    private static ConfigurableApplicationContext start() {
        return new SpringApplicationBuilder(Application.class)
                .web(WebApplicationType.NONE)
                .properties(
                        "spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                        "spring.datasource.username=" + POSTGRES.getUsername(),
                        "spring.datasource.password=" + POSTGRES.getPassword())
                .run();
    }
}
