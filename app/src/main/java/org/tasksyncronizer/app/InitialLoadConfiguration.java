package org.tasksyncronizer.app;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.enumdictionary.EnumDictionaries;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.initialload.CounterpartCreator;
import org.tasksyncronizer.core.initialload.InitialLoadBatchBudget;
import org.tasksyncronizer.core.initialload.InitialLoadFlowJobs;
import org.tasksyncronizer.core.initialload.LinkAttacher;
import org.tasksyncronizer.core.initialload.LinkAttachmentPhase;
import org.tasksyncronizer.core.attachments.AttachmentIntake;
import org.tasksyncronizer.core.initialload.LinkBookkeeping;
import org.tasksyncronizer.core.initialload.LoadCounterpartCreator;
import org.tasksyncronizer.core.operatorconsole.IncidentClosing;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;
import org.tasksyncronizer.core.operatorconsole.IncidentThreshold;
import org.tasksyncronizer.core.initialload.LoadMetrics;
import org.tasksyncronizer.core.initialload.LoadReplayResumer;
import org.tasksyncronizer.core.initialload.LoadMatcher;
import org.tasksyncronizer.core.initialload.PermittedCreationPass;
import org.tasksyncronizer.core.initialload.PermittedCreations;
import org.tasksyncronizer.core.initialload.LoadProgressRepository;
import org.tasksyncronizer.core.initialload.ReplayResumer;
import org.tasksyncronizer.core.initialload.RevisionReplayProgressRepository;
import org.tasksyncronizer.core.initialload.LoadedLinks;
import org.tasksyncronizer.core.initialload.LoadedRecordSink;
import org.tasksyncronizer.core.links.LinkAttachmentRepository;
import org.tasksyncronizer.core.links.LinkResolver;
import org.tasksyncronizer.core.links.LinkWriteConfirmations;
import org.tasksyncronizer.core.links.PendingOperations;
import org.tasksyncronizer.core.orchestration.FlowJobHandlerRegistration;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.usermapping.UserIdentityResolvers;
import org.tasksyncronizer.core.pair.PairLifecycle;

import java.time.Clock;
import java.util.Map;

/**
 * Wires initial-load into the deployable service: the batch handler for
 * {@code INITIAL_LOAD} (D34, D36), the connector lookup it resolves a flow's
 * source side through, and the sink that will carry each read record into
 * matching and creation.
 *
 * <p>The job ships <em>unscheduled</em>, like every other kind: nothing calls
 * {@code FlowJobScheduler.schedule} for a flow today, because flow activation
 * is no change's yet.
 *
 * <p>The connector map is built from whatever {@link Connector} beans the
 * deployment's connector modules contribute, keyed by their bean names — which
 * is what a flow's side declaration names (N10: a side names a connector, and
 * never carries its credentials). No connector module exists yet, so today that
 * map is empty and a configured flow fails loudly on its first batch rather
 * than loading nothing quietly.
 */
@Configuration
@EnableConfigurationProperties(InitialLoadProperties.class)
class InitialLoadConfiguration {

    /**
     * How much one batch does before giving the flow's lock back (D34). One
     * bean rather than two numbers, because the creator's revision bound and
     * the handler's record and time bounds are the same budget seen from two
     * places, and a replay bounded more loosely than the batch it runs in would
     * hold the lock past the batch's deadline.
     */
    @Bean
    InitialLoadBatchBudget initialLoadBatchBudget(InitialLoadProperties properties) {
        return properties.budget();
    }

    @Bean
    Connectors connectors(Map<String, Connector> byBeanName) {
        return Connectors.of(byBeanName);
    }

    /**
     * Where each read record goes: recognized by the {@code entity_pair} row
     * that names it, or handed to creation when no row does (IL-18).
     *
     * <p>This capability registers <b>no</b> configuration section. It used to
     * own {@code initialLoad}, and a document still declaring that key is now
     * rejected by name — which is the general rule of the registry rather than
     * anything written here (IL-18.3).
     *
     * <p>Conditional on a datasource, like the job it feeds: matching reads and
     * writes rows, and a deployment with no database has none of them — while
     * still having to start (N6).
     */
    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    LoadedRecordSink loadedRecordSink(
            FlowConfigRepository configs,
            PairLifecycle lifecycle,
            ObjectProvider<CounterpartCreator> creator,
            LoadedLinks links,
            AttachmentIntake attachments,
            IncidentIntake incidents) {
        return new LoadMatcher(
                configs,
                lifecycle,
                new EntityPairRepository(),
                creator.getIfAvailable(CounterpartCreator::unavailable),
                incidents,
                links,
                // In the same unit of work as the pair's first snapshot and its
                // move to SYNCED (IL-20.1): a record the load created and
                // nobody edits afterwards is never delivered by polling, so
                // this is the only moment its attachments are ever put on the
                // books.
                attachments);
    }

    /**
     * What the load records for the phase that attaches links: the links each
     * created entity is missing, and the waits each loaded record ends (D29,
     * F11).
     *
     * <p>Falls back to a bookkeeper that raises on first use where those tables
     * are not deployed, the way the creator falls back to
     * {@code CounterpartCreator::unavailable} three beans up. Not to
     * {@code LoadedLinks.none()}: recording nothing is not a load without
     * links, it is a load that creates entities without them and keeps no
     * record that it did — no wait ever ends, nothing is outstanding, and
     * completion reports the selection finished. A missing store has to be
     * loud, and today it is latent only because both beans hang off the same
     * datasource condition the load itself does.
     */
    @Bean
    LoadedLinks loadedLinks(
            ObjectProvider<LinkAttachmentRepository> attachments,
            ObjectProvider<PendingOperations> operations) {
        LinkAttachmentRepository store = attachments.getIfAvailable();
        PendingOperations waits = operations.getIfAvailable();
        if (store == null || waits == null) {
            return LoadedLinks.unavailable();
        }
        return new LinkBookkeeping(store, waits, Clock.systemUTC());
    }

