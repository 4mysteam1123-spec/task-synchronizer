package org.tasksyncronizer.app;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.tasksyncronizer.connectors.mstfs.MsTfsConnector;
import org.tasksyncronizer.connectors.mstfs.MsTfsSettings;
import org.tasksyncronizer.connectors.sferatasks.SferaTasksConnector;
import org.tasksyncronizer.connectors.sferatasks.SferaTasksSettings;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.flowconfig.DeployedConnectors;
import org.tasksyncronizer.core.initialload.Connectors;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The deployment answers "which connectors do I serve?" through two ports, and
 * they must never disagree.
 *
 * <p>{@link Connectors} hands a load the object serving a side; {@link
 * DeployedConnectors} tells the save path whether a name is worth rejecting as
 * a typo (FC-5.4). Both are wired from the same {@code Map<String, Connector>}
 * of connector beans, in two different {@code @Configuration} classes — so
 * nothing in the code stops one of them from later being filtered, qualified or
 * made conditional on its own. If that happened the two would part company
 * silently and in the worst possible place: a document that validates but whose
 * activation refuses the side, or a side that activates carrying a name the
 * save path would have called a typo.
 *
 * <p>They are kept as two ports rather than derived one from the other because
 * they answer different questions, and one of the two answers cannot be
 * expressed by the other: {@code DeployedConnectors} can say <em>"I have not
 * been told"</em>, which is what a deployment serving no connector at all is
 * (below), and no lookup returning an object can say that. What replaces the
 * derivation is this test.
 */
@Testcontainers
class DeployedConnectorProjectionsTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    @DisplayName("both projections name the same connectors in a deployment that serves some")
    void theTwoProjectionsAgree() {
        try (ConfigurableApplicationContext context = start(
                SferaTasksSettings.BASE_URL_VARIABLE + "=https://sfera.example.org",
                SferaTasksSettings.TOKEN_VARIABLE + "=test-only-token",
                MsTfsSettings.COLLECTION_URL_VARIABLE + "=https://tfs.example.org/DefaultCollection",
                MsTfsSettings.PAT_VARIABLE + "=test-only-personal-access-token")) {

            Connectors connectors = context.getBean(Connectors.class);
            DeployedConnectors deployed = context.getBean(DeployedConnectors.class);
            Map<String, Connector> beans = context.getBeansOfType(Connector.class);

            assertThat(beans.keySet())
                    .as("the premise: this deployment really does serve connectors, or the loop below"
                            + " asserts nothing")
                    .contains(SferaTasksConnector.NAME, MsTfsConnector.NAME);

            for (String name : beans.keySet()) {
                assertThat(deployed.knows(name))
                        .as("the save path accepts '%s' as a served name", name)
                        .isTrue();
                assertThat(connectors.byName(name))
                        .as("and a load resolves the same name to the connector serving it")
                        .isPresent();
            }
            assertThat(deployed.knows("no-connector-answers-to-this"))
                    .as("a name neither serves is a typo to both, which is what makes rejecting it at"
                            + " save time safe (FC-5.4)")
                    .isFalse();
            assertThat(connectors.byName("no-connector-answers-to-this")).isEmpty();
        }
    }

    @Test
    @DisplayName("a deployment serving no connector starts, and keeps DeployedConnectors.unknown()")
    void aDeploymentServingNoneAcceptsEveryName() {
        // Reachable, and load-bearing: a Map<String, Connector> parameter of a
        // @Bean factory method is handed an empty map when no such bean exists
        // (ConstructorResolver falls back for an approximable map type on the
        // single-candidate factory method) rather than failing the context. So
        // this is what a deployment with a datasource and no connector settings
        // actually gets — and over the *named* reading it would report every
        // side of every document as a typo, which is noise rather than a
        // finding.
        try (ConfigurableApplicationContext context = start()) {
            assertThat(context.getBeansOfType(Connector.class))
                    .as("the premise: nothing here serves a connector")
                    .isEmpty();
            assertThat(context.getBean(DeployedConnectors.class).knows("own-system"))
                    .as("a deployment that has not been told which connectors exist cannot tell a typo"
                            + " from a connector it does not know about")
                    .isTrue();
            assertThat(context.getBean(Connectors.class).byName("own-system"))
                    .as("and the other port says the truth it can say: nothing here serves that name,"
                            + " which is a flow's problem at activation and not the save path's")
                    .isEmpty();
        }
    }

    private static ConfigurableApplicationContext start(String... properties) {
        String[] all = new String[properties.length + 3];
        all[0] = "spring.datasource.url=" + POSTGRES.getJdbcUrl();
        all[1] = "spring.datasource.username=" + POSTGRES.getUsername();
        all[2] = "spring.datasource.password=" + POSTGRES.getPassword();
        System.arraycopy(properties, 0, all, 3, properties.length);
        return new SpringApplicationBuilder(Application.class)
                .web(WebApplicationType.NONE)
                .properties(all)
                .run();
    }
}
