package org.tasksyncronizer.core.changedetection;

import com.fasterxml.jackson.databind.JsonNode;
import org.jooq.DSLContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tasksyncronizer.core.comments.CommentIntake;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.ConnectorLimitations;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.Page;
import org.tasksyncronizer.core.connector.PageCursor;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
import org.tasksyncronizer.core.changeapplication.ChangeApplication;
import org.tasksyncronizer.core.changeapplication.ConfiguredSelection;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.flowconfig.StoredFlowConfig;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.initialload.InitialLoadBatchHandler;
import org.tasksyncronizer.core.initialload.LinkAttacher;
import org.tasksyncronizer.core.initialload.LoadProgressRepository;
import org.tasksyncronizer.core.initialload.LoadedRecord;
import org.tasksyncronizer.core.initialload.LoadedRecordSink;
import org.tasksyncronizer.core.links.LinkOrigin;
import org.tasksyncronizer.core.operatorconsole.IncidentClosing;
import org.tasksyncronizer.core.operatorconsole.IncidentReview;
import org.tasksyncronizer.core.operatorconsole.IncidentThreshold;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PollMergeCycleBody;
import org.tasksyncronizer.core.selection.FlowSelection;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * One cycle of steady-state change detection: read where each side of each
 * selection got to, ask that side for everything changed since — less the
 * overlap window — hand every record over, and commit how far the data said the
 * cycle actually reached (D4, D37, D40, D41).
 *
 * <p><b>A body, not a mechanism.</b> Everything here writes rows of one flow,
 * which D34 confines to that flow's advisory lock, so this is the body of the
 * {@code POLL_MERGE_TICK} job {@code entity-pair-lifecycle} registers rather
 * than a scheduler, timer or connection of its own. Every write travels the
 * {@link DSLContext} the handler was handed — the connection holding the lock —
 * and this class obtains none.
 *
 * <p><b>What it does with what it finds is one path, and it is not this
 * class's.</b> Every record goes to the {@link LoadedRecordSink} that
 * {@code initial-load} already built ({@code LoadMatcher} over
 * {@code CounterpartCreator}): a record no pair names gets a counterpart by the
 * same reserve-before-create ordering the backfill uses (CD-18, F17), and a
 * record that has one is recognized and left alone. A second creation path here
 * would duplicate the one ordering that makes an interrupted create
 * recoverable, and two copies of it could not be told apart afterwards.
 *
 * <p><b>It does not apply a change to an already-paired record itself</b>
 * (CD-19). That is {@code change-application}'s, and it runs here — in the body
 * of this tick, on this connection, out of this budget (APL-8) — rather than as
 * a job of its own, which would take the flow's advisory lock in order to do
 * nothing in the ordinary case. What the boundary buys is that detecting and
 * applying can be reasoned about, deployed and left out separately: a context
 * given no applier detects and creates exactly as this capability shipped.
 *
 * <p>The watermark advances past a paired record whatever the applier makes of
 * it. Held back at the first one it would stop for ever, since after a backfill
 * nearly everything is paired, and the query window would grow without bound
 * while the staleness alert burned permanently. What that cost, in the period
 * before the applying half existed, is a window of edits that travelled past the
 * cursor and are not detected again; the remedy is an operator's named rewind
 * with a bound and a recorded reason (APL-7), safe by construction because
 * re-delivery is (D4).
 */
public final class PollMergeCycle implements PollMergeCycleBody {

    private static final Logger LOG = LoggerFactory.getLogger(PollMergeCycle.class);

    /**
     * The one scope every flow polls under until {@code multi-scope} makes
     * scopes configurable (F16, D78).
     *
     * <p>{@code initial-load}'s constant rather than a second one of the same
     * value: {@code watermark} and {@code load_progress} are keyed by the same
     * scope name, and two spellings of "default" would key them differently the
     * day either changed.
     */
    public static final String DEFAULT_SCOPE = InitialLoadBatchHandler.DEFAULT_SCOPE;

    private final FlowConfigRepository configs;
    private final Connectors connectors;
    private final WatermarkRepository watermarks;
    private final LoadProgressRepository loads;
    private final EntityPairRepository pairs;
    private final LoadedRecordSink sink;
    /**
     * What a record that already has a pair is handed to (CD-19, APL-8).
     *
     * <p>A port with a no-op default rather than a branch: "this deployment
     * detects and creates but does not apply" is then a bean somebody left out,
     * visible in the wiring, instead of a condition inside the loop.
     */
    private final ChangeApplication application;
    /**
     * The pass that writes the links a pair is owed (LINK-25).
     *
     * <p>The backfill's own pass, run here over the rows the applying half
     * recorded. One implementation and no job of its own: a job would take the
     * flow's advisory lock every tick in order to find nothing in the ordinary
     * case, which is the shape {@code FlowActivation.scheduledKindsFor} exists
     * to refuse.
     */
    private final LinkAttacher attacher;
    /**
     * Where a delivered record tells the comment job it may have comments, and
     * that it is there (CMT-7, CMT-8.6).
     *
     * <p>Here, in the tick that read the record, and not behind the applier:
     * the applier works only a pair it may carry a change to (APL-10), and the
     * replay in front of it does not hand on a record whose batch stopped
     * (RR-7) — while a pair in either position is still owed its comments, and
     * the watermark moves past the record whatever became of it.
     */
    private final CommentIntake comments;
    private final PollBudget budget;
    /**
     * The one entry every record this tick reads reaches, whether the window
     * delivered it or a verdict's debt had it read by address (CD-23, D135).
     */
    private final RecordDelivery delivery;
    /** The step that reads, by address, what a verdict on a pair's incident owed (CD-23, D150). */
    private final OwedRereads rereads;
    private final SkippedPairSweep sweep;
    private final IncidentReview review;
    private final IncidentClosing closing;
    private final IncidentThreshold threshold;
    private final ChangeDetectionMetrics metrics;
    private final Clock clock;

