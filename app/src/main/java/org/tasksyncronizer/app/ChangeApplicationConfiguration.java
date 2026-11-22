package org.tasksyncronizer.app;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.tasksyncronizer.core.attachments.AttachmentIntake;
import org.tasksyncronizer.core.changeapplication.ChangeApplication;
import org.tasksyncronizer.core.changeapplication.DeletionTransfer;
import org.tasksyncronizer.core.changeapplication.DetectedChangeApplier;
import org.tasksyncronizer.core.changeapplication.MasterRule;
import org.tasksyncronizer.core.changeapplication.OperatorDecisions;
import org.tasksyncronizer.core.changeapplication.Restoration;
import org.tasksyncronizer.core.enumdictionary.EnumDictionaries;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.links.LinkAttachmentRepository;
import org.tasksyncronizer.core.links.LinkResolver;
import org.tasksyncronizer.core.links.PendingOperations;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.usermapping.UserIdentityResolvers;

import java.time.Clock;

/**
 * Wires the applying half into the deployable service (APL-8).
 *
 * <p><b>A step of a tick, not a job.</b> This capability registers no
 * {@code FlowJobKind} and no handler: a job of its own would take the flow's
 * advisory lock in order to find, in the ordinary case, that nothing has
 * diverged. It contributes a {@link ChangeApplication} bean, and
 * {@code change-detection}'s cycle — which already reads every record and
 * already holds the lock — picks it up through its {@code ObjectProvider}.
 *
 * <p><b>The link half travels the carrier, not this bean.</b> A link change is
 * detected here and written by {@code links-attachments}' own pass, which the
 * poll cycle runs as a step of the same tick (LINK-25): so this wires the
 * carrier and the resolver in, and the writing stays where the load's link
 * phase already had it.
 *
 * <p><b>No configuration section.</b> Nothing about applying a change is
 * declared per flow: which fields travel is the mapping's, which direction is
 * the envelope's, and the outcome for a divergence is fixed until a master is
 * declared — which is {@code conflict-resolution}'s section to introduce, in
 * the change that introduces the mechanism.
 */
@Configuration
class ChangeApplicationConfiguration {

    /**
     * The applier itself.
     *
     * <p>The registry factories are {@code user-mapping}'s and
     * {@code enum-dictionary}'s, and a deployment with neither falls back to the
     * empty ones — the same fallbacks the creation path takes, and deliberately
     * the same objects, because a record must not canonize differently
     * depending on which pass read it (D135).
     */
    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    ChangeApplication changeApplication(
            Connectors connectors,
            PairLifecycle lifecycle,
            ObjectProvider<UserIdentityResolvers> users,
            ObjectProvider<EnumDictionaries> dictionaries,
            ObjectProvider<CrossFlowValueSource> lookups,
            IncidentIntake incidents,
            LinkAttachmentRepository carrier,
            LinkResolver links,
            PendingOperations waits,
            ObjectProvider<DeletionTransfer> deletions,
            AttachmentIntake attachments,
            ObjectProvider<MasterRule> master,
            ObjectProvider<Restoration> restoration,
            ObjectProvider<OperatorDecisions> decisions) {

        EntityPairRepository pairs = new EntityPairRepository();
        return new DetectedChangeApplier(
                connectors,
                pairs,
                lifecycle,
                users.getIfAvailable(UserIdentityResolvers::empty),
                dictionaries.getIfAvailable(EnumDictionaries::empty),
                lookups.getIfAvailable(CrossFlowValueSource::noSubscriptions),
                incidents,
                carrier,
                links,
                waits,
                // `deletions` is wired or it is not, and a deployment without it
                // carries no deletion at all — a record one side no longer
                // serves leaves its fields outstanding, which is what APL-3.4
                // did before that capability existed.
                deletions.getIfAvailable(DeletionTransfer::none),
                // Where this tick's reading of a record puts its attachment
                // references (LINK-32). Called with the side actually read and
                // before anything is concluded about whether the record moved:
                // a reference takes no part in the comparison (APL-12), so a
                // record whose only change is a new attachment reads as unmoved.
                attachments,
                // `conflict-resolution` is wired or it is not, and a deployment
                // without it presents every divergence of both sides exactly as
                // APL-5 did before that capability existed. Which side a flow
                // declares master is still read from its document and never
                // from this being present (CR-10).
                master.getIfAvailable(MasterRule::none),
                // `entity-restore` is wired or it is not, and a deployment
                // without it presents every restore the master rule decides as
                // not enabled. Whether a flow restores is still read from its
                // document and never from this being present (RST-1).
                restoration.getIfAvailable(Restoration::none),
                // `conflict-decisions` is wired wherever there is a database: a
                // decision is a row, and the runbook writes one without any
                // surface (D59). Whether one exists is read per pair.
                decisions.getIfAvailable(OperatorDecisions::none),
                // The wall clock, as every other bean of this deployment takes
                // it: what it stamps is when a wait stopped having a subject,
                // and nothing reads that back to decide anything.
                Clock.systemUTC());
    }
}
