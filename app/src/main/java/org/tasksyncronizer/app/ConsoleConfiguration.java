package org.tasksyncronizer.app;

import org.jooq.DSLContext;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.tasksyncronizer.api.ConsoleController;
import org.tasksyncronizer.api.ConsoleProperties;
import org.tasksyncronizer.api.FlowAdminProperties;
import org.tasksyncronizer.core.flowadmin.FlowStateRepository;
import org.tasksyncronizer.core.operatorconsole.ConsoleService;
import org.tasksyncronizer.core.operatorconsole.OperatorJournal;
import org.tasksyncronizer.core.operatorconsole.ResolutionRepository;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;

import java.time.Clock;

/**
 * The console's own HTTP paths, up on the console's own setting (OPS-17).
 *
 * <p>Its own flag rather than the flow-admin one: triage and lifecycle
 * management are switched on by different deployments at different times — the
 * node an operator looks at what is stuck on need not be the one where somebody
 * can replace a document and stop a flow.
 *
 * <p>It brings <b>no</b> security filter chain. Which paths are anonymous and
 * which need credentials is declared by the one module that owns the chain
 * ({@code api}); a second chain here could open a path in a surface this
 * capability does not own, and "what is open" would stop reading in one place
 * (OPS-17.2).
 */
@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = ConsoleProperties.ENABLED_PROPERTY, havingValue = "true")
@EnableConfigurationProperties(ConsoleProperties.class)
class ConsoleConfiguration {

    @Bean
    ConsoleService consoleService(
            DSLContext dsl,
            SyncIncidentRepository incidents,
            ResolutionRepository resolutions,
            OperatorJournal journal,
            ObjectProvider<FlowAdminProperties> account) {

        // The one account the deployment has (D128) — named after the surface
        // that introduced it, and shared by every surface since.
        String actor = account.stream().findFirst()
                .map(FlowAdminProperties::username)
                .orElse("operator");
        return new ConsoleService(dsl, incidents, resolutions, journal,
                new FlowStateRepository(), actor, Clock.systemUTC());
    }

    @Bean
    ConsoleController consoleController(ConsoleService console) {
        return new ConsoleController(console);
    }
}
