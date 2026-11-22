package org.tasksyncronizer.app;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.tasksyncronizer.core.changeapplication.ChangeApplication;
import org.tasksyncronizer.core.comments.CommentIntake;
import org.tasksyncronizer.core.changedetection.ChangeDetectionMetrics;
import org.tasksyncronizer.core.changedetection.ChangeDetectionSections;
import org.tasksyncronizer.core.changedetection.PollBudget;
import org.tasksyncronizer.core.changedetection.PollMergeCycle;
import org.tasksyncronizer.core.changedetection.SkippedPairSweep;
import org.tasksyncronizer.core.changedetection.WatermarkRepository;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SectionDescriptor;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.operatorconsole.IncidentClosing;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;
import org.tasksyncronizer.core.changeapplication.DeletionTransfer;
import org.tasksyncronizer.core.changedetection.OwedRereadStep;
import org.tasksyncronizer.core.operatorconsole.IncidentReview;
import org.tasksyncronizer.core.operatorconsole.IncidentThreshold;
import org.tasksyncronizer.core.initialload.LinkAttacher;
import org.tasksyncronizer.core.initialload.LoadProgressRepository;
import org.tasksyncronizer.core.initialload.LoadedRecordSink;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.pair.PollMergeCycleBody;

import java.time.Clock;
import java.time.Duration;
import java.util.Optional;

/**
 * Wires change-detection into the deployable service: the two sections a flow
 * declares its overlap window and propagation target in, and the body of the
 * {@code POLL_MERGE_TICK} job (D34, D37, D41).
 *
 * <p><b>A body, not a registration.</b> {@code entity-pair-lifecycle} registers
 * the handler for that job kind and orchestration refuses a second one, so this
 * capability contributes a {@link PollMergeCycleBody} bean and the existing
 * registration picks it up through its {@code ObjectProvider}. Nothing about
 * that capability's wiring changes, which is the whole point of the seam being
 * a bean type rather than a call.
 *
 * <p><b>The applier is injected, not constructed.</b> Which records the cycle
 * hands over is this capability's (CD-19); what is done with them is
 * {@code change-application}'s, and a second construction of it here would put
 * the two capabilities' wiring in one place with nothing saying which half is
 * whose.
 *
 * <p><b>No poll interval here.</b> How often the tick runs is
 * {@code tasksyncronizer.activation.poll-merge-interval}, beside the backfill's
 * cadence, because both answer the same question — how often a job takes a
 * flow's advisory lock — and that question belongs to these nodes rather than to
 * an analyst (CD-13). This capability's own section refuses the key by name.
 */
@Configuration
@EnableConfigurationProperties(ActivationProperties.class)
class ChangeDetectionConfiguration {

    /**
     * How much one cycle does before giving the flow's lock back (D34).
     *
     * <p>Sized against the backfill's rather than independently: the two compete
     * for one lock, and a cycle allowed to run far longer than a batch would
     * starve the backfill it shares a flow with. Records rather than pages,
     * because a page's size is the external system's business.
     *
     * <p>The records are shared out between the sides a cycle polls, so this is
     * what a whole flow gets per tick and not what one busy side may take. The
     * D69 sweep's own bound sits beside it rather than inside it: a suppressed
     * pair is not a record, and deducting one from the other let a backlog of
     * suppressed pairs leave a tick with nothing to poll with.
     *
     * <p>The re-reads a verdict owed (CD-23) have their own number, and a
     * smaller one: each is an addressed read under the flow's lock, one
     * decision over a large cause owes every pair of it, and the oldest go
     * first — so a cause of eight hundred pairs drains over forty ticks instead
     * of holding the lock for one long one. Not a deployment property, like the
     * rest of this budget.
     */
    private static final PollBudget CYCLE_BUDGET =
            new PollBudget(500, 500, 500, 500, 500, 20, Duration.ofMinutes(2));

    /**
     * Unconditional, like every other section bean: a section's schema is a
     * constant, and a deployment with no datasource simply has no document to
     * validate against it.
     */
    @Bean
    SectionDescriptor changeDetectionSection() {
        return ChangeDetectionSections.CHANGE_DETECTION;
    }

