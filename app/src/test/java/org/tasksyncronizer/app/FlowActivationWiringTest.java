package org.tasksyncronizer.app;

import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.tasksyncronizer.connectors.sferatasks.SferaTasksConnector;
import org.tasksyncronizer.core.activation.FlowActivation;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.initialload.Connectors;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tasks 5.1-5.2 and 7.1-7.2: the two things this change adds to the deployed
 * service — a connector served under the name a flow's side declares, and the
 * entry point that gets a flow from a document to a running backfill.
 */
@Testcontainers
class FlowActivationWiringTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    void theDeployedServiceExposesTheActivationEntryPoint() {
        try (ConfigurableApplicationContext context = start()) {
            assertThat(context.getBean(FlowActivation.class))
                    .as("without it every job kind ships registered and permanently idle, and a deployed "
                            + "service cannot be made to load anything")
                    .isNotNull();
        }
    }

    @Test
    void theConnectorIsServedUnderTheNameAFlowsSideDeclares() {
        try (ConfigurableApplicationContext context = start()) {
            assertThat(context.getBean(Connectors.class).byName(SferaTasksConnector.NAME))
                    .as("Connectors is keyed by bean name, and that name is the whole of what a side "
                            + "declaration says about a connector (N10)")
                    .hasValueSatisfying(connector ->
                            assertThat(connector).isInstanceOf(SferaTasksConnector.class));
        }
    }

    @Test
    void aNameNoConnectorAnswersToResolvesToNothingRatherThanToSomethingElse() {
        try (ConfigurableApplicationContext context = start()) {
            assertThat(context.getBean(Connectors.class).byName("notDeployed")).isEmpty();
        }
    }

    /**
     * The backfill cadence is a documented deployment setting with a default,
     * not a value invented at the activation site (D-A5).
     */
    @Test
    void theBackfillCadenceIsADeploymentSettingWithADocumentedDefault() {
        assertThat(new ActivationProperties(null, null, null, null, null)).isNotNull();
        try (ConfigurableApplicationContext context = start()) {
            assertThat(context.getBean(ActivationProperties.class).initialLoadInterval())
                    .hasMinutes(1);
        }
        try (ConfigurableApplicationContext overridden = new SpringApplicationBuilder(Application.class)
                .web(WebApplicationType.NONE)
                .properties(
                        "spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                        "spring.datasource.username=" + POSTGRES.getUsername(),
                        "spring.datasource.password=" + POSTGRES.getPassword(),
                        "tasksyncronizer.activation.initial-load-interval=PT30S")
                .run()) {
            assertThat(overridden.getBean(ActivationProperties.class).initialLoadInterval())
                    .hasSeconds(30);
        }
    }

    /**
     * CD-13: so is the poll cadence, and beside the backfill's rather than in a
     * flow's document — how often a job takes the flow's advisory lock is a
     * question about these nodes' throughput, not about this flow's data. The
     * section this capability does register refuses the key by name.
     */
    @Test
    void thePollCadenceIsADeploymentSettingWithADocumentedDefault() {
        try (ConfigurableApplicationContext context = start()) {
            assertThat(context.getBean(ActivationProperties.class).pollMergeInterval())
                    .hasMinutes(1);
        }
        try (ConfigurableApplicationContext overridden = new SpringApplicationBuilder(Application.class)
                .web(WebApplicationType.NONE)
                .properties(
                        "spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                        "spring.datasource.username=" + POSTGRES.getUsername(),
                        "spring.datasource.password=" + POSTGRES.getPassword(),
                        "tasksyncronizer.activation.poll-merge-interval=PT45S")
                .run()) {
            assertThat(overridden.getBean(ActivationProperties.class).pollMergeInterval())
                    .hasSeconds(45);
        }
    }

    /**
     * N6: {@code java -jar app.jar} stays meaningful as a smoke check. A
     * deployment with no database has no flow table to activate against and no
     * scheduler to schedule into, and a deployment that does not talk to
     * sferaTasks simply serves no connector by that name.
     */
    @Test
    void aDeploymentWithNoDatasourceAndNoSferaTasksStillStarts() {
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(Application.class)
                .web(WebApplicationType.NONE)
                .run()) {
            assertThat(context.getBeansOfType(FlowActivation.class)).isEmpty();
            assertThat(context.getBeansOfType(Connector.class))
                    .as("a deployment that does not talk to sferaTasks serves no connector by that name")
                    .doesNotContainKey(SferaTasksConnector.NAME);
        }
    }

    private static ConfigurableApplicationContext start() {
        return new SpringApplicationBuilder(Application.class)
                .web(WebApplicationType.NONE)
                .properties(
                        "spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                        "spring.datasource.username=" + POSTGRES.getUsername(),
                        "spring.datasource.password=" + POSTGRES.getPassword(),
                        // The connector's own settings, as the deployment
                        // environment would supply them. A fake token: nothing
                        // in this repository reads a real one (D90).
                        "SFERA_TASKS_BASE_URL=http://localhost:1",
                        "SFERA_TASKS_TOKEN=test-only-bearer-token")
                .run();
    }
}
