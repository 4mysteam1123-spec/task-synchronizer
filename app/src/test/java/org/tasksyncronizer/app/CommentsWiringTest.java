package org.tasksyncronizer.app;

import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.tasksyncronizer.core.comments.CommentIntake;
import org.tasksyncronizer.core.comments.CommentSections;
import org.tasksyncronizer.core.comments.StoredCommentIntake;
import org.tasksyncronizer.core.flowconfig.SectionDescriptor;
import org.tasksyncronizer.core.orchestration.FlowJobHandlerRegistration;
import org.tasksyncronizer.core.orchestration.FlowJobKind;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The comment channel in the deployable service (CMT-4, CMT-7, CMT-8).
 *
 * <p><b>Two halves that a deployment must not have one of</b>, the same pairing
 * the attachment channel keeps: the mark the poll tick writes, and the job
 * that reads it. A job with no mark does not fail — every pair-side is «never
 * looked at» and so always work — which is the one failure worse than failing:
 * it reads every record of every declaring flow on every tick.
 */
@Testcontainers
class CommentsWiringTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    void theSectionIsRegisteredSoADocumentMayDeclareTheTransfer() {
        try (ConfigurableApplicationContext context = start()) {
            assertThat(context.getBeansOfType(SectionDescriptor.class).values())
                    .as("a key matching no registered section is rejected by name, so without this no"
                            + " flow could turn the transfer on at all")
                    .contains(CommentSections.COMMENTS);
        }
    }

    @Test
    void theJobAndTheMarkAreWiredTogether() {
        try (ConfigurableApplicationContext context = start()) {
            assertThat(context.getBeansOfType(FlowJobHandlerRegistration.class).values())
                    .extracting(FlowJobHandlerRegistration::kind)
                    .contains(FlowJobKind.COMMENT_TRANSFER);
            assertThat(context.getBean(CommentIntake.class))
                    .as("an intake that marks nothing leaves every pair-side «never looked at» for ever,"
                            + " and the job then reads them all on every tick")
                    .isInstanceOf(StoredCommentIntake.class);
        }
    }

    /**
     * The interval, the budget and the time zone are the deployment's, with
     * documented defaults — never the document's (CD-13, CMT-4).
     */
    @Test
    void theDeploymentSettingsHaveDocumentedDefaultsAndCanBeOverridden() {
        try (ConfigurableApplicationContext context = start()) {
            assertThat(context.getBean(ActivationProperties.class).commentInterval()).hasMinutes(5);
            CommentsProperties defaults = context.getBean(CommentsProperties.class);
            assertThat(defaults.pairSides()).isEqualTo(50);
            assertThat(defaults.writes()).isEqualTo(200);
            assertThat(defaults.timeZone()).isEqualTo(ZoneId.of("UTC"));
        }
        try (ConfigurableApplicationContext overridden = new SpringApplicationBuilder(Application.class)
                .web(WebApplicationType.NONE)
                .properties(
                        "spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                        "spring.datasource.username=" + POSTGRES.getUsername(),
                        "spring.datasource.password=" + POSTGRES.getPassword(),
                        "tasksyncronizer.activation.comment-interval=PT2M",
                        "tasksyncronizer.comments.pair-sides=10",
                        "tasksyncronizer.comments.writes=20",
                        "tasksyncronizer.comments.time-zone=Europe/Moscow")
                .run()) {
            assertThat(overridden.getBean(ActivationProperties.class).commentInterval()).hasMinutes(2);
            CommentsProperties set = overridden.getBean(CommentsProperties.class);
            assertThat(set.pairSides()).isEqualTo(10);
            assertThat(set.writes()).isEqualTo(20);
            assertThat(set.timeZone()).isEqualTo(ZoneId.of("Europe/Moscow"));
        }
    }

    @Test
    void aDeploymentWithNoDatasourceRegistersNoJob() {
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(Application.class)
                .web(WebApplicationType.NONE)
                .run()) {
            assertThat(context.getBeansOfType(FlowJobHandlerRegistration.class).values())
                    .extracting(FlowJobHandlerRegistration::kind)
                    .doesNotContain(FlowJobKind.COMMENT_TRANSFER);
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