    /**
     * Which (flow, selection, side) combinations have already been warned about.
     * Process-local and unbounded only in the number of sides this node polls,
     * which is bounded by the flows it serves.
     */
    private final Set<String> warnedAboutPageSkips = ConcurrentHashMap.newKeySet();

    /** The same, for a side this flow enumerates in full because it declared no scope. */
    private final Set<String> warnedAboutUndeclaredScopes = ConcurrentHashMap.newKeySet();

    /**
     * How many cycles this process has run per flow, which is what rotates the
     * order its (selection, side) pairs are polled in. Process-local and
     * approximate by design: what it has to do is vary, so that no unit is
     * always last when a cycle runs out of time. A node that restarts begins
     * again at the first unit, which costs nothing — the units it skipped were
     * skipped for want of time, not of a cursor.
     */
    private final ConcurrentHashMap<UUID, AtomicInteger> cycles = new ConcurrentHashMap<>();

    /**
     * Without the incident steps — for a context that deploys no incident store.
     *
     * <p>Explicit no-ops rather than nulls, and named at the call site, so that
     * "this deployment does not review incidents" is a decision somebody wrote
     * down rather than a field nobody set.
     */
    public PollMergeCycle(
            FlowConfigRepository configs,
            Connectors connectors,
            WatermarkRepository watermarks,
            LoadProgressRepository loads,
            EntityPairRepository pairs,
            LoadedRecordSink sink,
            PollBudget budget,
            SkippedPairSweep sweep,
            ChangeDetectionMetrics metrics,
            Clock clock) {
        this(configs, connectors, watermarks, loads, pairs, sink, ChangeApplication.none(),
                LinkAttacher.none(), budget, sweep, IncidentReview.none(), IncidentClosing.none(),
                IncidentThreshold.none(), metrics, clock);
    }

    /** With an applier, and without the incident steps. */
    public PollMergeCycle(
            FlowConfigRepository configs,
            Connectors connectors,
            WatermarkRepository watermarks,
            LoadProgressRepository loads,
            EntityPairRepository pairs,
            LoadedRecordSink sink,
            ChangeApplication application,
            PollBudget budget,
            SkippedPairSweep sweep,
            ChangeDetectionMetrics metrics,
            Clock clock) {
        this(configs, connectors, watermarks, loads, pairs, sink, application, LinkAttacher.none(),
                budget, sweep, IncidentReview.none(), IncidentClosing.none(), IncidentThreshold.none(),
                metrics, clock);
    }

    /** With the incident steps, and without an applier (CD-19 as it shipped). */
    public PollMergeCycle(
            FlowConfigRepository configs,
            Connectors connectors,
            WatermarkRepository watermarks,
            LoadProgressRepository loads,
            EntityPairRepository pairs,
            LoadedRecordSink sink,
            PollBudget budget,
            SkippedPairSweep sweep,
            IncidentReview review,
            IncidentClosing closing,
            IncidentThreshold threshold,
            ChangeDetectionMetrics metrics,
            Clock clock) {
        this(configs, connectors, watermarks, loads, pairs, sink, ChangeApplication.none(),
                LinkAttacher.none(), budget, sweep, review, closing, threshold, metrics, clock);
    }

    /** With the incident steps and an applier, and without the link pass. */
    public PollMergeCycle(
            FlowConfigRepository configs,
            Connectors connectors,
            WatermarkRepository watermarks,
            LoadProgressRepository loads,
            EntityPairRepository pairs,
            LoadedRecordSink sink,
            ChangeApplication application,
            PollBudget budget,
            SkippedPairSweep sweep,
            IncidentReview review,
            IncidentClosing closing,
            IncidentThreshold threshold,
            ChangeDetectionMetrics metrics,
            Clock clock) {
        this(configs, connectors, watermarks, loads, pairs, sink, application, LinkAttacher.none(),
                budget, sweep, review, closing, threshold, metrics, clock);
    }

    /** Everything but the comment intake — for a deployment whose flows carry no comments. */
    public PollMergeCycle(
            FlowConfigRepository configs,
            Connectors connectors,
            WatermarkRepository watermarks,
            LoadProgressRepository loads,
            EntityPairRepository pairs,
            LoadedRecordSink sink,
            ChangeApplication application,
            LinkAttacher attacher,
            PollBudget budget,
            SkippedPairSweep sweep,
            IncidentReview review,
            IncidentClosing closing,
            IncidentThreshold threshold,
            ChangeDetectionMetrics metrics,
            Clock clock) {
        this(configs, connectors, watermarks, loads, pairs, sink, application, attacher,
                CommentIntake.none(), budget, sweep, review, closing, threshold, metrics, clock);
    }

    /** Everything but the step that carries out owed re-reads — debts then wait for a window. */
    public PollMergeCycle(
            FlowConfigRepository configs,
            Connectors connectors,
            WatermarkRepository watermarks,
            LoadProgressRepository loads,
            EntityPairRepository pairs,
            LoadedRecordSink sink,
            ChangeApplication application,
            LinkAttacher attacher,
            CommentIntake comments,
            PollBudget budget,
            SkippedPairSweep sweep,
            IncidentReview review,
            IncidentClosing closing,
            IncidentThreshold threshold,
            ChangeDetectionMetrics metrics,
            Clock clock) {
        this(configs, connectors, watermarks, loads, pairs, sink, application, attacher, comments,
                budget, sweep, review, closing, threshold, OwedRereads.none(), metrics, clock);
    }

