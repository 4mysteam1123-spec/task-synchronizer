package org.tasksyncronizer.app;

import org.jooq.DSLContext;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.tasksyncronizer.core.changeapplication.MasterRule;
import org.tasksyncronizer.core.conflictresolution.DeclaredMasterFacts;
import org.tasksyncronizer.core.conflictresolution.DiscardedValueRepository;
import org.tasksyncronizer.core.conflictresolution.MasterTieBreak;
import org.tasksyncronizer.core.conflictresolution.MasterSections;
import org.tasksyncronizer.core.conflictresolution.StoredMasterFacts;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SectionDescriptor;
import org.tasksyncronizer.core.pair.EntityPairRepository;

import java.time.Clock;

/**
 * Wires the tie-break by a declared master into the deployable service (§6.1,
 * D51–D53, D65).
 *
 * <p><b>No job kind and no pass of its own.</b> Master is asked at one point
 * inside the poll tick — where the applying half has collected the fields both
 * sides moved — and a job that took the flow's advisory lock in order to find,
 * on almost every tick, that nothing is contested would be a cost paid for
 * nothing. It contributes a port, and {@code change-application} picks it up
 * through its {@code ObjectProvider} exactly as it picks up the transfer of
 * deletions.
 *
 * <p><b>The section is unconditional; the port is not.</b> A section's schema is
 * a constant, and a deployment with no datasource simply has no document to
 * validate against it — while both halves of the immutability rule are reads of
 * tables that only exist where there is one.
 */
@Configuration
class ConflictResolutionConfiguration {

    /**
     * The {@code master} section, with the two rules its schema cannot state
     * (CR-10.1, CR-15).
     *
     * <p>The facts behind the first of them are two reads of stores this
     * capability does not own, and a deployment without a datasource answers
     * {@link DeclaredMasterFacts#none()}: nothing stored and nothing paired, so
     * no change of a declared side is ever in front of it.
     */
    @Bean
    SectionDescriptor masterSection(ObjectProvider<DeclaredMasterFacts> facts) {
        return MasterSections.master(facts.getIfAvailable(DeclaredMasterFacts::none));
    }

    /**
     * What the save path reads to tell a change of master from a document that
     * simply declares one (CR-10.1).
     *
     * <p>Holds no {@code DSLContext} of its own and takes the caller's per call,
     * like every other reader of a flow's rows: the save path validates inside
     * its own transaction (D11), so a context bound here would be a second
     * connection taken while the first is held.
     */
    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    DeclaredMasterFacts declaredMasterFacts() {
        return new StoredMasterFacts(new FlowConfigRepository(), new EntityPairRepository());
    }

    /**
     * What the applying half asks when both sides have moved (CR-7, CR-8).
     *
     * <p>Two things and no third: which side the flow's document declares
     * master, and where the value that loses is kept. It runs inside the poll
     * tick on the context holding the flow's advisory lock, like every other
     * writer on that path (D34), which is why the repository holds none of its
     * own.
     *
     * <p>Wired only where there is a database, because the journal is a table —
     * and a deployment without one carries the applying half's
     * {@link MasterRule#none()}, under which every divergence is presented
     * exactly as it was before this capability existed.
     *
     * <p>Declared as the class rather than the port, because it answers two: the
     * applying half asks it as a {@link MasterRule}, and the link pass tells it,
     * as a {@code LinkWriteConfirmations}, which link fields it wrote — a
     * master's win on a link is carried by the pass, so that is where its
     * journal row is confirmed (LINK-14, CR-8.2).
     */
    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    MasterTieBreak masterRule() {
        // The same clock every other writer on this path takes — there is no
        // Clock bean in this artifact, and each configuration names
        // Clock.systemUTC() where it builds what needs one.
        return new MasterTieBreak(new DiscardedValueRepository(Clock.systemUTC()));
    }
}