    @Bean
    SectionDescriptor propagationLagSection() {
        return ChangeDetectionSections.PROPAGATION_LAG;
    }

    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    ChangeDetectionMetrics changeDetectionMetrics(ObjectProvider<MeterRegistry> meters) {
        return Optional.ofNullable(meters.getIfAvailable())
                .map(ChangeDetectionMetrics::micrometer)
                .orElseGet(ChangeDetectionMetrics::none);
    }

    /**
     * The D69 re-evaluation sweep, which reads each suppressed pair's record and
     * hands a fresh decision to the two halves {@code entity-pair-lifecycle}
     * ships — and which nothing there calls, because reading records is this
     * capability's.
     *
     * <p>It reads no configuration of its own: the cycle hands it the document
     * and the version together, out of the one read it already made, so that the
     * rules a pair is judged by and the version it is stamped with cannot come
     * from two different saves.
     */
    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    SkippedPairSweep skippedPairSweep(
            Connectors connectors, PairLifecycle lifecycle, IncidentIntake incidents,
            ObjectProvider<LoadedRecordSink> sink) {
        // The released pair goes to the same door the cycle hands every record
        // to (CD-5, D135): a creation path of the sweep's own would be a second
        // place deciding whether to issue a create.
        return new SkippedPairSweep(connectors, lifecycle, incidents, Clock.systemUTC(),
                sink.getIfAvailable(LoadedRecordSink::ignoring));
    }

    /**
     * The cycle itself, contributed as the tick's body.
     *
     * <p>The sink is {@code initial-load}'s {@code LoadMatcher}, injected rather
     * than rebuilt: a record the cycle finds unpaired is created by exactly the
     * path a backfill would create it by (CD-18), and a second construction here
     * would be a second copy of the reserve-before-create ordering that makes an
     * interrupted create recoverable.
     */
    @Bean
    @ConditionalOnProperty(name = "spring.datasource.url")
    PollMergeCycleBody pollMergeCycle(
            FlowConfigRepository configs,
            Connectors connectors,
            ObjectProvider<LoadedRecordSink> sink,
            ObjectProvider<ChangeApplication> application,
            ObjectProvider<LinkAttacher> attacher,
            ObjectProvider<CommentIntake> comments,
            SkippedPairSweep sweep,
            ChangeDetectionMetrics metrics,
            IncidentReview review,
            IncidentClosing closing,
            IncidentThreshold threshold,
            IncidentIntake incidents,
            ObjectProvider<DeletionTransfer> deletions) {

        return new PollMergeCycle(
                configs,
                connectors,
                new WatermarkRepository(),
                new LoadProgressRepository(),
                new EntityPairRepository(),
                sink.getIfAvailable(LoadedRecordSink::ignoring),
                // The applying half, if this deployment has one. Absent, the
                // cycle detects and creates exactly as this capability shipped
                // (CD-19), which is what makes the two halves separable rather
                // than one of them being a branch in the other.
                application.getIfAvailable(ChangeApplication::none),
                // The pass that writes the links a pair is owed, run here over
                // the rows the applying half recorded (LINK-25). The backfill's
                // own pass and no second one: a link change is owed to a pair in
                // exactly the way a creation's missing links are, and two passes
                // would be two answers to what a pair still has to be given.
                attacher.getIfAvailable(LinkAttacher::none),
                // Where a record this tick delivered says it may have comments,
                // and that it is there (CMT-7, CMT-8.6). Here and not in the
                // applying half: that half works only a pair it may carry a
                // change to, and a pair a divergence holds is still owed its
                // comments — while the watermark moves past the record either way.
                comments.getIfAvailable(CommentIntake::none),
                CYCLE_BUDGET,
                sweep,
                review,
                closing,
                threshold,
                // What a verdict on a pair's incident owed, read by address and
                // handed to the same entry the window's records reach (CD-23,
                // D150). An absent record reaches the applying half as DEL-8's
                // confirming read would, and only on a flow carrying deletions.
                new OwedRereadStep(connectors, new EntityPairRepository(), incidents,
                        deletions.getIfAvailable(DeletionTransfer::none), Clock.systemUTC()),
                metrics,
                Clock.systemUTC());
    }
}
