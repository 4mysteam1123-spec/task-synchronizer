package org.tasksyncronizer.app;

import org.flywaydb.core.Flyway;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.flowconfig.ActiveFlows;
import org.tasksyncronizer.core.flowconfig.DeployedConnectors;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.FlowConfigService;
import org.tasksyncronizer.core.flowconfig.FlowConfigStartupValidation;
import org.tasksyncronizer.core.flowconfig.FlowConfigValidator;
import org.tasksyncronizer.core.flowconfig.FlowValidationReport;
import org.tasksyncronizer.core.flowconfig.SectionDescriptor;
import org.tasksyncronizer.core.flowconfig.SectionSchemaRegistry;

import javax.sql.DataSource;
import java.util.List;
import java.util.Map;


/**
 * Wires the per-flow configuration document into the deployable service (§8.3),
 * and runs D11's startup half against every stored document.
 *
 * <p>Conditional on {@code spring.datasource.url} for the same reason
 * {@link OrchestrationConfiguration} is: without a database there is no {@code
 * flow} table to read documents from, and {@code java -jar app.jar} has to stay
 * meaningful as a smoke check.
 */
@Configuration
@ConditionalOnProperty(name = "spring.datasource.url")
class FlowConfigConfiguration {

    private static final Logger LOG = LoggerFactory.getLogger(FlowConfigConfiguration.class);

    /**
     * Depends on the migrated schema rather than the {@link DataSource} alone:
     * {@code flow.config} and {@code flow.config_version} arrive with
     * {@code V5__flow_config.sql}, so a context that could read this table
     * before Flyway ran would query columns that do not exist yet.
     *
     * <p>Boot's own jOOQ auto-configuration is excluded in {@link Application},
     * so this is the {@code DSLContext} the service uses. It carries no Spring
     * transaction integration on purpose — {@link FlowConfigService} manages
     * its own transaction through jOOQ, and a flow job's database work runs on
     * the connection holding that flow's advisory lock (D34), never on an
     * ambient one.
     */
    @Bean
    DSLContext dslContext(DataSource dataSource, Flyway migratedSchema) {
        return DSL.using(dataSource, SQLDialect.POSTGRES);
    }

    /**
     * Assembles whatever sections the deployed capabilities registered. Every
     * capability that needs per-flow configuration contributes one
     * {@link SectionDescriptor} bean next to the code that reads it; none has
     * landed yet, so today this registry is empty and a document may carry the
     * envelope alone. That is the intended end state of the mechanism, not a
     * placeholder: the envelope's schema does not change as capabilities land.
     */
    @Bean
    SectionSchemaRegistry sectionSchemaRegistry(ObjectProvider<SectionDescriptor> descriptors) {
        return SectionSchemaRegistry.of(descriptors.stream().toList());
    }

    /**
     * The connector names a side of a flow may declare (FC-5.4).
     *
     * <p>Keyed by bean name, exactly as {@code Connectors.of} is, because that
     * is the name a side of a flow declares — a connector filed under anything
     * else could never be found from a document.
     *
     * <p>A deployment serving none keeps {@link DeployedConnectors#unknown()},
     * and the difference is not cosmetic: over an empty set the named reading
     * would report every side of every document as naming a connector that does
     * not exist — noise instead of a finding.
     */
    @Bean
    @ConditionalOnMissingBean(DeployedConnectors.class)
    DeployedConnectors deployedConnectors(Map<String, Connector> byBeanName) {
        return byBeanName.isEmpty()
                ? DeployedConnectors.unknown()
                : DeployedConnectors.named(byBeanName.keySet());
    }

    @Bean
    FlowConfigRepository flowConfigRepository() {
        return new FlowConfigRepository();
    }

    @Bean
    FlowConfigValidator flowConfigValidator(
            SectionSchemaRegistry registry, DeployedConnectors deployedConnectors) {
        return new FlowConfigValidator(registry, deployedConnectors);
    }

    @Bean
    FlowConfigService flowConfigService(
            DSLContext dsl, FlowConfigRepository repository, FlowConfigValidator validator) {
        return new FlowConfigService(dsl, repository, validator);
    }

    @Bean
    FlowConfigStartupValidation flowConfigStartupValidation(
            DSLContext dsl,
            FlowConfigRepository repository,
            FlowConfigValidator validator,
            ActiveFlows activeFlows) {
        return new FlowConfigStartupValidation(dsl, repository, validator, activeFlows);
    }

    /**
     * Runs D11's startup half once the context is up.
     *
     * <p>A bean of its own rather than an {@code @EventListener} method on this
     * configuration class: a listener method here would have to reach the
     * validation bean this same class defines, and a configuration class
     * injecting its own product is the kind of self-reference that resolves by
     * luck of ordering.
     */
    @Bean
    StartupValidationRunner flowConfigStartupValidationRunner(FlowConfigStartupValidation validation) {
        return new StartupValidationRunner(validation);
    }

    /**
     * Validates on {@link ApplicationReadyEvent} rather than during refresh, so
     * it sees the section registry the deployed capabilities actually
     * contributed, not a half-built context.
     *
     * <p>An invalid document does not stop the service. It cannot: the whole
     * point of validating per flow and continuing is that one flow whose
     * document is out of date is not a reason to leave every other flow
     * unsynchronized. The report is logged — at ERROR, by
     * {@link FlowConfigStartupValidation} itself — and an operator acts on it.
     * Refusing to start would turn one administrator's edit on one external
     * system into an outage of every flow in the deployment.
     */
    static final class StartupValidationRunner implements ApplicationListener<ApplicationReadyEvent> {

        private final FlowConfigStartupValidation validation;

        StartupValidationRunner(FlowConfigStartupValidation validation) {
            this.validation = validation;
        }

        @Override
        public void onApplicationEvent(ApplicationReadyEvent event) {
            List<FlowValidationReport> reports = validation.validateActiveFlows();
            long invalid = reports.stream().filter(report -> !report.valid()).count();
            if (invalid > 0) {
                LOG.error("{} of {} stored flow configuration(s) are invalid — those flows would act on a"
                                + " configuration that cannot be honored until it is corrected (D11)",
                        invalid, reports.size());
            }
        }
    }
}
