package org.tasksyncronizer.app;

import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.tasksyncronizer.core.changeapplication.Restoration;
import org.tasksyncronizer.core.flowconfig.SectionDescriptor;
import org.tasksyncronizer.core.restore.EntityRestore;
import org.tasksyncronizer.core.restore.RestoreSections;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The restore of an entity in the deployable service (RST-1).
 */
@Testcontainers
class EntityRestoreWiringTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    void theExecutorIsWiredWhereThereIsADatabase() {
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(Application.class)
                .web(WebApplicationType.NONE)
                .properties(
                        "spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                        "spring.datasource.username=" + POSTGRES.getUsername(),
                        "spring.datasource.password=" + POSTGRES.getPassword())
                .run()) {
            assertThat(context.getBean(Restoration.class))
                    .as("without it the applying half presents every restore a declared master decides"
                            + " as not enabled, whatever the flow's document says")
                    .isInstanceOf(EntityRestore.class);
        }
    }

    @Test
    void theSectionIsRegisteredEvenWithoutADatasource() {
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(Application.class)
                .web(WebApplicationType.NONE)
                .run()) {
            assertThat(context.getBeansOfType(SectionDescriptor.class).values())
                    .as("a key matching no registered section is rejected by name, so without this no"
                            + " flow could declare a restore at all")
                    .contains(RestoreSections.RESTORE);
        }
    }
}