    /**
     * The load's second pass over what it created (D31): links resolved through
     * this flow's pairs and written to the counterpart, or a pair deferred on
     * the records it is still waiting for.
     */
    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    LinkAttacher linkAttacher(
            FlowConfigRepository configs,
            Connectors connectors,
            LinkAttachmentRepository attachments,
            LinkResolver resolver,
            PairLifecycle lifecycle,
            ObjectProvider<UserIdentityResolvers> users,
            ObjectProvider<EnumDictionaries> dictionaries,
            ObjectProvider<CrossFlowValueSource> lookups,
            ObjectProvider<io.micrometer.core.instrument.MeterRegistry> meters,
            ObjectProvider<LinkWriteConfirmations> confirmations,
            IncidentIntake incidents) {
        return new LinkAttachmentPhase(
                configs,
                connectors,
                attachments,
                resolver,
                lifecycle,
                incidents,
                users.getIfAvailable(UserIdentityResolvers::empty),
                dictionaries.getIfAvailable(EnumDictionaries::empty),
                lookups.getIfAvailable(CrossFlowValueSource::noSubscriptions),
                Clock.systemUTC(),
                java.util.Optional.ofNullable(meters.getIfAvailable())
                        .map(LoadMetrics::micrometer)
                        .orElseGet(LoadMetrics::none),
                confirmations.getIfAvailable(LinkWriteConfirmations::none));
    }

    /**
     * Creation, through the flow's own mapping in both directions and — where
     * the source connector keeps a history — one write per revision (D84).
     *
     * <p>The resolver factory is user-mapping's and the dictionary factory is
     * enum-dictionary's; a deployment with neither falls back to the empty
     * ones, where every identifier and every enum value is unmapped and the
     * field's {@code onUnmapped} policy fires (D26, UM-6.2). The cross-flow
     * value source is still a port cross-flow-dependencies fills in; until it
     * does, a {@code crossFlowLookup} is excluded from creation anyway (D118).
     */
    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    CounterpartCreator counterpartCreator(
            FlowConfigRepository configs,
            Connectors connectors,
            ObjectProvider<UserIdentityResolvers> users,
            ObjectProvider<EnumDictionaries> dictionaries,
            ObjectProvider<CrossFlowValueSource> lookups,
            ObjectProvider<io.micrometer.core.instrument.MeterRegistry> meters,
            IncidentIntake incidents,
            InitialLoadBatchBudget budget) {
        return new LoadCounterpartCreator(
                configs,
                connectors,
                users.getIfAvailable(UserIdentityResolvers::empty),
                dictionaries.getIfAvailable(EnumDictionaries::empty),
                lookups.getIfAvailable(CrossFlowValueSource::noSubscriptions),
                new RevisionReplayProgressRepository(),
                incidents,
                java.util.Optional.ofNullable(meters.getIfAvailable())
                        .map(LoadMetrics::micrometer)
                        .orElseGet(LoadMetrics::none),
                budget.revisions());
    }

    /**
     * The pass that finishes what an interruption left half-applied. Without
     * it, an entity stays at the revision the process died on: its pair exists,
     * so matching never looks at that record again.
     */
    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    ReplayResumer replayResumer(
            FlowConfigRepository configs,
            PairLifecycle lifecycle,
            CounterpartCreator creator,
            LoadedLinks links,
            AttachmentIntake attachments,
            IncidentIntake incidents) {
        if (!(creator instanceof LoadCounterpartCreator replaying)) {
            return ReplayResumer.none();
        }
        return new LoadReplayResumer(
                configs,
                new RevisionReplayProgressRepository(),
                new EntityPairRepository(),
                lifecycle,
                replaying,
                incidents,
                Clock.systemUTC(),
                links,
                // The second and last place a load puts attachment references on
                // the books (IL-20.1): a record whose history is deeper than the
                // batch's revision budget never reaches LoadMatcher.finish, and
                // polling never delivers it again (CD-2).
                attachments);
    }

    /**
     * The pass that creates the counterparts of pairs carrying the permit to
     * create (IL-21). It goes through the one door there is, so it exists only
     * where that door is the matcher; a deployment wired with another sink runs
     * no such pass rather than a second creation path.
     */
    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    PermittedCreations permittedCreations(
            FlowConfigRepository configs,
            Connectors connectors,
            PairLifecycle lifecycle,
            ObjectProvider<LoadedRecordSink> sink) {
        if (!(sink.getIfAvailable() instanceof LoadMatcher matcher)) {
            return PermittedCreations.none();
        }
        return new PermittedCreationPass(
                configs, connectors, new EntityPairRepository(), lifecycle, matcher, Clock.systemUTC());
    }

    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    FlowJobHandlerRegistration initialLoadRegistration(
            FlowConfigRepository configs,
            Connectors connectors,
            ObjectProvider<LoadedRecordSink> sink,
            ObjectProvider<ReplayResumer> resumer,
            ObjectProvider<LinkAttacher> attacher,
            IncidentClosing closing,
            IncidentThreshold threshold,
            InitialLoadBatchBudget budget,
            ObjectProvider<PermittedCreations> permitted) {
        return InitialLoadFlowJobs.initialLoad(
                configs,
                connectors,
                new LoadProgressRepository(),
                sink.getIfAvailable(LoadedRecordSink::ignoring),
                budget,
                Clock.systemUTC(),
                resumer.getIfAvailable(ReplayResumer::none),
                attacher.getIfAvailable(LinkAttacher::none),
                closing,
                threshold,
                permitted.getIfAvailable(PermittedCreations::none));
    }
}