    public PollMergeCycle(
            FlowConfigRepository configs,
            Connectors connectors,
            WatermarkRepository watermarks,
            LoadProgressRepository loads,
            EntityPairRepository pairs,
            LoadedRecordSink sink,
            ChangeApplication application,
            LinkAttacher attacher,
            CommentIntake comments,
            PollBudget budget,
            SkippedPairSweep sweep,
            IncidentReview review,
            IncidentClosing closing,
            IncidentThreshold threshold,
            OwedRereads rereads,
            ChangeDetectionMetrics metrics,
            Clock clock) {

        this.rereads = Objects.requireNonNull(rereads, "rereads");
        this.comments = Objects.requireNonNull(comments, "comments");
        this.attacher = Objects.requireNonNull(attacher, "attacher");
        this.application = Objects.requireNonNull(application, "application");
        this.configs = Objects.requireNonNull(configs, "configs");
        this.connectors = Objects.requireNonNull(connectors, "connectors");
        this.watermarks = Objects.requireNonNull(watermarks, "watermarks");
        this.loads = Objects.requireNonNull(loads, "loads");
        this.pairs = Objects.requireNonNull(pairs, "pairs");
        this.sink = Objects.requireNonNull(sink, "sink");
        this.budget = Objects.requireNonNull(budget, "budget");
        this.sweep = Objects.requireNonNull(sweep, "sweep");
        this.review = Objects.requireNonNull(review, "review");
        this.closing = Objects.requireNonNull(closing, "closing");
        this.threshold = Objects.requireNonNull(threshold, "threshold");
        this.metrics = Objects.requireNonNull(metrics, "metrics");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.delivery = new RecordDelivery(sink, application, comments, pairs);
    }

    /**
     * Runs one cycle for {@code flowId}.
     *
     * <p>The document is re-read here, every tick, and not cached across them
     * (D127): an edit reaches a flow as stop → replace → start, and a tick
     * already executing when the flow stops plays out on the document it read at
     * its start. Caching would make the first of those two facts false without
     * anything saying so.
     */
    @Override
    public void run(UUID flowId, DSLContext lockedContext) {
        Optional<StoredFlowConfig> stored = configs.find(lockedContext, flowId);
        if (stored.isEmpty()) {
            // Activation refuses a flow with no document, so reaching here means
            // the document was deleted under a running schedule. Nothing to poll
            // and nothing to repair from inside a job.
            LOG.warn("Flow {} has no stored configuration; its poll cycle has nothing to read", flowId);
            return;
        }
        FlowConfigEnvelope flow = FlowConfigEnvelope.of(stored.get().document());

        Instant deadline = clock.instant().plus(budget.time());
        long startedAt = System.nanoTime();
        CycleTally tally = new CycleTally();

        // Nothing is closed by a cycle that fell over before it could read what
        // was stuck; the threshold below still runs, which is the point of the
        // finally.
        IncidentClosing.Session closingSession = context -> { };
        RuntimeException carried = null;
        try {
            // Before anything is read from a source: a rule edit that has released
            // a pair should release it in the tick that first runs under the new
            // version, not in the one after. The version is the one this tick is
            // running under (D69) — and the document it came with, handed over as
            // one read: a second read of `flow_config` inside the sweep could
            // return a newer document than the version being stamped, since the
            // save path deliberately holds no flow lock.
            //
            // Its own bound, and not a deduction from the record budget: a
            // suppressed pair is not a record, and subtracting one from the other
            // let a backlog of suppressed pairs consume the whole cycle and leave
            // the flow detecting no changes at all.
            sweep.run(
                    flowId, flow, stored.get().version(), budget.skippedPairs(), deadline, lockedContext);

            // Before the poll, because an operator's decision is the freshest
            // information there is about this flow and the poll has to see the
            // corrected state (OPS-18). Each under a bound of its own, never
            // deducted from the record budget: neither a decision nor an incident
            // is a record, and subtracting one from the other is how a flow stops
            // detecting changes altogether.
            review.applyAcceptedDecisions(
                    flowId, stored.get().version(), budget.decisions(), deadline, lockedContext);
            review.reevaluateOutdatedIncidents(
                    flowId, stored.get().version(), budget.incidents(), deadline, lockedContext);

            // Which of this flow's pairs are stuck now that the decisions are in,
            // so that the ones this cycle puts right have their incidents closed
            // at the end (OPS-9). Read once; in a healthy flow it returns nothing
            // and the rest of this costs a single statement that finds no rows.
            //
            // After the review and not before it, and the order is the whole
            // difference between OPS-9 and its opposite. A RETRY_CAUSE moves a
            // pair that has a snapshot from ERROR to SYNCED and stamps
            // state_entered_at with the clock; opened before that, this session
            // would read the stamp as "the pair went through during this job" and
            // close the incident on the strength of the retry alone — telling an
            // operator their fix worked in a cycle where nothing was re-applied at
            // all. Opened after it, the retried pair is exactly as stuck as it
            // was, and what closes it is the pass that carries it through.
            closingSession = closing.open(lockedContext, flowId);

            // The debts as the decisions and the pull have just left them, read
            // once: every record this tick hands on — re-read or delivered by
            // the window — settles its side's debt through this session.
            RecordDelivery.Session session = delivery.open(lockedContext, flowId);

            // After the decisions and the pull, which owe the reads, and after
            // the closing session opened, because a re-read is a pass over the
            // pair and its success has to close the incident in this same tick
            // (OPS-9.4); before the poll, so that a verdict is carried out even
            // on a tick whose poll runs out of time. A budget of its own, never
            // a deduction from the record budget (CD-23).
            tally.reread(rereads.run(flowId, stored.get(), flow, session,
                    budget.rereads(), deadline, lockedContext));

            List<PollUnit> units = unitsToPoll(flowId, flow, lockedContext);
            if (units.isEmpty()) {
                return;
            }
            // An equal share each, and a starting point that moves cycle by cycle.
            // One budget spent in a fixed order was a side that changes faster than
            // the budget starving every other side and selection of the same flow
            // for ever — with no signal, because a side that is never polled writes
            // no watermark row and so registers no staleness gauge either.
            int share = Math.max(1, budget.records() / units.size());
            int start = Math.floorMod(cyclesOf(flowId).getAndIncrement(), units.size());
            for (int step = 0; step < units.size(); step++) {
                if (!clock.instant().isBefore(deadline)) {
                    LOG.warn("Flow {} gave its lock back after {} of {} (selection, side) pairs; the"
                                    + " rest are polled first next cycle, which is what stops a slow"
                                    + " side starving them",
                            flowId, step, units.size());
                    return;
                }
                PollUnit unit = units.get((start + step) % units.size());
                poll(flowId, stored.get(), flow, unit, share, deadline, session, lockedContext, tally);
            }
            // After the poll, because the rows this writes are the ones the
            // poll has just recorded: run first, it would carry last cycle's
            // change and leave this cycle's to the next tick, doubling the lag
            // on every link change for no reason at all (LINK-25.1).
            carryOwedLinks(flowId, flow, deadline, lockedContext, tally);
        } catch (RuntimeException e) {
            // Kept so the bookkeeping below can tell "the cycle finished" from
            // "the cycle is falling over", and refrain from replacing the
            // second with a failure of its own.
            carried = e;
            throw e;
        } finally {
            // First of the two, and inside the finally, so that the cycle says
            // what it did on every exit it has. A cycle that died on a
            // connector's refusal still reports what it had read — which is
            // exactly the cycle somebody is reading the log for — and so does
            // the *opposite* case, which reporting after finish loses: a cycle
            // that carried twelve changes and returned normally, whose
            // `threshold.enforce` then threw on a malformed section or on the
            // stop it exists to perform. With nothing carried, finish rethrows
            // rather than suppressing, and no line below it is reached. The
            // failure itself is the job boundary's line (FlowJobLogging) and is
            // not repeated here.
            report(flowId, tally, startedAt, carried != null);
            // In a finally, because a cycle that gave up on its deadline or died
            // on a connector's refusal still put some pairs right, and their
            // incidents are as closed as any other's — and because the threshold
            // has to run on exactly the failure it exists for. A refusal at the
            // level of the flow is what makes this method throw, so a threshold
            // reached only on the normal returns is a threshold that never fires
            // for the case it was introduced to stop (OPS-11.3). The neighbouring
            // backfill has always done it this way.
            finish(flowId, stored.get().document(), closingSession, lockedContext, carried);
        }
    }

