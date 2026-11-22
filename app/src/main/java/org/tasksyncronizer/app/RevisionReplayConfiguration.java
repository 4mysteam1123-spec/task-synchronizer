package org.tasksyncronizer.app;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.tasksyncronizer.core.changeapplication.ChangeApplication;
import org.tasksyncronizer.core.changeapplication.MasterRule;
import org.tasksyncronizer.core.enumdictionary.EnumDictionaries;
import org.tasksyncronizer.core.flowconfig.SectionDescriptor;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.initialload.RevisionReplayProgressRepository;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.revisionreplay.BlockedReplays;
import org.tasksyncronizer.core.revisionreplay.RevisionReplaySections;
import org.tasksyncronizer.core.revisionreplay.SteadyStateReplay;
import org.tasksyncronizer.core.usermapping.UserIdentityResolvers;

import java.time.Clock;

/**
 * Wires the steady-state half of the per-revision replay into the deployable
 * service (F20, D109).
 *
 * <p><b>A decorator over the applying half, not a job and not a branch inside
 * one.</b> This capability registers no {@code FlowJobKind}: what it does is
 * decided about a record the poll cycle has already read, under the lock that
 * cycle already holds. It stands in front of {@code change-application}'s bean
 * and hands on every record it does not take — so a deployment without this
 * configuration behaves exactly as that capability shipped, and one with it
 * behaves that way for every flow that has not asked for anything else.
 *
 * <p><b>Why {@code @Primary} rather than a second injection point.</b> The poll
 * cycle asks for one {@link ChangeApplication} and must not learn that there can
 * be two: a cycle that knew about the decorator would be the place the ordering
 * of the two is decided, which is wiring rather than detection. The delegate is
 * named explicitly for the same reason — an unqualified injection here would
 * resolve to the primary, which is this bean.
 */
@Configuration
class RevisionReplayConfiguration {

    /**
     * Unconditional, like every other section bean: a section's schema is a
     * constant, and a deployment with no datasource simply has no document to
     * validate against it.
     */
    @Bean
    SectionDescriptor revisionReplaySection() {
        return RevisionReplaySections.REVISION_REPLAY;
    }

    @Bean
    @Primary
    @ConditionalOnProperty(name = "spring.datasource.url")
    ChangeApplication revisionReplayingChangeApplication(
            @Qualifier("changeApplication") ChangeApplication ordinary,
            Connectors connectors,
            PairLifecycle lifecycle,
            ObjectProvider<UserIdentityResolvers> users,
            ObjectProvider<EnumDictionaries> dictionaries,
            ObjectProvider<CrossFlowValueSource> lookups,
            IncidentIntake incidents,
            ObjectProvider<MasterRule> master) {

        return new SteadyStateReplay(
                ordinary,
                connectors,
                new EntityPairRepository(),
                lifecycle,
                // The same fallbacks the ordinary path and the creation path
                // take, and deliberately the same objects: a record must not
                // canonize differently depending on which pass read it (D135).
                users.getIfAvailable(UserIdentityResolvers::empty),
                dictionaries.getIfAvailable(EnumDictionaries::empty),
                lookups.getIfAvailable(CrossFlowValueSource::noSubscriptions),
                // The record `initial-load` owns and this capability continues
                // rather than duplicating (D86, D112).
                new RevisionReplayProgressRepository(),
                incidents,
                // Asked for one thing and never for the tie-break: a stopped batch
                // has to be counted (D113, RR-6), and the count is one aggregate
                // over one journal rather than a second number beside it. The
                // declared master takes no part in a replay at all (RR-6.3).
                master.getIfAvailable(MasterRule::none),
                // The question "is this pair's stop already standing" — the same
                // one RR-9's rebasing hold is made of, asked so that a batch met
                // again on the next tick is not counted as a second one (RR-6.1).
                new BlockedReplays(new SyncIncidentRepository()),
                Clock.systemUTC());
    }
}
