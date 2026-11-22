package org.tasksyncronizer.app;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SectionDescriptor;
import org.tasksyncronizer.core.orchestration.FlowJobHandlerRegistration;
import org.tasksyncronizer.core.pair.DeferredOperations;
import org.tasksyncronizer.core.pair.PairFlowJobs;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.pair.PairLifecycleSections;
import org.tasksyncronizer.core.pair.PollMergeCycleBody;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;
import org.tasksyncronizer.core.operatorconsole.IncidentThreshold;

import java.time.Clock;

/**
 * Wires entity-pair-lifecycle into the deployable service: the section that
 * declares the deferred-work TTL (D30) and the two flow jobs that mutate
 * {@code entity_pair} under the flow's advisory lock (D34).
 *
 * <p>No {@link javax.sql.DataSource} and no {@code DSLContext} reaches
 * {@link PairLifecycle}. Every one of its methods takes the context the running
 * handler was handed — the connection holding the lock — and a context injected
 * here would be a second, unlocked route to the same rows.
 *
 * <p>Both jobs ship <em>unscheduled</em>. Nothing calls
 * {@code FlowJobScheduler.schedule} for a flow today — flow activation is
 * nobody's change yet — so registering the handlers is the whole of what this
 * capability can deliver, exactly as it is for {@code POLL_MERGE_TICK}.
 */
@Configuration
class EntityPairLifecycleConfiguration {

    /**
     * Unconditional, like {@link MappingConfiguration}'s: a section's schema is
     * a constant, and a deployment with no datasource simply has no document to
     * validate it against.
     */
    @Bean
    SectionDescriptor deferredWorkSection() {
        return PairLifecycleSections.DEFERRED_WORK;
    }

    /**
     * The deferred-operation store, or the one that says out loud that there
     * is none. links-attachments' {@code pending_operation}-backed bean
     * replaces it by simply existing.
     *
     * <p>Resolved through an {@link ObjectProvider} rather than by declaring a
     * {@code @ConditionalOnMissingBean} fallback bean. This is a
     * component-scanned {@code @Configuration}, not an auto-configuration, so
     * that condition is evaluated in scan order: it would depend on where
     * links-attachments' configuration class happens to sort, and if it lost
     * the race both beans would exist and this factory method would fail on an
     * ambiguous dependency. A provider picks the real one whenever it is
     * registered, in any order.
     */
    @Bean
    PairLifecycle pairLifecycle(ObjectProvider<DeferredOperations> deferredOperations) {
        return new PairLifecycle(
                Clock.systemUTC(),
                deferredOperations.getIfAvailable(DeferredOperations::unavailable));
    }

    /**
     * The poll/merge tick's lock-holding handler, owning no polling or merge
     * logic of its own. change-detection contributes a
     * {@link PollMergeCycleBody} bean when it lands; until then the tick runs
     * its state work alone. Not a second registration for the same job kind —
     * orchestration refuses those, which is why the body is injected here
     * rather than registered there.
     */
    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    FlowJobHandlerRegistration pollMergeTickRegistration(
            PairLifecycle lifecycle, ObjectProvider<PollMergeCycleBody> cycleBody) {
        return PairFlowJobs.pollMergeTick(
                lifecycle, cycleBody.getIfAvailable(() -> (flowId, lockedContext) -> { }));
    }

    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    FlowJobHandlerRegistration deferredTtlExpiryRegistration(
            PairLifecycle lifecycle,
            FlowConfigRepository configs,
            IncidentIntake incidents,
            IncidentThreshold threshold) {
        return PairFlowJobs.deferredTtlExpiry(lifecycle, configs, incidents, threshold);
    }
}