    /**
     * The cycle's own account of itself.
     *
     * <p><b>INFO only for a cycle that changed an external system itself.</b>
     * Steady-state polling is the platform's heartbeat: every active flow ticks
     * on the deployment's poll interval whether or not either system changed,
     * and a line per tick per flow at INFO would be a log in which nothing can
     * be found. Reading is not that line's reason: the overlap window re-delivers
     * records every cycle, so "1 record(s) read" is what a quiet source looks
     * like — measured on a live stand as 240 of 494 INFO lines in one session
     * (#96). Records offered to the applier do not make a cycle eventful either:
     * whether anything was carried is the applier's answer, and it says each
     * carried change at INFO itself.
     *
     * <p>A quiet cycle is still said, at DEBUG, and that is not symmetry for
     * its own sake: "this flow is polling and its sources are quiet" and "this
     * flow stopped polling" are the two readings an operator has to tell apart,
     * and the runbook already points at {@code advanced_at} for the same
     * distinction in the database. This is that distinction in the log.
     */
    private static void report(UUID flowId, CycleTally tally, long startedAt, boolean failed) {
        long millis = Duration.ofNanos(System.nanoTime() - startedAt).toMillis();
        if (!tally.eventful()) {
            LOG.debug("Flow {}: poll cycle {} {} ms — {}", flowId,
                    failed ? "failed after" : "finished in", millis, tally);
            return;
        }
        LOG.info("Flow {}: poll cycle {} {} ms — {}", flowId,
                failed ? "failed after" : "finished in", millis, tally);
    }

    /**
     * What every exit from a cycle owes: closing the incidents of the pairs it
     * put right, and then asking whether this flow has passed what it allows
     * itself (OPS-9, OPS-11).
     *
     * <p>In that order, and last of all. Closing first, because a pair this
     * cycle carried through must not still be counted against the threshold that
     * decides to stop the flow; the threshold last, because a cycle that stopped
     * its flow before committing its own work would abandon the records it had
     * already read.
     */
    private void finish(
            UUID flowId,
            JsonNode document,
            IncidentClosing.Session closingSession,
            DSLContext lockedContext,
            RuntimeException carried) {

        try {
            closingSession.closeWhatWentThrough(lockedContext);
            threshold.enforce(flowId, document, lockedContext);
        } catch (RuntimeException e) {
            if (carried == null) {
                throw e;
            }
            // A throw out of a finally replaces the exception that was
            // travelling, so a malformed threshold section would reach
            // db-scheduler in place of the connector refusal that actually
            // stopped the cycle — and the retry tier, the log and the operator
            // would all be told the wrong thing.
            carried.addSuppressed(e);
            LOG.warn("Flow {} could not finish its incident bookkeeping after a failed cycle;"
                    + " the failure that stopped the cycle is what travels on", flowId, e);
        }
    }

    /**
     * What one cycle did, counted as it goes so the cycle can say so at the end.
     *
     * <p><b>Counted rather than derived, and not a metric.</b> The numbers a
     * poll cycle produces already have a metric each
     * ({@link ChangeDetectionMetrics}), and nothing in this deployment collects
     * them: {@code app/build.gradle} says in as many words that it creates no
     * {@code MeterRegistry}. So until a deployment does, the log is the only
     * channel these numbers have, and a cycle that carried a change across two
     * business systems ought not to be indistinguishable in it from one that
     * found nothing.
     *
     * <p>Not thread-safe and not needing to be: a flow's cycle runs on the one
     * thread holding its advisory lock (D34).
     */
    private static final class CycleTally {

