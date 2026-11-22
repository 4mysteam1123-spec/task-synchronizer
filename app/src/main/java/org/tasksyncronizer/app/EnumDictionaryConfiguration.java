package org.tasksyncronizer.app;

import org.jooq.DSLContext;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.tasksyncronizer.core.enumdictionary.ConfiguredFlow;
import org.tasksyncronizer.core.enumdictionary.ConfiguredFlows;
import org.tasksyncronizer.core.enumdictionary.EnumDictionaries;
import org.tasksyncronizer.core.enumdictionary.EnumDictionaryRepository;
import org.tasksyncronizer.core.enumdictionary.EnumDictionaryService;
import org.tasksyncronizer.core.enumdictionary.StoredEnumDictionaries;
import org.tasksyncronizer.core.enumdictionary.StoredEnumDictionaryFields;
import org.tasksyncronizer.core.flowadmin.FlowState;
import org.tasksyncronizer.core.flowadmin.FlowStateRepository;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.StoredFlowConfig;
import org.tasksyncronizer.core.mapping.EnumDictionaryFields;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Wires the enum dictionary into the deployable service: the store, the factory
 * that binds one side of one flow to its half of a pair's values (ENM-6), and
 * the port the save path asks its collision question through (MAP-3.9).
 *
 * <p>Conditional on a datasource, like every other capability that owns a
 * table. A deployment without one has no dictionary, and that is the specified
 * state rather than a degraded one: every canonical field then resolves through
 * whatever its side declares inline, and through nothing else.
 */
@Configuration
class EnumDictionaryConfiguration {

    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    EnumDictionaryRepository enumDictionaryRepository() {
        return new EnumDictionaryRepository();
    }

    /**
     * One per node and shared by every flow. What is <em>not</em> shared is
     * anything it loads: values are latched to the tick that read them and go
     * no further (ENM-9), which is the whole reason a value added to a running
     * flow's dictionary reaches it on the next tick.
     */
    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    EnumDictionaries enumDictionaries(EnumDictionaryRepository repository) {
        return new StoredEnumDictionaries(repository);
    }

    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    EnumDictionaryFields enumDictionaryFields(DSLContext dsl, EnumDictionaryRepository repository) {
        return new StoredEnumDictionaryFields(dsl, repository);
    }

    /**
     * The flows the write path decides ENM-7 and ENM-8 by: every configured
     * flow of this deployment, with the state an operator asked for.
     *
     * <p>Composed here rather than queried inside the capability, because
     * {@code flow.state} belongs to {@code flow-admin-api} and
     * {@code flow.config} to {@code flow-config} — two layers above this one.
     * A flow with no document is left out: it spans no pair of systems, so no
     * dictionary edit can affect it and it has nothing to say about one.
     *
     * <p><b>Two queries, and never one per flow.</b> Each repository is asked
     * once for everything it owns and the two answers are joined here. Reading
     * the documents one flow at a time is an N+1 over rows the listing already
     * returned, and it is not paid once: the write path asks this question on
     * every {@code add}, so filling a dictionary of nine hundred area paths
     * through the service would pay it nine hundred times. One query each is
     * what the layering allows — a join over both columns would put
     * {@code flow.config} into the state repository or the reverse.
     */
    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    ConfiguredFlows configuredFlows(FlowStateRepository states, FlowConfigRepository configs) {
        return dsl -> {
            Map<UUID, FlowState> desired = states.allFlows(dsl);
            List<ConfiguredFlow> configured = new ArrayList<>();
            for (StoredFlowConfig stored : configs.allConfigured(dsl)) {
                configured.add(new ConfiguredFlow(
                        stored.flowId(),
                        desired.get(stored.flowId()) == FlowState.ACTIVE,
                        stored.document()));
            }
            return List.copyOf(configured);
        };
    }

    /**
     * The entry point an operator's dictionary edits go through (ENM-10).
     *
     * <p>Takes a pool-bound {@link DSLContext}, unlike anything that writes
     * {@code entity_pair}: a dictionary belongs to a pair of systems and is
     * shared by every flow spanning it, so its writes deliberately take no flow
     * advisory lock (D34, asserted by {@code DictionaryWriteTakesNoFlowLockTest}).
     * With several flows over one pair, no single flow's lock would even be the
     * right one to take.
     *
     * <p>No operator surface yet: like {@code UserMappingService}, this is a
     * bean called from inside the process, shaped so a console later stands in
     * front of it rather than beside it.
     */
    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    EnumDictionaryService enumDictionaryService(
            DSLContext dsl, EnumDictionaryRepository repository, ConfiguredFlows flows) {
        return new EnumDictionaryService(dsl, repository, flows, Clock.systemUTC());
    }
}
