package org.tasksyncronizer.app;

import org.jooq.DSLContext;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.tasksyncronizer.api.ConsoleProperties;
import org.tasksyncronizer.api.FlowAdminProperties;
import org.tasksyncronizer.api.conflictdecisions.ConflictDecisionsController;
import org.tasksyncronizer.core.changeapplication.OperatorDecisions;
import org.tasksyncronizer.core.conflictdecisions.PairDecisions;
import org.tasksyncronizer.core.conflictdecisions.StoredOperatorDecisions;
import org.tasksyncronizer.core.conflictresolution.DiscardedValueRepository;
import org.tasksyncronizer.core.flowadmin.FlowStateRepository;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.operatorconsole.OperatorJournal;
import org.tasksyncronizer.core.operatorconsole.ResolutionRepository;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;
import org.tasksyncronizer.core.pair.EntityPairRepository;

import java.time.Clock;

/**
 * The operator's decisions about one pair (DEC-2 … DEC-5, D153).
 *
 * <p>Two halves on two conditions. What <em>executes</em> a decision — the
 * applying half's port onto {@code resolution} and the journal — is wired
 * wherever there is a database, because a decision is a row and the runbook
 * writes one by hand on a deployment with no surface at all (D59). Where a
 * decision is <em>accepted</em> is up on the console's flag, beside the
 * comparison block the destructive forms are submitted from (OCC-5); it brings
 * no security filter chain (OPS-17.2) and takes no flow advisory lock (OPS-8,
 * D34).
 */
@Configuration
class ConflictDecisionsConfiguration {

    /**
     * What the applying half asks of every delivered pair: the decisions about
     * it a tick has taken and nobody has carried out (DEC-1). Runs on the
     * context holding the flow's lock, like every other writer on that path.
     */
    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    OperatorDecisions operatorDecisions(ResolutionRepository resolutions) {
        // The same clock every other writer on this path takes.
        return new StoredOperatorDecisions(resolutions,
                new DiscardedValueRepository(Clock.systemUTC()), Clock.systemUTC());
    }

    @Configuration
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnProperty(name = ConsoleProperties.ENABLED_PROPERTY, havingValue = "true")
    static class Surface {

        @Bean
        PairDecisions pairDecisions(
                DSLContext dsl,
                SyncIncidentRepository incidents,
                ResolutionRepository resolutions,
                OperatorJournal journal,
                Connectors connectors,
                ObjectProvider<FlowAdminProperties> account) {

            // The one account the deployment has (D128), as ConsoleConfiguration reads it.
            String actor = account.stream().findFirst()
                    .map(FlowAdminProperties::username)
                    .orElse("operator");
            return new PairDecisions(dsl, incidents, resolutions, journal, new FlowStateRepository(),
                    new EntityPairRepository(), new FlowConfigRepository(), connectors, actor, Clock.systemUTC());
        }

        @Bean
        ConflictDecisionsController conflictDecisionsController(
                PairDecisions decisions, DSLContext dsl, ResolutionRepository resolutions) {

            return new ConflictDecisionsController(decisions, dsl, resolutions);
        }
    }
}
