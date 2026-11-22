package org.tasksyncronizer.app;

import org.jooq.DSLContext;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.tasksyncronizer.api.ConsoleProperties;
import org.tasksyncronizer.api.conflictconsole.ConflictConsoleController;
import org.tasksyncronizer.core.conflictconsole.ComparisonOfALiveRead;
import org.tasksyncronizer.core.conflictconsole.ComparisonRegistries;
import org.tasksyncronizer.core.conflictconsole.DiscardedValueRead;
import org.tasksyncronizer.core.conflictconsole.PairComparisons;
import org.tasksyncronizer.core.enumdictionary.EnumDictionaries;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.links.LinkResolver;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.mapping.EnumDictionary;
import org.tasksyncronizer.core.mapping.UserIdentityResolver;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.usermapping.UserIdentityResolvers;

import java.time.Clock;

/**
 * The conflict console (OCC-1, OCC-5): what the platform destroyed and what the
 * next tick would do, shown to an operator.
 *
 * <p>Up on the console's flag, the precedent of pair inspection: an operator's
 * triage rather than authoring. It brings no security filter chain (OPS-17.2),
 * and takes no flow advisory lock — everything it does is a read on a pooled
 * connection (D34).
 */
@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = ConsoleProperties.ENABLED_PROPERTY, havingValue = "true")
class ConflictConsoleConfiguration {

    @Bean
    DiscardedValueRead discardedValueRead() {
        return new DiscardedValueRead();
    }

    /**
     * The two registries the comparison block resolves through (OCC-5), read
     * over a context minted per call: a registry latched by the pooled context
     * would keep what it read for the life of the process (ENM-9, UM-11,
     * OneCallContext). A bean of its own so that rule is held by
     * {@code SurfaceRegistriesAreNotLatchedToTheProcessTest} like the dry run's.
     */
    @Bean
    ComparisonRegistries comparisonRegistries(
            DSLContext dsl,
            ObjectProvider<UserIdentityResolvers> users,
            ObjectProvider<EnumDictionaries> dictionaries) {

        UserIdentityResolvers resolvers = users.getIfAvailable(UserIdentityResolvers::empty);
        EnumDictionaries store = dictionaries.getIfAvailable(EnumDictionaries::empty);
        return new ComparisonRegistries() {

            @Override
            public UserIdentityResolver users(FlowConfigEnvelope envelope, SideLabel side) {
                return resolvers.forSide(OneCallContext.of(dsl), envelope, side);
            }

            @Override
            public EnumDictionary enums(FlowConfigEnvelope envelope, SideLabel side) {
                return store.forSide(OneCallContext.of(dsl), envelope, side);
            }
        };
    }

    /** The comparison block of the pair card (OCC-5), handed both live answers. */
    @Bean
    ComparisonOfALiveRead comparisonOfALiveRead(
            DSLContext dsl, ComparisonRegistries registries, ObjectProvider<CrossFlowValueSource> lookups) {

        return new PairComparisons(dsl, new LinkResolver(new EntityPairRepository()), registries,
                lookups.getIfAvailable(CrossFlowValueSource::noSubscriptions));
    }

    @Bean
    ConflictConsoleController conflictConsoleController(DSLContext dsl, DiscardedValueRead journal) {
        return new ConflictConsoleController(dsl, journal, Clock.systemUTC());
    }
}
