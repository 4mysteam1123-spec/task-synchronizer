package org.tasksyncronizer.app;

import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.tasksyncronizer.core.flowconfig.SectionLevel;
import org.tasksyncronizer.core.flowconfig.SectionSchemaRegistry;
import org.tasksyncronizer.core.orchestration.FlowJobHandlerRegistration;
import org.tasksyncronizer.core.orchestration.FlowJobKind;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.pair.PairLifecycleSections;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * entity-pair-lifecycle's two plugs into the deployed service: the section that
 * declares the deferred-work TTL (D30), and the two flow jobs the scheduler
 * routes under the flow's advisory lock (D34).
 *
 * <p>A section nobody registers is one the save path rejects by name, and a job
 * kind with no handler is one the scheduler refuses to run — so wiring is part
 * of the capability, not an afterthought of the assembly module.
 */
@Testcontainers
class EntityPairLifecycleWiringTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    void theDeployedServiceRegistersTheDeferredWorkSection() {
        try (ConfigurableApplicationContext context = start()) {
            assertThat(context.getBean(SectionSchemaRegistry.class)
                    .find(PairLifecycleSections.DEFERRED_WORK_KEY))
                    .hasValueSatisfying(descriptor ->
                            assertThat(descriptor.level()).isEqualTo(SectionLevel.FLOW));
        }
    }

    @Test
    void theDeployedServiceRegistersBothOfThisCapabilitysFlowJobs() {
        try (ConfigurableApplicationContext context = start()) {
            assertThat(context.getBeansOfType(FlowJobHandlerRegistration.class).values())
                    .extracting(FlowJobHandlerRegistration::kind)
                    .contains(FlowJobKind.POLL_MERGE_TICK, FlowJobKind.DEFERRED_TTL_EXPIRY);
        }
    }

    @Test
    void theLifecycleIsAvailableToTheCapabilitiesThatDriveTransitions() {
        try (ConfigurableApplicationContext context = start()) {
            assertThat(context.getBean(PairLifecycle.class)).isNotNull();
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
