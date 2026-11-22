package org.tasksyncronizer.app;

import org.jooq.DSLContext;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.tasksyncronizer.core.usermapping.RegistryUserIdentityResolvers;
import org.tasksyncronizer.core.usermapping.UserIdentityResolvers;
import org.tasksyncronizer.core.usermapping.UserMappingRepository;
import org.tasksyncronizer.core.usermapping.UserMappingService;
import org.tasksyncronizer.core.usermapping.UserRegistryCache;

import java.time.Clock;

/**
 * Wires the user identity registry into the deployable service: the cache
 * resolution reads through, the factory that binds a resolver to one side of
 * one flow (UM-8), and the entry point an operator's directory import and
 * manual confirmations go through.
 *
 * <p>Conditional on a datasource, like every other capability that owns a
 * table: a deployment with no database still has to start (N6), and there it
 * simply has no registry — which is not a degraded mode but the specified one,
 * the empty registry every identifier is unmapped in, with the field's
 * {@code onUnmapped} policy taking over (D26, UM-6.2). {@code InitialLoad}'s
 * call sites fall back to {@link UserIdentityResolvers#empty()} for exactly
 * that reason, so a deployment that has imported nothing behaves as it did
 * before this capability existed.
 *
 * <p>{@link UserMappingService} takes a pool-bound {@link DSLContext}, unlike
 * anything that writes {@code entity_pair}. The registry belongs to a system
 * rather than to a flow — two flows over one connector share it — so its writes
 * deliberately take no flow advisory lock (D34's third stated exception,
 * asserted by {@code RegistryWriteTakesNoFlowLockTest}).
 *
 * <p>No operator surface (N8) yet: like {@code FlowActivation}, this is a bean
 * called from inside the process, shaped so a console later stands in front of
 * it rather than beside it.
 */
@Configuration
class UserMappingConfiguration {

    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    UserMappingRepository userMappingRepository() {
        return new UserMappingRepository();
    }

    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    UserRegistryCache userRegistryCache(UserMappingRepository repository) {
        return new UserRegistryCache(repository);
    }

    /**
     * One per node and shared by every flow, the way the schema cache behind it
     * is: the registry is a system's, and the per-pass view each job latches is
     * built inside rather than handed out per flow.
     */
    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    UserIdentityResolvers userIdentityResolvers(UserRegistryCache cache) {
        return new RegistryUserIdentityResolvers(cache);
    }

    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    UserMappingService userMappingService(
            DSLContext dsl, UserMappingRepository repository, UserRegistryCache cache) {
        return new UserMappingService(dsl, repository, cache, Clock.systemUTC());
    }
}