        private int read;
        private int created;
        private int offered;
        private int tombstones;
        private int attached;
        private int reread;

        private void readOne() {
            read++;
        }

        private void created() {
            created++;
        }

        /**
         * A record the sink created nothing for, so the applier is asked about
         * it. Named for what is certain: whether anything was in fact carried
         * is the applier's answer — the record may be already in agreement,
         * suppressed by a rule, deferred, or diverged — and calling this
         * "carried" would be the cycle claiming a result it does not have.
         */
        private void offered() {
            offered++;
        }

        private void tombstone() {
            tombstones++;
        }

        /** Debts a verdict owed that this cycle reached an answer on (CD-23). */
        private void reread(int answered) {
            reread += answered;
        }

        /** Pairs whose owed links this cycle wrote into the receiving system. */
        private void attached(int pairs) {
            attached += pairs;
        }

        /**
         * Whether this cycle is worth a line at INFO: it wrote to an external
         * system itself — a counterpart created, or owed links attached.
         *
         * <p>Not whether it read anything. The overlap window re-delivers
         * records every cycle, so a read is the heartbeat, not news (#96). And
         * links are attached with no record read at all — with both systems
         * quiet and rows of origin {@code APPLICATION} left in
         * {@code link_attachment} by an earlier cycle — which is why the two
         * counters are the ones asked. Nor are owed re-reads (CD-23): each is a
         * record offered to the applier by address, and one that carried
         * something is said at INFO by the applier; the count is still named
         * in the line, at whichever level it is written.
         */
        private boolean eventful() {
            return created > 0 || attached > 0;
        }

        @Override
        public String toString() {
            return read + " record(s) read, " + created + " counterpart(s) created, "
                    + offered + " offered to the applier"
                    + (reread == 0 ? "" : ", " + reread + " owed re-read(s) answered")
                    + (attached == 0 ? "" : ", " + attached + " pair(s) had their owed links attached")
                    + (tombstones == 0 ? "" : ", " + tombstones + " tombstone(s) passed over");
        }
    }

    /**
     * One side of one selection, with everything the cycle resolved for it once.
     *
     * <p>Resolved up front, for every selection, before any of them is polled:
     * the share of the budget each gets is {@code 1/n} of it, and {@code n} is
     * not known until the whole list exists.
     */
    private record PollUnit(
            String selection, SideLabel side, ScopeDescriptor scope,
            boolean scopeDeclared, ChangeDetectionSettings settings) {
    }

    /**
     * Every (selection, side) this flow polls this cycle — the selections that
     * have left their backfill behind, and of each the sides the document does
     * not declare unpolled (CD-20). Read off the envelope's own reader, like
     * every other answer to that question (FC-10).
     */
    private List<PollUnit> unitsToPoll(UUID flowId, FlowConfigEnvelope flow, DSLContext lockedContext) {
        List<PollUnit> units = new ArrayList<>();
        for (String selection : flow.selections()) {
            if (!isInSteadyState(flowId, flow, selection, lockedContext)) {
                continue;
            }
            ChangeDetectionSettings settings = ChangeDetectionSettings.of(flow, selection);
            metrics.propagationTarget(flowId, settings.propagationTarget());

            // Which records each side covers, declared by the flow
            // (`flow-selection`) and resolved for that side — never a constant
            // chosen here. An empty descriptor picked at a call site is how a
            // pass came to read records the flow never selected.
            FlowSelection scopes = FlowSelection.of(flow, selection);
            for (SideLabel side : SideLabel.values()) {
                if (!flow.polled(side)) {
                    // Declared unpolled (FC-10): no unit, so no listing, no share
                    // of the budget — the units left divide it by the same rule
                    // (CD-20.4) — and no staleness gauge, since nothing below
                    // publishes one for a side it did not poll (CD-20.3). The
                    // side's watermark row stays exactly as it is: the same
                    // enumeration, suspended, and the flag coming back resumes
                    // it from the stored bound less Δ rather than from the
                    // beginning of time (CD-20.2). Nothing on this path forgets
                    // it — only a changed scope does, and that comparison is made
                    // by the poll of the unit this skips.
                    continue;
                }
                units.add(new PollUnit(selection, side, scopes.scopeFor(side),
                        scopes.declaresScopeFor(side), settings));
            }
        }
        return units;
    }

    /**
     * Writes the links this flow's pairs are owed (LINK-25), over the rows the
     * applying half recorded and over no others.
     *
     * <p><b>The same gate the backfill's own run has</b> (IL-9, LINK-25.2), and
     * it holds for the same reason: a link declares no target selection (D121),
     * so "exactly one pair carries this identifier" reads as "this identifier
     * names one record" only against the flow's pairs in full. A flow with one
     * selection still loading and another already polled is an ordinary state,
     * and a link resolved against the half of the flow that has been read finds
     * the one pair that happens to carry the id — writing the link to the wrong
     * record, closing the row, and leaving nothing able to tell afterwards.
     *
     * <p>Its own bound, never deducted from the record budget: a pair owed a
     * link is not a record this cycle read, and the subtraction is the same
     * defect that left a tick with nothing to poll with (CD-5, CD-16).
     *
     * <p><b>And shared out between the selections, exactly as the poll's own
     * budget is.</b> {@code PollBudget.links} bounds what a <em>cycle</em>
     * writes; handed whole to each selection it bounds nothing of the sort — a
     * flow with four selections would write up to four times the number, every
     * one of them an external {@code update} and, for a row the applying half
     * recorded, a read back on top, all under the flow's advisory lock (D34)
     * with only the deadline to stop it. The starting selection rotates for the
     * reason the poll's does: cut short by the deadline, a fixed order leaves
     * the same selection last every cycle and its pairs never get their links.
     */
    private void carryOwedLinks(
            UUID flowId, FlowConfigEnvelope flow, Instant deadline, DSLContext lockedContext,
            CycleTally tally) {

        for (String declared : flow.selections()) {
            if (!loads.drainedUnder(lockedContext, flowId, declared, flow.externalSide(), DEFAULT_SCOPE,
                    FlowSelection.of(flow, declared).scopeFor(flow.externalSide()))) {
                LOG.debug("Flow {} holds back the links its pairs are owed: '{}' has not been read"
                        + " through, so an identifier selecting one pair does not yet mean it"
                        + " selects one record", flowId, declared);
                return;
            }
        }
        List<String> selections = List.copyOf(flow.selections());
        int share = Math.max(1, budget.links() / selections.size());
        // Read and not incremented: the poll loop above has already advanced
        // this flow's counter for this cycle, and a second increment here would
        // step the rotation twice per cycle — which, for a flow with an even
        // number of selections, is no rotation at all.
        int start = Math.floorMod(cyclesOf(flowId).get(), selections.size());
        for (int step = 0; step < selections.size(); step++) {
            if (!clock.instant().isBefore(deadline)) {
                return;
            }
            // Counted, and not discarded as it was: attaching writes link
            // fields into the external system, and a cycle that did that while
            // both sides were otherwise quiet read `read == 0` and reported
            // "poll cycle read nothing" — a false statement about a cycle that
            // had just changed an external system, and the exact thing the
            // level asymmetry exists to prevent.
            tally.attached(attacher.attach(flowId,
                    selections.get((start + step) % selections.size()),
                    LinkOrigin.APPLICATION, share, deadline, lockedContext));
        }
    }

