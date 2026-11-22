package org.tasksyncronizer.app;

import org.jooq.DSLContext;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.tasksyncronizer.core.activation.FlowActivation;
import org.tasksyncronizer.core.activation.FlowDeactivationListener;
import org.tasksyncronizer.core.changedetection.ChangeDetectionMetrics;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.orchestration.FlowJobScheduler;

/**
 * Wires flow activation into the deployable service: the entry point that turns
 * a configuration document into a flow whose jobs are scheduled (F1, F12, D33).
 *
 * <p>Everything it needs already exists — the flow row, the validating save
 * path, the scheduler, the connector map. What was missing was the order they
 * are called in, and that lives in {@link FlowActivation} rather than here,
 * because it is a correctness property with its own tests rather than assembly
 * detail.
 *
 * <p>Conditional on {@code spring.datasource.url} for the same reason
 * {@link OrchestrationConfiguration} is: there is no flow table to activate
 * against without a database, and {@code java -jar app.jar} has to stay
 * meaningful as a smoke check (N6).
 *
 * <p>An entry point, not a surface: how a person supplies a flow id is
 * {@code flow-admin-api}'s ({@link FlowAdminConfiguration}), which puts its HTTP
 * resources <em>in front of</em> this bean rather than around it. Activation
 * takes no document and creates no flow row — both belong to that surface
 * (FAPI-2, FAPI-3).
 */
@Configuration
@ConditionalOnProperty(name = "spring.datasource.url")
@EnableConfigurationProperties(ActivationProperties.class)
class FlowActivationConfiguration {

    /**
     * @param metrics injected as a provider because it is wired by another
     *                capability's configuration and a deployment may not have
     *                it. What activation needs from it is one call — a stopped
     *                flow's meters go away, or its staleness gauge grows for
     *                the life of the process
     */
    @Bean
    FlowActivation flowActivation(
            DSLContext dsl,
            FlowConfigRepository configs,
            FlowJobScheduler scheduler,
            Connectors connectors,
            ActivationProperties properties,
            ObjectProvider<ChangeDetectionMetrics> metrics) {

        FlowDeactivationListener onDeactivated = flowId ->
                metrics.ifAvailable(registered -> registered.forget(flowId));
        return new FlowActivation(dsl, configs, scheduler, connectors,
                properties.initialLoadInterval(), properties.pollMergeInterval(),
                properties.reconciliationInterval(), properties.attachmentInterval(),
                properties.commentInterval(), onDeactivated);
    }
}
