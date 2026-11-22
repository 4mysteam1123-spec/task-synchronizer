package org.tasksyncronizer.app;

import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.tasksyncronizer.core.flowconfig.SectionLevel;
import org.tasksyncronizer.core.flowconfig.SectionSchemaRegistry;
import org.tasksyncronizer.core.selection.ScopeSections;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task 1.2: flow-selection's plug into the deployed service — its section,
 * registered alongside every other capability's.
 *
 * <p>A section nobody registers is one the save path rejects by name, so an
 * unregistered {@code scope} would leave every flow unable to say what it
 * synchronizes while the platform reads both systems in full.
 */
@Testcontainers
class FlowSelectionWiringTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    void theDeployedServiceRegistersTheSelectionSection() {
        try (ConfigurableApplicationContext context = start()) {
            assertThat(context.getBean(SectionSchemaRegistry.class).find(ScopeSections.SCOPE_KEY))
                    .hasValueSatisfying(descriptor -> assertThat(descriptor.level())
                            .as("a flow's selections each select different records, which is the "
                                    + "whole point of declaring more than one (D78)")
                            .isEqualTo(SectionLevel.SELECTION));
        }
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