    /** How many cycles this process has run for a flow, for the rotation above. */
    private AtomicInteger cyclesOf(UUID flowId) {
        return cycles.computeIfAbsent(flowId, key -> new AtomicInteger());
    }

    /**
     * Polls one side of one selection and commits the high-water mark the data
     * showed.
     *
     * @param records this unit's share of the cycle's record budget
     */
    private void poll(
            UUID flowId,
            StoredFlowConfig stored,
            FlowConfigEnvelope flow,
            PollUnit unit,
            int records,
            Instant deadline,
            RecordDelivery.Session session,
            DSLContext lockedContext,
            CycleTally tally) {

        String selection = unit.selection();
        // Built at most once for this whole unit, and from the document this
        // tick read. Per record it would be one SELECT, one validation of the
        // whole envelope and one compilation of every JSONata expression both
        // sides declare — and, worse, a second read that may return a newer
        // version than the one this tick stamps its decisions with, since the
        // save path holds no flow lock (D127). Lazily, because a unit whose
        // records are all new has nothing to apply and nothing to resolve.
        Supplier<ConfiguredSelection> configured = memoized(
                () -> ConfiguredSelection.of(stored, flow, selection));
        SideLabel side = unit.side();
        ScopeDescriptor scope = unit.scope();

        Connector connector = connectors.forSide(flow, side);
        warnOnceIfPagesCanSkip(flowId, selection, side, flow.connectorOf(side), connector);
        warnOnceIfSideHasNoDeclaredScope(flowId, unit, flow);
        Optional<Watermark> recorded = resumePoint(flowId, selection, side, scope, lockedContext);
        Instant watermark = recorded.map(Watermark::value).orElse(Instant.EPOCH);

        // The window, and the whole reason it is a window. Δ back from what was
        // last observed absorbs the gap between a record being committed in the
        // source and becoming visible to a query — replica lag, search-index
        // lag, transaction-visibility lag — which a bound at the watermark
        // itself would step straight over (D4, D38).
        Instant since = recorded.isEmpty()
                ? Instant.EPOCH : watermark.minus(unit.settings().overlapWindow());

        int handled = 0;
        Instant observed = null;
        Optional<PageCursor> cursor = Optional.empty();
        do {
            // When this page was read: what settles a debt owed before it and
            // not one owed after it (CD-23.8).
            Instant readAt = clock.instant();
            Page<ExternalEntity> page = connector.listChanged(scope, since, cursor);
            for (ExternalEntity entity : page.items()) {
                observed = later(observed, entity.updatedAt());
                handled++;
                tally.readOne();
                if (entity.deleted()) {
                    // A tombstone: the source says this record is gone, and
                    // `listChanged` is where a system that keeps them reports
                    // one. Passing it to the creation path would build a live
                    // counterpart for a deleted record and pair the two
                    // permanently (F13) — the most expensive thing this cycle
                    // could do, and unreachable by any later correction.
                    // Carrying it to the other side is `deletions`' (D14); what
                    // belongs here is not acting on it as if it were a change.
                    // Counted and passed over: the watermark moves past it, or
                    // every later cycle re-reads a record nothing will ever do
                    // anything with.
                    LOG.debug("Flow {} selection {} side {}: {} is reported deleted by its source and"
                                    + " is passed over; transferring a deletion is `deletions`'",
                            flowId, selection, side, entity.id());
                    tally.tombstone();
                    continue;
                }
                reportDetectionLag(
                        flowId, selection, side, entity, watermark, recorded.isPresent(), lockedContext);
                LoadedRecord detected = new LoadedRecord(flowId, selection, side, entity);
                // A record no pair names gets a counterpart; one that has a pair
                // is marked for its comments and handed to the applier, which
                // reads the pair itself (CD-19, APL-8). No budget of its own:
                // applying is work on a record the cycle has already counted, and
                // a record stopped on a divergence costs the same as any other
                // (APL-8.2).
                if (session.deliver(stored, detected, connector, configured, readAt, lockedContext)) {
                    tally.created();
                } else {
                    tally.offered();
                }
            }
            cursor = page.nextCursor();
            // Between pages, never inside one: a page already read is a page
            // already paid for, and abandoning it half-processed would leave the
            // watermark short of records the next cycle must fetch again anyway.
        } while (cursor.isPresent() && handled < records && clock.instant().isBefore(deadline));

        if (observed == null) {
            // Nothing observed, so there is nothing to derive a watermark from.
            // Substituting the clock here is exactly the mistake D37 forbids: it
            // would move the bound past records that had not become visible.
            //
            // But the cycle did run, and that is the whole difference
            // `advanced_at` exists to record: a source that is quiet returns an
            // empty listing every cycle, and a row frozen at the last non-empty
            // one is indistinguishable from a flow that stopped polling. Only
            // the clock column moves; the bound is left exactly where it was.
            watermarks.touch(lockedContext, flowId, selection, side, DEFAULT_SCOPE, clock.instant());
            recorded.ifPresent(seen ->
                    metrics.watermarkObserved(flowId, selection, side, DEFAULT_SCOPE, seen.value()));
            return;
        }
        // Only now, and only because everything above returned normally: a
        // throw anywhere in the loop leaves the stored bound where it was, and
        // the next cycle re-reads the records that did not get through (D41).
        watermarks.advance(lockedContext, flowId, selection, side, DEFAULT_SCOPE,
                scope, observed, clock.instant());
        Instant committed = later(watermark, observed);
        metrics.watermarkObserved(flowId, selection, side, DEFAULT_SCOPE, committed);
        if (recorded.isPresent() && observed.isAfter(watermark)) {
            warnIfBehindTarget(flowId, selection, side, observed, unit.settings().propagationTarget());
        }
    }

