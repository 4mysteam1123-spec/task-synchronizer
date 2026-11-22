package org.tasksyncronizer.app;

import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.tasksyncronizer.core.flowconfig.SectionLevel;
import org.tasksyncronizer.core.flowconfig.SectionSchemaRegistry;
import org.tasksyncronizer.core.mapping.MappingSections;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * mapping-config's sections have to be registered in the deployed service, not
 * only in this capability's own tests: a section nobody registers is a section
 * the save path rejects by name, so an analyst's mapping document would be
 * refused as an unrecognized key.
 */
@Testcontainers
class MappingWiringTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    void theDeployedServiceRegistersTheMappingSections() {
        try (ConfigurableApplicationContext context = start()) {
            SectionSchemaRegistry registry = context.getBean(SectionSchemaRegistry.class);

            assertThat(registry.find(MappingSections.MAPPINGS_KEY))
                    .as("an analyst's field mappings are configurable in a running deployment (F3)")
                    .hasValueSatisfying(descriptor ->
                            assertThat(descriptor.level()).isEqualTo(SectionLevel.SELECTION));
            assertThat(registry.find(MappingSections.SKIP_RULES_KEY))
                    .hasValueSatisfying(descriptor ->
                            assertThat(descriptor.level()).isEqualTo(SectionLevel.SELECTION));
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
