package org.tasksyncronizer.app;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.tasksyncronizer.core.activation.FlowActivation;
import org.tasksyncronizer.core.flowadmin.FlowStateRepository;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SectionDescriptor;
import org.tasksyncronizer.core.initialload.RevisionReplayProgressRepository;
import org.tasksyncronizer.core.operatorconsole.IncidentClosing;
import io.micrometer.core.instrument.MeterRegistry;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;
import org.tasksyncronizer.core.operatorconsole.IncidentMetrics;
import org.tasksyncronizer.core.operatorconsole.IncidentReview;
import org.tasksyncronizer.core.operatorconsole.FlowStopping;
import org.tasksyncronizer.core.operatorconsole.IncidentThreshold;
import org.tasksyncronizer.core.operatorconsole.OpenCauseThreshold;
import org.tasksyncronizer.core.operatorconsole.OperatorConsoleSections;
import org.tasksyncronizer.core.changedetection.WatermarkRepository;
import org.tasksyncronizer.core.operatorconsole.OperatorJournal;
import org.tasksyncronizer.core.operatorconsole.PairIncidentClosing;
import org.tasksyncronizer.core.operatorconsole.PlatformFlowStop;
import org.tasksyncronizer.core.operatorconsole.StoredOperatorJournal;
import org.tasksyncronizer.core.operatorconsole.ResolutionRepository;
import org.tasksyncronizer.core.operatorconsole.StoredIncidentReview;
import org.tasksyncronizer.core.operatorconsole.StoringIncidentIntake;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;

import java.time.Clock;

/**
 * Wires the intake point every other capability reports through (OPS-6).
 *
 * <p>Conditional on a datasource, because the intake writes a row: a deployment
 * with no database has no {@code sync_incident} to write to — and still has to
 * start (N6). Such a deployment does no flow work either, so nothing raises.
 *
 * <p>The fallback is deliberately <em>not</em> a second store. It is the log,
 * and it exists only for the artifact that has no database at all; OPS-6.3
 * forbids a capability limiting itself to the log where a store exists, and
 * where one does this bean is the store.
 */
@Configuration
class OperatorConsoleConfiguration {

    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    SyncIncidentRepository syncIncidentRepository() {
        return new SyncIncidentRepository();
    }

    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    IncidentIntake incidentIntake(
            SyncIncidentRepository incidents,
            FlowConfigRepository configs,
            ObjectProvider<MeterRegistry> meters) {
        return new StoringIncidentIntake(incidents, configs, metrics(meters), Clock.systemUTC());
    }

    /**
     * The deployment's existing observability pipeline, or nothing (OPS-15,
     * D58). This capability introduces no channel of its own.
     */
    private static IncidentMetrics metrics(ObjectProvider<MeterRegistry> meters) {
        MeterRegistry registry = meters.getIfAvailable();
        return registry == null ? IncidentMetrics.none() : IncidentMetrics.micrometer(registry);
    }

    @Bean
    @ConditionalOnMissingBean(IncidentIntake.class)
    IncidentIntake loggingIncidentIntake() {
        return IncidentIntake.logging();
    }

    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    ResolutionRepository resolutionRepository() {
        return new ResolutionRepository();
    }

    /**
     * The two steps the poll tick gains: applying accepted decisions and the
     * pull over outdated incidents (OPS-8, OPS-10, OPS-18).
     */
    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    IncidentReview incidentReview(
            SyncIncidentRepository incidents,
            ResolutionRepository resolutions,
            PairLifecycle lifecycle,
            OperatorJournal journal) {
        // The journal is a dependency of the review and not only of the
        // surface, because one form of decision is applied rather than merely
        // accepted: a watermark wound back is a cursor that moved, and the
        // entry saying so can only be written where the move happens — under
        // the flow's lock, in the tick (APL-7, OPS-12).
        return new StoredIncidentReview(incidents, resolutions, lifecycle,
                new EntityPairRepository(), new RevisionReplayProgressRepository(),
                new WatermarkRepository(), journal, Clock.systemUTC());
    }

    @Bean
    @ConditionalOnMissingBean(IncidentReview.class)
    IncidentReview noIncidentReview() {
        return IncidentReview.none();
    }

    /** What closes an incident: the pair behind it going through (OPS-9). */
    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    IncidentClosing incidentClosing(SyncIncidentRepository incidents) {
        return new PairIncidentClosing(incidents, new EntityPairRepository(), Clock.systemUTC());
    }

    @Bean
    @ConditionalOnMissingBean(IncidentClosing.class)
    IncidentClosing noIncidentClosing() {
        return IncidentClosing.none();
    }

    /**
     * The threshold section, registered like any other capability's: its own
     * reserved key, the level it attaches to and the schema of its own subtree,
     * shipped next to the code that reads it.
     *
     * <p>Unconditional, unlike the beans above. A section is what the save path
     * validates a document against, and a deployment that accepted a document
     * only to reject it after a datasource appeared would be refusing a document
     * for a reason that has nothing to do with the document.
     */
    @Bean
    SectionDescriptor incidentThresholdSection() {
        return OperatorConsoleSections.INCIDENT_THRESHOLD;
    }

    /** Where a record of each side can be opened (OPS-2). */
    @Bean
    SectionDescriptor recordUrlsSection() {
        return OperatorConsoleSections.RECORD_URLS;
    }

    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    OperatorJournal operatorJournal() {
        return new StoredOperatorJournal(Clock.systemUTC());
    }

    @Bean
    @ConditionalOnMissingBean(OperatorJournal.class)
    OperatorJournal noOperatorJournal() {
        return OperatorJournal.none();
    }

    /**
     * Stopping a flow: its desired state through the one writer of that column,
     * its jobs off the schedule, and the reason in the journal — all three, or
     * the deployment would produce the very divergence it presents as a fault
     * (OPS-11, FAPI-5).
     */
    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    FlowStopping flowStopping(
            ObjectProvider<FlowActivation> activation, OperatorJournal journal) {
        // Resolved on use rather than injected: activation needs the
        // deployment's connectors and its scheduler, and a threshold that held
        // one eagerly would make every context that counts incidents depend on
        // both — including the ones with no database, which still have to start
        // (N6).
        return new PlatformFlowStop(new FlowStateRepository(),
                flowId -> activation.getObject().deactivate(flowId), journal);
    }

    @Bean
    @ConditionalOnMissingBean(FlowStopping.class)
    FlowStopping noFlowStopping() {
        return FlowStopping.none();
    }

    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    IncidentThreshold incidentThreshold(
            SyncIncidentRepository incidents,
            FlowStopping stopping,
            ObjectProvider<MeterRegistry> meters) {
        return new OpenCauseThreshold(incidents, stopping, metrics(meters), Clock.systemUTC());
    }

    @Bean
    @ConditionalOnMissingBean(IncidentThreshold.class)
    IncidentThreshold noIncidentThreshold() {
        return IncidentThreshold.none();
    }
}