    /**
     * A supplier that computes at most once, for a value built per poll unit and
     * wanted only where a record turns out to be paired already.
     *
     * <p>Not thread-safe on purpose and not needing to be: a unit is polled by
     * the one thread holding the flow's advisory lock (D34).
     */
    private static <T> Supplier<T> memoized(Supplier<T> built) {
        return new Supplier<>() {

            private T value;

            @Override
            public T get() {
                if (value == null) {
                    value = built.get();
                }
                return value;
            }
        };
    }

    /**
     * Whether this selection has left its backfill behind (F17).
     *
     * <p>The cycle is <em>steady-state</em> change detection, and a selection
     * whose source side is still being enumerated is not in steady state. Polled
     * anyway, it would re-run that enumeration from the beginning of time — the
     * two passes reading the same records and creating the same counterparts by
     * turns, competing for the one advisory lock the backfill needs to finish
     * (D34). Nothing would be wrong afterwards; it would simply take twice as
     * long and read the source twice.
     *
     * <p>The question is asked of the <b>source</b> side alone, which is the only
     * side a backfill enumerates (IL-18) — the own side is written to, never
     * read, so it has no cursor of its own to have drained. Once the source has
     * drained, both sides are polled: a change made directly in the own system
     * has to be found too, which is what makes this a flow rather than an
     * importer.
     *
     * <p>Only the cursor, and deliberately not {@code InitialLoadCompletion}'s
     * fuller answer. That one is also false while a pair is deferred or a replay
     * is unfinished — states a pair can sit in indefinitely — and gating on it
     * would let one stuck pair keep the whole selection from ever being polled.
     * What matters here is whether the backfill is still sweeping the source.
     */
    private boolean isInSteadyState(
            UUID flowId, FlowConfigEnvelope flow, String selection, DSLContext lockedContext) {

        if (loads.drainedUnder(lockedContext, flowId, selection, flow.externalSide(), DEFAULT_SCOPE,
                FlowSelection.of(flow, selection).scopeFor(flow.externalSide()))) {
            return true;
        }
        LOG.debug("Flow {} selection {} is still being backfilled under its declared scope;"
                + " steady-state polling holds off until its source side has been read through",
                flowId, selection);
        return false;
    }

    /**
     * Where this side resumes from, or empty when it must start over.
     *
     * <p>A stored bound belongs to the enumeration that produced it. Carried
     * into a differently filtered listing it excludes every newly covered record
     * that changed before it — permanently, since nothing downstream re-reads a
     * side — so a side whose declared scope no longer matches is forgotten and
     * read from the beginning instead (CD-2.3). Re-reading is safe: processing
     * is idempotent (D4) and a record whose pair exists is recognized rather
     * than created twice.
     */
    private Optional<Watermark> resumePoint(
            UUID flowId, String selection, SideLabel side, ScopeDescriptor scope, DSLContext lockedContext) {

        Optional<Watermark> recorded = watermarks.find(lockedContext, flowId, selection, side, DEFAULT_SCOPE);
        if (recorded.isEmpty() || recorded.get().wasPolledUnder(scope.fingerprint())) {
            return recorded;
        }
        LOG.info("Flow {} selection {} side {}: the declared scope is not the one this watermark was"
                + " polled under; re-reading that side from the beginning", flowId, selection, side);
        watermarks.forget(lockedContext, flowId, selection, side, DEFAULT_SCOPE);
        return Optional.empty();
    }

    /**
     * Publishes how deep inside the overlap window a genuinely new record
     * arrived (D39) — the one measurement that says whether Δ is wide enough.
     *
     * <p>Three conditions, and each excludes a population that would make the
     * distribution unreadable.
     *
     * <ul>
     *   <li><b>The side has a watermark.</b> A flow's first cycle reads from the
     *       beginning of time, so every record it sees is "years behind" an
     *       absent bound — a number about the age of the data, not about the
     *       source's visibility lag.</li>
     *   <li><b>The record is not newer than the watermark.</b> A record modified
     *       since the last observation is one the ordinary bound would have
     *       caught anyway; it says nothing about the window. Only records
     *       reached <em>because</em> the query started Δ earlier are evidence
     *       about Δ.</li>
     *   <li><b>No pair names it.</b> The overlap window re-delivers records the
     *       engine already processed on every cycle — that is what it is for
     *       (D4) — and counting them would fill the distribution with the same
     *       records over and over, at a lag that only grows as the watermark
     *       moves.</li>
     * </ul>
     *
     * <p>What is left is the population the window exists for: records that
     * would have been missed without it. A distribution piling up against Δ says
     * the real visibility lag has reached the window's edge, so records beyond
     * it are being lost — silently, which is why this is measured rather than
     * waited for.
     *
     * <p>The pair lookup is reached only by a record at or before the watermark,
     * which in steady state is the small minority; the ordinary record is newer
     * and returns on the line above.
     */
    private void reportDetectionLag(
            UUID flowId,
            String selection,
            SideLabel side,
            ExternalEntity entity,
            Instant watermark,
            boolean hasWatermark,
            DSLContext lockedContext) {

        if (!hasWatermark || entity.updatedAt().isAfter(watermark)) {
            return;
        }
        if (pairs.findBySideId(lockedContext, flowId, selection, side, entity.id()).isPresent()) {
            return;
        }
        metrics.detectionLag(flowId, selection, side, Duration.between(entity.updatedAt(), watermark));
    }

