package org.tasksyncronizer.app;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.tasksyncronizer.core.comments.CommentFlowJobs;
import org.tasksyncronizer.core.comments.CommentIntake;
import org.tasksyncronizer.core.comments.CommentRefRepository;
import org.tasksyncronizer.core.comments.CommentScanRepository;
import org.tasksyncronizer.core.comments.CommentSections;
import org.tasksyncronizer.core.comments.CommentTransferCycle;
import org.tasksyncronizer.core.comments.CommentTransferSettings;
import org.tasksyncronizer.core.comments.StoredCommentIntake;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SectionDescriptor;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;
import org.tasksyncronizer.core.operatorconsole.IncidentThreshold;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;
import org.tasksyncronizer.core.orchestration.FlowJobHandlerRegistration;

import java.time.Clock;

/**
 * Wires the comment channel into the deployable service (D18, D147).
 *
 * <p><b>Two halves that a deployment must not have one of</b>, the pairing the
 * attachment channel keeps too: the mark the poll tick writes (CMT-7) and the
 * job that reads it (CMT-8). A job with no mark does not fail — every
 * pair-side stays «never looked at», and so is work on every tick — which is
 * worse than failing: it reads every record of every declaring flow, every
 * five minutes, for ever. Both hang off the same datasource condition.
 *
 * <p><b>The flow declares the transfer and its attribution, and nothing
 * else</b> (CMT-4). The interval, the budget and the zone a header renders its
 * time in are the deployment's, read from {@link ActivationProperties} and
 * {@link CommentsProperties}.
 *
 * <p><b>No text is stored.</b> The carrier holds identities and origins; a
 * comment is only ever in hand within the tick that read it.
 */
@Configuration
@EnableConfigurationProperties({ActivationProperties.class, CommentsProperties.class})
class CommentsConfiguration {

    /**
     * Unconditional, like every other section bean: a section's schema is a
     * constant, and a deployment with no datasource has no document to validate
     * against it.
     */
    @Bean
    SectionDescriptor commentsSection() {
        return CommentSections.COMMENTS;
    }

    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    CommentRefRepository commentRefs() {
        return new CommentRefRepository();
    }

    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    CommentScanRepository commentScans() {
        return new CommentScanRepository();
    }

    /**
     * Where the poll tick says a record it read may have comments (CMT-7).
     *
     * <p>Falls back to {@link CommentIntake#none()} with no datasource, where
     * there is no poll tick to call it either.
     */
    @Bean
    CommentIntake commentIntake(ObjectProvider<CommentScanRepository> scans) {
        CommentScanRepository store = scans.getIfAvailable();
        return store == null ? CommentIntake.none() : new StoredCommentIntake(store, Clock.systemUTC());
    }

    /**
     * The job itself, under the flow's lock for its whole duration — it is
     * <em>not</em> the kind that puts the lock down (D145).
     */
    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    FlowJobHandlerRegistration commentTransferJob(
            FlowConfigRepository configs,
            Connectors connectors,
            CommentRefRepository carrier,
            CommentScanRepository scans,
            SyncIncidentRepository incidentsOpen,
            IncidentIntake incidents,
            IncidentThreshold threshold,
            ActivationProperties activation,
            CommentsProperties properties) {

        CommentTransferSettings settings = new CommentTransferSettings(
                activation.commentInterval(),
                properties.pairSides(),
                properties.writes(),
                properties.timeZone());
        return CommentFlowJobs.commentTransfer(new CommentTransferCycle(
                configs,
                connectors,
                carrier,
                scans,
                incidentsOpen,
                incidents,
                threshold,
                settings,
                Clock.systemUTC()));
    }
}
