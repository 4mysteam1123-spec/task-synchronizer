package org.tasksyncronizer.app;

import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.tasksyncronizer.core.changedetection.ChangeDetectionSections;
import org.tasksyncronizer.core.changedetection.PollMergeCycle;
import org.tasksyncronizer.core.flowconfig.SectionDescriptor;
import org.tasksyncronizer.core.flowconfig.SectionLevel;
import org.tasksyncronizer.core.flowconfig.SectionSchemaRegistry;
import org.tasksyncronizer.core.pair.PollMergeCycleBody;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * change-detection's plugs into the deployed service: the two sections a flow
 * declares its window and its target in, and the body of the poll/merge tick.
 *
 * <p>A section nobody registers is one the save path rejects by name; a cycle
 * body nobody contributes leaves the tick running its state work alone, which
 * is indistinguishable from the skeleton this capability replaced.
 */
@Testcontainers
class ChangeDetectionWiringTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    void theDeployedServiceRegistersTheOverlapWindowPerSelection() {
        try (ConfigurableApplicationContext context = start()) {
            assertThat(context.getBean(SectionSchemaRegistry.class)
                    .find(ChangeDetectionSections.CHANGE_DETECTION_KEY))
                    .hasValueSatisfying(descriptor ->
                            assertThat(descriptor.level()).isEqualTo(SectionLevel.SELECTION));
        }
    }

    @Test
    void theDeployedServiceRegistersThePropagationTargetPerFlow() {
        try (ConfigurableApplicationContext context = start()) {
            assertThat(context.getBean(SectionSchemaRegistry.class)
                    .find(ChangeDetectionSections.PROPAGATION_LAG_KEY))
                    .hasValueSatisfying(descriptor ->
                            assertThat(descriptor.level()).isEqualTo(SectionLevel.FLOW));
        }
    }

    /**
     * Contributed as a body, not registered as a handler: orchestration refuses
     * a second handler for one job kind, so this capability hands
     * entity-pair-lifecycle's existing registration its content instead.
     */
    @Test
    void theDeployedServiceContributesTheTicksCycleBody() {
        try (ConfigurableApplicationContext context = start()) {
            assertThat(context.getBean(PollMergeCycleBody.class))
                    .isInstanceOf(PollMergeCycle.class);
        }
    }

    /**
     * N6: {@code java -jar app.jar} stays a smoke check. The section schemas are
     * constants and are contributed unconditionally, like every other
     * capability's; the cycle is not, because with no datasource there is no
     * watermark to read and no flow to poll.
     */
    @Test
    void aDeploymentWithNoDatasourceStartsAndContributesTheSectionsButNoCycle() {
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(Application.class)
                .web(WebApplicationType.NONE)
                .run()) {
            assertThat(context.getBeansOfType(SectionDescriptor.class).values())
                    .extracting(SectionDescriptor::key)
                    .contains(ChangeDetectionSections.CHANGE_DETECTION_KEY,
                            ChangeDetectionSections.PROPAGATION_LAG_KEY);
            assertThat(context.getBeanNamesForType(PollMergeCycleBody.class))
                    .as("nothing to poll, and nowhere to record how far it got")
                    .isEmpty();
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