    /**
     * Says so when a flow is not meeting the delay it declared it was aiming at
     * (N7, CD-17).
     *
     * <p>The target is a goal observability compares against, never a lever: the
     * lever is the deployment's poll interval, set from the strictest flow these
     * nodes serve. Saying so is what makes a shortfall something an operator
     * learns from the platform rather than from a user.
     *
     * <p><b>Only on a cycle that learned something new</b>, which the caller
     * decides by comparing what it observed against the bound it started from —
     * and never on a side's first cycle, which reads from the beginning of time
     * and whose newest record is therefore about the age of the data rather
     * than about how fast this engine noticed it (the same exclusion
     * {@link #reportDetectionLag} makes, for the same reason).
     * The watermark is derived from the data (D37), so on a source whose newest
     * record was edited a week ago it stands a week behind the clock — for ever,
     * and correctly. Compared against the target unconditionally that is a
     * warning every cycle, 1440 a day per side per selection, from a flow doing
     * exactly what it should; the signal a real shortfall would raise would be
     * indistinguishable from it. A newly observed record, by contrast, was
     * committed in the source and reached this engine, and the gap between those
     * two moments is precisely what N7's target is about.
     */
    private void warnIfBehindTarget(
            UUID flowId, String selection, SideLabel side, Instant observed, Duration target) {

        Duration behind = Duration.between(observed, clock.instant());
        if (behind.compareTo(target) > 0) {
            LOG.warn("Flow {} selection {} side {}: the newest change this cycle found was made {} ago,"
                            + " past the {} this flow declared it was aiming at; the lever is this"
                            + " deployment's poll interval, not the target",
                    flowId, selection, side, behind, target);
        }
    }

    /**
     * Says, once per flow, selection and side, that this side is being
     * enumerated in full because the selection declares no scope for it.
     *
     * <p>The {@code scope} section is optional per side and falls back to "the
     * whole of that side" (D98) — harmless while only the source side of a
     * backfill was ever enumerated (IL-18), and no longer harmless now. Steady
     * state reads the <em>own</em> side too (F17), and every own-side record no
     * {@code entity_pair} row names gets a counterpart created for it in the
     * external system. A document that declared a scope for its external side
     * and left the own side out therefore starts copying the whole of the own
     * system, without a single failure, and pairs are permanent (F13).
     *
     * <p>Said rather than refused, and the line is where the difference lies. A
     * side with no declared scope is a valid document — the section is optional
     * by construction, and a flow whose own system holds nothing but this flow's
     * records genuinely means "all of it". What was missing was any way to find
     * out, before or afterwards, that a flow is enumerating a whole system;
     * refusing the document is `flow-selection`'s to decide, and it would have to
     * decide it for the backfill too.
     */
    private void warnOnceIfSideHasNoDeclaredScope(
            UUID flowId, PollUnit unit, FlowConfigEnvelope flow) {

        if (unit.scopeDeclared()) {
            return;
        }
        if (!warnedAboutUndeclaredScopes.add(flowId + "/" + unit.selection() + "/" + unit.side())) {
            return;
        }
        LOG.warn("Flow {} selection {} side {} declares no scope, so steady-state polling reads that"
                        + " system in full and creates a counterpart for every record of it no pair"
                        + " names{}; declare `scope` for that side if that is not what was meant",
                flowId, unit.selection(), unit.side(),
                unit.side() == flow.ownSide() ? " — and it is this flow's own system" : "");
    }

    /**
     * Says, once per flow and side, that this connector's pages can skip a record
     * at a boundary (CD-10, D119).
     *
     * <p>The flag is <em>read</em> rather than merely declared: a limitation
     * nothing consults is a limitation nobody learns about until they go looking
     * for the connector's README. What the engine must not do is treat the
     * composite cursor as a zero-loss guarantee here — and it does not, because
     * there is nothing it could do about it. The compensation belongs to
     * reconciliation ({@code deletions}), which catches a missed record without
     * depending on stable ordering; the flow using such a connector is the one
     * whose reconciliation has to run more often, and this is where an operator
     * finds out which flow that is.
     *
     * <p>Once per (flow, selection, side) for the life of the process, not once
     * per cycle: at a poll interval of a minute, a per-cycle line would bury the
     * log it is written into.
     */
    private void warnOnceIfPagesCanSkip(
            UUID flowId, String selection, SideLabel side, String connectorName, Connector connector) {

        if (connector.capabilities().supportsIdCursorPagination()) {
            return;
        }
        if (!warnedAboutPageSkips.add(flowId + "/" + selection + "/" + side)) {
            return;
        }
        ConnectorLimitations.describe(connectorName, connector.capabilities()).ifPresent(limitation ->
                LOG.warn("Flow {} selection {} side {} polls a connector whose page boundaries can skip"
                                + " a record; reconciliation has to compensate for this flow. {}",
                        flowId, selection, side, limitation));
    }

    private static Instant later(Instant current, Instant candidate) {
        return current == null || candidate.isAfter(current) ? candidate : current;
    }
}
