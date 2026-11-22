package org.tasksyncronizer.app;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.tasksyncronizer.connectors.mstfs.MsTfsConnector;
import org.tasksyncronizer.connectors.mstfs.MsTfsSettings;
import org.tasksyncronizer.core.connector.Connector;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task 11.3: the TFS connector's plug into the deployed service.
 *
 * <p>Two claims, and the second matters as much as the first: the connector is
 * served under the name a flow's side declaration uses, and a deployment that
 * does not talk to TFS still starts. The failure belongs to the first flow that
 * names the connector, reported plainly at activation — not to process startup,
 * where it would stop every unrelated flow in the deployment.
 */
@Testcontainers
class MsTfsWiringTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    @DisplayName("the deployed context serves the connector under the name a side declaration uses")
    void servesTheConnectorUnderItsName() {
        try (ConfigurableApplicationContext context = start(
                MsTfsSettings.COLLECTION_URL_VARIABLE + "=https://tfs.example.org/DefaultCollection",
                MsTfsSettings.PAT_VARIABLE + "=test-only-personal-access-token")) {

            assertThat(context.containsBean(MsTfsConnector.NAME)).isTrue();
            assertThat(context.getBean(MsTfsConnector.NAME))
                    .as("Connectors resolves a side's declared name against the bean name, and against"
                            + " nothing else — a name is the whole of what flow configuration says"
                            + " about a connector (N10, D90)")
                    .isInstanceOf(Connector.class)
                    .isInstanceOf(MsTfsConnector.class);
        }
    }

    @Test
    @DisplayName("a deployment that does not talk to TFS still starts, simply serving no connector by that name")
    void startsWithoutTfsConfigured() {
        try (ConfigurableApplicationContext context = start()) {
            assertThat(context.containsBean(MsTfsConnector.NAME))
                    .as("a missing setting is the first naming flow's problem, reported at activation —"
                            + " not the process's, where it would stop every unrelated flow")
                    .isFalse();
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
