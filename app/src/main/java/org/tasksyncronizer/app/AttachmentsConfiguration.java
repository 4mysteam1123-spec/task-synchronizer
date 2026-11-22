package org.tasksyncronizer.app;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.tasksyncronizer.core.attachments.AttachmentBudget;
import org.tasksyncronizer.core.attachments.AttachmentFlowJobs;
import org.tasksyncronizer.core.attachments.AttachmentIntake;
import org.tasksyncronizer.core.attachments.AttachmentMetrics;
import org.tasksyncronizer.core.attachments.AttachmentRefRepository;
import org.tasksyncronizer.core.attachments.AttachmentSections;
import org.tasksyncronizer.core.attachments.AttachmentTransferCycle;
import org.tasksyncronizer.core.attachments.AttachmentTransferSettings;
import org.tasksyncronizer.core.attachments.StoredAttachmentIntake;
import org.tasksyncronizer.core.enumdictionary.EnumDictionaries;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SectionDescriptor;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.mapping.EnumDictionary;
import org.tasksyncronizer.core.mapping.MappingComputer;
import org.tasksyncronizer.core.mapping.UserIdentityResolver;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;
import org.tasksyncronizer.core.operatorconsole.IncidentThreshold;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;
import org.tasksyncronizer.core.orchestration.FlowJobHandlerRegistration;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.usermapping.UserIdentityResolvers;

import java.time.Clock;

/**
 * Wires the attachment channel into the deployable service (D16, D17, D144,
 * D145).
 *
 * <p><b>Two halves that a deployment must not have one of.</b> The intake is
 * what every tick that reads a record hands its attachment references to
 * (LINK-32); the job is what carries the bytes (LINK-9). A deployment with the
 * job and no intake finds no rows and reports on every tick that there is
 * nothing to carry — which is indistinguishable from a flow whose attachments
 * have all arrived. Both hang off the same datasource condition, so today that
 * is latent rather than possible.
 *
 * <p><b>The flow declares the transfer and nothing else</b> (LINK-31). The
 * interval, the size limit and the tick's budget are the deployment's, read
 * from {@link ActivationProperties} and {@link AttachmentsProperties}: they
 * answer how much these nodes are willing to move and to spill onto their own
 * disk, which is not a property of any flow's data.
 *
 * <p><b>No object storage.</b> Bytes are not stored anywhere (D144): the
 * carrier holds a hash and two references, and the content is on a node's disk
 * for exactly as long as one transfer takes.
 */
@Configuration
@EnableConfigurationProperties({ActivationProperties.class, AttachmentsProperties.class})
class AttachmentsConfiguration {

    /**
     * Unconditional, like every other section bean: a section's schema is a
     * constant, and a deployment with no datasource has no document to validate
     * against it.
     */
    @Bean
    SectionDescriptor attachmentsSection() {
        return AttachmentSections.ATTACHMENTS;
    }

    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    AttachmentRefRepository attachmentRefs() {
        return new AttachmentRefRepository();
    }

    /**
     * Where the poll tick and the backfill put the references they read
     * (LINK-32, IL-20).
     *
     * <p>Falls back to {@link AttachmentIntake#none()} rather than to something
     * that raises, unlike {@code LoadedLinks}: a flow that declares no transfer
     * gets no attachment job either, so nothing is later found missing. What
     * recording nothing would break is a deployment whose flows <em>do</em>
     * declare it — and that is the pairing this class keeps together.
     */
    @Bean
    AttachmentIntake attachmentIntake(ObjectProvider<AttachmentRefRepository> carrier) {
        AttachmentRefRepository store = carrier.getIfAvailable();
        return store == null ? AttachmentIntake.none() : new StoredAttachmentIntake(store, Clock.systemUTC());
    }

    /**
     * The job itself, registered as the handler of its own job kind — the one
     * kind that puts the flow's advisory lock down while bytes move (ORCH-3,
     * D145).
     */
    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    FlowJobHandlerRegistration attachmentTransferJob(
            FlowConfigRepository configs,
            Connectors connectors,
            AttachmentRefRepository carrier,
            SyncIncidentRepository incidentsOpen,
            IncidentIntake incidents,
            IncidentThreshold threshold,
            ObjectProvider<UserIdentityResolvers> users,
            ObjectProvider<EnumDictionaries> dictionaries,
            ObjectProvider<CrossFlowValueSource> lookups,
            ObjectProvider<MeterRegistry> meters,
            ActivationProperties activation,
            AttachmentsProperties properties) {

        AttachmentTransferSettings settings = new AttachmentTransferSettings(
                activation.attachmentInterval(),
                properties.maxSizeBytes(),
                new AttachmentBudget(properties.budgetCount(), properties.budgetBytes()));
        return AttachmentFlowJobs.attachmentTransfer(new AttachmentTransferCycle(
                configs,
                connectors,
                new EntityPairRepository(),
                carrier,
                incidentsOpen,
                incidents,
                threshold,
                metrics(meters),
                settings,
                new MappingComputer(lookups.getIfAvailable(CrossFlowValueSource::noSubscriptions)),
                registries(users, dictionaries),
                Clock.systemUTC()));
    }

    /**
     * The two registries the one addressed read on the refusal path resolves
     * against — per call, never bound at construction, because an identity
     * registry belongs to a system and an enum dictionary to a pair of systems
     * (ENM-9).
     */
    private static AttachmentTransferCycle.Registries registries(
            ObjectProvider<UserIdentityResolvers> users,
            ObjectProvider<EnumDictionaries> dictionaries) {

        UserIdentityResolvers resolvers = users.getIfAvailable(UserIdentityResolvers::empty);
        EnumDictionaries enums = dictionaries.getIfAvailable(EnumDictionaries::empty);
        return new AttachmentTransferCycle.Registries() {
            @Override
            public UserIdentityResolver users(
                    org.jooq.DSLContext lockedContext, FlowConfigEnvelope envelope, SideLabel side) {
                return resolvers.forSide(lockedContext, envelope, side);
            }

            @Override
            public EnumDictionary enums(
                    org.jooq.DSLContext lockedContext, FlowConfigEnvelope envelope, SideLabel side) {
                return enums.forSide(lockedContext, envelope, side);
            }
        };
    }

    /**
     * Counters where this deployment has a registry, and nothing where it has
     * none — which is every deployment built from this artifact today, and why
     * the tick also says its counts in a log line.
     */
    private static AttachmentMetrics metrics(ObjectProvider<MeterRegistry> meters) {
        MeterRegistry registry = meters.getIfAvailable();
        return registry == null ? AttachmentMetrics.none() : AttachmentMetrics.on(registry);
    }
}
