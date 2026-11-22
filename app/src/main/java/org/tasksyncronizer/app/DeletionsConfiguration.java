package org.tasksyncronizer.app;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.tasksyncronizer.core.changeapplication.ChangeApplication;
import org.tasksyncronizer.core.changeapplication.DeletionTransfer;
import org.tasksyncronizer.core.deletions.DeletionsFlowJobs;
import org.tasksyncronizer.core.deletions.DeletionsSections;
import org.tasksyncronizer.core.deletions.ReconciledDeletions;
import org.tasksyncronizer.core.deletions.ReconciliationCycle;
import org.tasksyncronizer.core.deletions.ReconciliationPassRepository;
import org.tasksyncronizer.core.deletions.ReconciliationSettings;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SectionDescriptor;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.initialload.LoadProgressRepository;
import org.tasksyncronizer.core.operatorconsole.IncidentClosing;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;
import org.tasksyncronizer.core.orchestration.FlowJobHandlerRegistration;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;

import java.time.Clock;

/**
 * Wires the capability by which the platform learns of a deletion into the
 * deployable service (D22–D24, D76).
 *
 * <p><b>The one thing a flow declares, and nothing else.</b> How often the
 * reconciliation pass runs, how much it may read and how long a tombstone is
 * kept are the deployment's (DEL-6, DEL-2) and are read where the pass is
 * scheduled and where it runs; a document declaring any of them is refused by
 * that name rather than accepted and ignored (DEL-6.1).
 *
 * <p><b>A job kind, because it writes {@code entity_pair} rows</b> (D34) — and
 * one kind rather than two, because cleaning up an expired tombstone is a step
 * of the pass. A kind of its own would take the flow's lock every tick in order
 * to find, in almost every one of them, that nothing has expired.
 *
 * <p><b>And a port in front of the applying half.</b> Whether a confirmed
 * deletion travels is decided by the three-way comparison that capability
 * already runs; what it cannot answer is whether this flow carries deletions and
 * whether a tick observed the surviving side change since it was last reconciled
 * — so those two arrive as {@link DeletionTransfer}, and a deployment without
 * this configuration carries no deletion at all.
 */
@Configuration
@EnableConfigurationProperties({ActivationProperties.class, DeletionsProperties.class})
class DeletionsConfiguration {

    /**
     * Unconditional, like every other section bean: a section's schema is a
     * constant, and a deployment with no datasource simply has no document to
     * validate against it.
     */
    @Bean
    SectionDescriptor deletionsSection() {
        return DeletionsSections.DELETIONS;
    }

    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    ReconciliationPassRepository reconciliationPasses() {
        return new ReconciliationPassRepository();
    }

    /**
     * What this capability answers the applying half (DEL-7, DEL-13).
     *
     * <p>Two reads and no writes: the comparison, the write and the pair's state
     * all stay where they were.
     */
    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    DeletionTransfer deletionTransfer(ReconciliationPassRepository passes) {
        return new ReconciledDeletions(passes, new EntityPairRepository());
    }

    /**
     * The pass itself, registered as the handler of its own job kind.
     *
     * <p>It takes the same {@link ChangeApplication} bean the poll cycle takes —
     * the {@code @Primary} one, which is the steady-state replay's decorator
     * where that capability is deployed. Deliberately the same object: what a
     * confirmed deletion does to a pair must not depend on which pass found it
     * (D135).
     *
     * <p>The interval this runs at comes from {@link ActivationProperties},
     * which is where activation reads it too — one setting, one answer. The
     * other three come from {@link DeletionsProperties}, which is where the pass
     * is the only reader: all four are the deployment's (DEL-6.1 refuses a
     * document that declares any of them by name), so none of them may stay a
     * constant with a javadoc calling it a setting.
     */
    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    FlowJobHandlerRegistration reconciliationPassJob(
            FlowConfigRepository configs,
            Connectors connectors,
            ReconciliationPassRepository passes,
            PairLifecycle lifecycle,
            ChangeApplication application,
            IncidentIntake incidents,
            IncidentClosing closing,
            ActivationProperties activation,
            DeletionsProperties properties) {

        ReconciliationSettings settings = new ReconciliationSettings(
                activation.reconciliationInterval(),
                properties.reads(),
                properties.time(),
                properties.tombstoneRetention());
        return DeletionsFlowJobs.reconciliationPass(new ReconciliationCycle(
                configs,
                connectors,
                passes,
                new LoadProgressRepository(),
                new EntityPairRepository(),
                lifecycle,
                application,
                incidents,
                // OPS-9's bookkeeping, for the one job kind that makes a pair a
                // tombstone: DELETED counts as a pair having gone through, and
                // nothing else ever puts one there.
                closing,
                settings,
                Clock.systemUTC()));
    }
}
