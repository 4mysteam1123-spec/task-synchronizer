package org.tasksyncronizer.app;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.tasksyncronizer.core.changeapplication.ChangeApplication;
import org.tasksyncronizer.core.changeapplication.DetectedChangeApplier;
import org.tasksyncronizer.core.flowconfig.SectionDescriptor;
import org.tasksyncronizer.core.flowconfig.SectionLevel;
import org.tasksyncronizer.core.flowconfig.SectionSchemaRegistry;
import org.tasksyncronizer.core.revisionreplay.RevisionReplaySections;
import org.tasksyncronizer.core.revisionreplay.SteadyStateReplay;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * revision-replay-steady-state's plugs into the deployed service: the section a
 * selection declares the flag in, and the decorator's position in front of the
 * applying half.
 *
 * <p><b>The position is the whole capability, and nothing else checks it.</b>
 * The bean names its delegate by the <em>method name</em> of
 * {@code ChangeApplicationConfiguration.changeApplication} through a
 * {@code @Qualifier}, and wins {@code change-detection}'s {@code
 * ObjectProvider} lookup by being {@code @Primary}. A rename of that method
 * fails the context at startup, which is loud; a second {@code @Primary}
 * {@link ChangeApplication} would instead resolve the lookup away from this
 * decorator silently, and every flow that asked for a replay would go on
 * collapsing its history with nothing saying so.
 */
@Testcontainers
class RevisionReplayWiringTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    void theDeployedServiceRegistersTheFlagPerSelection() {
        try (ConfigurableApplicationContext context = start()) {
            assertThat(context.getBean(SectionSchemaRegistry.class)
                    .find(RevisionReplaySections.REVISION_REPLAY_KEY))
                    .hasValueSatisfying(descriptor ->
                            assertThat(descriptor.level()).isEqualTo(SectionLevel.SELECTION));
        }
    }

    /**
     * What the poll cycle actually gets, asked exactly as
     * {@code ChangeDetectionConfiguration} asks for it.
     */
    @Test
    void theCycleResolvesTheDecoratorAndNotTheApplierBehindIt() {
        try (ConfigurableApplicationContext context = start()) {
            ObjectProvider<ChangeApplication> asTheCycleAsks =
                    context.getBeanProvider(ChangeApplication.class);

            assertThat(asTheCycleAsks.getIfAvailable(ChangeApplication::none))
                    .as("the cycle asks for one ChangeApplication and must not learn that there can"
                            + " be two; resolved to the applier, every flow that asked for a replay"
                            + " would collapse its history with nothing saying so")
                    .isInstanceOf(SteadyStateReplay.class);
        }
    }

    /**
     * The delegate is named by a string, and a string that names nothing is a
     * failure at startup rather than a decorator quietly wrapping itself.
     */
    @Test
    void theDecoratorStandsInFrontOfTheApplyingHalfAndNotOfItself() {
        try (ConfigurableApplicationContext context = start()) {
            assertThat(context.getBean("changeApplication"))
                    .as("the qualifier names ChangeApplicationConfiguration's own bean method, so a"
                            + " rename there has to fail here rather than in a deployment")
                    .isInstanceOf(DetectedChangeApplier.class);
            assertThat(context.getBeanNamesForType(ChangeApplication.class))
                    .containsExactlyInAnyOrder(
                            "changeApplication", "revisionReplayingChangeApplication");
        }
    }

    /**
     * N6: {@code java -jar app.jar} stays a smoke check. The section schema is a
     * constant and is contributed unconditionally, like every other
     * capability's; the decorator is not, because with no datasource there is no
     * pair to replay a history onto — and there is no applier to stand in front
     * of either.
     */
    @Test
    void aDeploymentWithNoDatasourceStartsAndContributesTheSectionButNoDecorator() {
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(Application.class)
                .web(WebApplicationType.NONE)
                .run()) {
            assertThat(context.getBeansOfType(SectionDescriptor.class).values())
                    .extracting(SectionDescriptor::key)
                    .contains(RevisionReplaySections.REVISION_REPLAY_KEY);
            assertThat(context.getBeanNamesForType(ChangeApplication.class))
                    .as("nothing to apply a change to, and nothing to replay one onto")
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
