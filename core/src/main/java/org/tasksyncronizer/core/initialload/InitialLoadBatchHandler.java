package org.tasksyncronizer.core.initialload;

import com.fasterxml.jackson.databind.JsonNode;
import org.jooq.DSLContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.Page;
import org.tasksyncronizer.core.connector.PageCursor;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.links.LinkOrigin;
import org.tasksyncronizer.core.operatorconsole.IncidentClosing;
import org.tasksyncronizer.core.operatorconsole.IncidentThreshold;
import org.tasksyncronizer.core.orchestration.FlowJobHandler;
import org.tasksyncronizer.core.selection.FlowSelection;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiPredicate;

/**
 * One batch of a flow's initial load (D36): pages a side of the flow, does one
 * thing with what it read, and commits how far it got before giving the flow's
 * lock back.
 *
 * <p>Two passes, in order, per selection:
 * <ol>
 *   <li><b>Load</b> the source side, handing each record to the
 *       {@link LoadedRecordSink}. The counterpart side is not read at all: a
 *       source record's counterpart is the one its {@code entity_pair} row
 *       names and nothing else (IL-18, D123), so there is nothing over there to
 *       go looking for.</li>
 *   <li><b>Attach links</b>, once every one of the flow's selections has been
 *       read (D31). Entities are created without their links (D29), and a link
 *       can only be written once the record it names has a counterpart to point
 *       at. The wait is for the flow's whole source and not merely for this
 *       selection's, because a link declares no target selection (D121):
 *       resolving it against a half-loaded flow finds the one pair that happens
 *       to carry the identifier, which may belong to a selection that simply
 *       drained first. A
 *       target that is still missing once everything has been read — a record
 *       outside the flow's selection, or one whose creation is suppressed — is
 *       what the pair then waits on (F11).</li>
 * </ol>
 *
 * <p><b>Bounded on purpose.</b> A batch stops at its budget even when more pages
 * are waiting. The flow's advisory lock is held for a job's whole duration
 * (D34), so a batch that ran a million-record backfill to completion would lock
 * out that flow's poll cycles for as long as it took — exactly the gating §7.7
 * says must not happen. The load resumes on the next tick of the same recurring
 * job, from the cursor this batch committed.
 *
 * <p><b>Nothing here decides when a load starts.</b> Scheduling this job for a
 * flow is flow activation's, and no change owns that yet; the handler ships
 * registered and unscheduled, exactly as {@code POLL_MERGE_TICK} does.
 */
public final class InitialLoadBatchHandler implements FlowJobHandler {

    private static final Logger LOG = LoggerFactory.getLogger(InitialLoadBatchHandler.class);

    /**
     * The one scope every flow loads under until {@code multi-scope} makes
     * scopes configurable (F16, D78). Named rather than empty so the rows this
     * writes today are the rows multi-scope will read tomorrow.
     */
    public static final String DEFAULT_SCOPE = "default";

    private final FlowConfigRepository configs;
    private final Connectors connectors;
    private final LoadProgressRepository progress;
    private final LoadedRecordSink sink;
    private final InitialLoadBatchBudget budget;
    private final Clock clock;
    private final ReplayResumer resumer;
    private final LinkAttacher attacher;
    private final IncidentClosing closing;
    private final IncidentThreshold threshold;
    private final PermittedCreations permitted;

    public InitialLoadBatchHandler(
            FlowConfigRepository configs,
            Connectors connectors,
            LoadProgressRepository progress,
            LoadedRecordSink sink,
            InitialLoadBatchBudget budget,
            Clock clock) {
        this(configs, connectors, progress, sink, budget, clock, ReplayResumer.none());
    }

    public InitialLoadBatchHandler(
            FlowConfigRepository configs,
            Connectors connectors,
            LoadProgressRepository progress,
            LoadedRecordSink sink,
            InitialLoadBatchBudget budget,
            Clock clock,
            ReplayResumer resumer) {
        this(configs, connectors, progress, sink, budget, clock, resumer, LinkAttacher.none());
    }

    /**
     * The full form. <b>No incident channel:</b> with matching gone this handler
     * raises nothing of its own. What a load reports — an unconfirmed creation,
     * a blocked replay, a link it could not resolve — is raised by the sink, the
     * creator, the resumer or the attachment phase, each holding its own. A
     * parameter accepted here and read by nothing would read to the next caller
     * as a channel that carries something.
     *
     * @param attacher the phase that gives created entities their links once
     *                 the records they name have counterparts (D29, D31)
     */
    public InitialLoadBatchHandler(
            FlowConfigRepository configs,
            Connectors connectors,
            LoadProgressRepository progress,
            LoadedRecordSink sink,
            InitialLoadBatchBudget budget,
            Clock clock,
            ReplayResumer resumer,
            LinkAttacher attacher) {
        this(configs, connectors, progress, sink, budget, clock, resumer, attacher,
                IncidentClosing.none());
    }

    /**
     * With incident closing, which a deployed store makes possible.
     *
     * <p>The backfill has to close incidents as much as the poll cycle does, and
     * one case makes that unavoidable rather than tidy: a pair whose creation
     * was never confirmed ({@code CREATE_UNCONFIRMED}) is re-created by the
     * <em>load</em>, so an incident closed only by the poll would never close at
     * all (OPS-9).
     */
    public InitialLoadBatchHandler(
            FlowConfigRepository configs,
            Connectors connectors,
            LoadProgressRepository progress,
            LoadedRecordSink sink,
            InitialLoadBatchBudget budget,
            Clock clock,
            ReplayResumer resumer,
            LinkAttacher attacher,
            IncidentClosing closing) {
        this(configs, connectors, progress, sink, budget, clock, resumer, attacher, closing,
                IncidentThreshold.none());
    }

    /**
     * With the incident threshold, which every job that raises incidents has to
     * evaluate rather than leaving to the poll tick (OPS-11): the explosion — a
     * refusal repeating on every record — happens <em>here</em>, and this job
     * holds the flow's lock for whole batches, so the poll would not get it for
     * a long time.
     */
    public InitialLoadBatchHandler(
            FlowConfigRepository configs,
            Connectors connectors,
            LoadProgressRepository progress,
            LoadedRecordSink sink,
            InitialLoadBatchBudget budget,
            Clock clock,
            ReplayResumer resumer,
            LinkAttacher attacher,
            IncidentClosing closing,
            IncidentThreshold threshold) {
        this(configs, connectors, progress, sink, budget, clock, resumer, attacher, closing, threshold,
                PermittedCreations.none());
    }

    /**
     * With the pass that creates the counterparts of pairs carrying the permit
     * to create (IL-21). Without it such a pair is created by nothing once its
     * record lies behind the watermark: the cursor is drained, and the poll
     * tick reads only its overlap window.
     */
    public InitialLoadBatchHandler(
            FlowConfigRepository configs,
            Connectors connectors,
            LoadProgressRepository progress,
            LoadedRecordSink sink,
            InitialLoadBatchBudget budget,
            Clock clock,
            ReplayResumer resumer,
            LinkAttacher attacher,
            IncidentClosing closing,
            IncidentThreshold threshold,
            PermittedCreations permitted) {
        this.permitted = Objects.requireNonNull(permitted, "permitted");
        this.threshold = Objects.requireNonNull(threshold, "threshold");
        this.closing = Objects.requireNonNull(closing, "closing");
        this.attacher = Objects.requireNonNull(attacher, "attacher");
        this.resumer = Objects.requireNonNull(resumer, "resumer");
        this.configs = Objects.requireNonNull(configs, "configs");
        this.connectors = Objects.requireNonNull(connectors, "connectors");
        this.progress = Objects.requireNonNull(progress, "progress");
        this.sink = Objects.requireNonNull(sink, "sink");
        this.budget = Objects.requireNonNull(budget, "budget");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public void run(UUID flowId, DSLContext lockedContext) {
        Optional<JsonNode> document = configs.find(lockedContext, flowId).map(stored -> stored.document());
        if (document.isEmpty()) {
            LOG.debug("Flow {} has no configuration yet; nothing to load", flowId);
            return;
        }

        FlowConfigEnvelope flow = FlowConfigEnvelope.of(document.get());
        SideLabel source = flow.externalSide();

        Instant deadline = clock.instant().plus(budget.time());
        long startedAt = System.nanoTime();
        // Which of this flow's pairs were stuck when the batch began, read once.
        // In a healthy flow this returns nothing and closing costs no second
        // statement (OPS-9).
        IncidentClosing.Session closingSession = closing.open(lockedContext, flowId);
        // Spent by the loop below and read by the `finally` that reports it,
        // which a local `int` cannot be: an assignment from a call that threw
        // never happens, so the report would read the budget the batch began
        // with and call a batch that created four hundred counterparts a batch
        // that did nothing.
        BatchTally left = new BatchTally(budget.records());
        try {
            loadEverySelection(flowId, flow, source, left, deadline, lockedContext);
        } finally {
            // In a finally, because a batch that gave up on its budget, its
            // deadline or an exception still put some pairs right, and their
            // incidents are as closed as any other's.
            closingSession.closeWhatWentThrough(lockedContext);
            // Before the threshold and inside the finally, so that the batch
            // says what it did on every exit. The batch somebody reads the log
            // for is the one that fell over half way through — it has just
            // written records into an external system and would otherwise
            // report nothing at all — and `threshold.enforce` can itself throw,
            // both on a malformed section and on the stop it exists to perform
            // (OPS-11), which would carry a successful batch's report away with
            // it.
            reportBatch(flowId, budget.records(), left, startedAt);
            // Last of all, after this batch's own work is committed: a batch
            // that stopped its flow half way would abandon the records it had
            // already read (OPS-11).
            threshold.enforce(flowId, document.get(), lockedContext);
        }
    }

    /**
     * The budget as the loop has spent it so far, and what the source pass
     * read and created with it, readable from the {@code finally} that reports
     * it.
     *
     * <p>A local {@code int} answers this only on the paths that return: the
     * assignment of a thrown call never happens, so the reporting line would
     * read the budget the batch began with and call a batch that created four
     * hundred counterparts a batch that did nothing. Which is the one batch
     * whose report is read.
     */
    private static final class BatchTally {

        private int value;
        /** Records the source pass read in this batch — new ones, not replayed revisions. */
        private int read;
        /** Counterparts the source pass created in this batch. */
        private int created;

        private BatchTally(int value) {
            this.value = value;
        }

        private int value() {
            return value;
        }

        private void spend(int records) {
            value -= records;
        }

        private void read(int records, int counterparts) {
            read += records;
            created += counterparts;
        }
    }

    /**
     * What the batch did, in the units an operator is watching (D89).
     *
     * <p>Replaces a {@code TRACE} that said only how much budget was left — a
     * number that answers nothing on its own and was below the level anyone
     * runs at anyway. A backfill is the longest-running thing this platform
     * does, an operator watches it for hours, and until this it reported its
     * progress through a metric that no deployment of this artifact collects,
     * because nothing here creates a {@code MeterRegistry}.
     *
     * <p><b>INFO only when the batch did something</b>, and the distinction is
     * the whole point: a flow whose selections are all drained ticks on the
     * same schedule for ever, and at INFO it would write a line per tick per
     * flow saying nothing had happened. A batch that read records is an event;
     * one that read none is a heartbeat, and heartbeats belong at DEBUG.
     *
     * <p><b>The number is the budget the batch spent, and is deliberately not
     * called "records read".</b> Three different kinds of work are deducted
     * from one budget — resuming a replay walks a record's revisions, the link
     * phase attaches rows, and only {@code load} reads new records from the
     * source — so a batch that replayed a hundred and twenty revisions and
     * attached eighty rows without reading a single new record has spent two
     * hundred. Named "read", that number goes to the one operator who is
     * dividing it by elapsed time to guess when the backfill ends, and it does
     * not mean what they are about to do with it; what does is
     * {@code load_progress}, which the cursor in the database keeps. Said as
     * "of" the budget for the neighbouring reason: a batch that spent all of
     * it stopped on the budget and the next tick continues.
     *
     * <p><b>Beside it, what the source pass did</b>: records read and
     * counterparts created. This line is the phase's statistics, and it is
     * where a created counterpart is counted at INFO — each one is said
     * individually at DEBUG only, because a large migration creates hundreds
     * of thousands and a line each would bury everything else (#96).
     * Counterparts the pass over permitted pairs creates say so in a line of
     * their own ({@code PermittedCreationPass}) and are not in this number.
     */
    private static void reportBatch(UUID flowId, int budgeted, BatchTally left, long startedAt) {
        int remaining = left.value();
        int spent = budgeted - Math.max(remaining, 0);
        long millis = Duration.ofNanos(System.nanoTime() - startedAt).toMillis();
        if (spent <= 0) {
            LOG.debug("Flow {} did nothing in this batch ({} ms); every selection it declares is"
                    + " either drained or waiting", flowId, millis);
            return;
        }
        LOG.info("Flow {} spent {} of its {}-record batch budget in {} ms (records read, revisions"
                        + " replayed and link rows attached together) — {} record(s) read from the"
                        + " source, {} counterpart(s) created{}",
                flowId, spent, budgeted, millis, left.read, left.created,
                remaining <= 0 ? "; the budget is spent and the next tick continues" : "");
    }

    private void loadEverySelection(
            UUID flowId,
            FlowConfigEnvelope flow,
            SideLabel source,
            BatchTally left,
            Instant deadline,
            DSLContext lockedContext) {

        for (String selection : flow.selections()) {
            int remaining = left.value();
            if (remaining <= 0 || !clock.instant().isBefore(deadline)) {
                return;
            }
            // Before anything is read: an entity left mid-history holds a
            // state that never existed for long in the source, and the record
            // that says so is one matching will never look at again — its pair
            // exists (D86).
            left.spend(resumer.resume(flowId, selection, source, remaining, deadline, lockedContext));
            remaining = left.value();
            if (remaining <= 0) {
                return;
            }
            // Before anything is read, for a reason of its own: these records
            // are behind the cursor, so no page will bring them back, and each
            // of them is owed a creation nothing else will issue (IL-21).
            left.spend(permitted.create(flowId, selection, remaining, deadline, lockedContext));
            remaining = left.value();
            if (remaining <= 0) {
                return;
            }

            // Which records the source pass covers, declared by the flow
            // (`flow-selection`) and resolved for that side. Never a constant
            // chosen here: an empty descriptor handed to every pass reads
            // records the flow never selected, and — against a system holding
            // more than one kind of record — reads all of them once per
            // selection declared.
            FlowSelection scopes = FlowSelection.of(flow, selection);
            forgetPassesTheScopeNoLongerDescribes(flowId, selection, scopes, source, lockedContext);

            if (progress.drained(lockedContext, flowId, selection, source, DEFAULT_SCOPE)) {
                left.spend(attachIfEverySelectionIsRead(
                        flowId, flow, selection, source, remaining, deadline, lockedContext));
                continue;
            }
            left.spend(load(flowId, selection, source, scopes.scopeFor(source),
                    connectors.forSide(flow, source), lockedContext, remaining, deadline, left));
            remaining = left.value();

            // `remaining` can be negative here and nowhere else: page() reads
            // whole pages and only checks the budget between them, so the load
            // above may have overshot it. Handed on as a limit it becomes
            // `LIMIT -n`, which Postgres refuses — aborting the whole job under
            // the flow's lock over an arithmetic detail.
            if (remaining > 0 && progress.drained(lockedContext, flowId, selection, source, DEFAULT_SCOPE)) {
                left.spend(attachIfEverySelectionIsRead(
                        flowId, flow, selection, source, remaining, deadline, lockedContext));
            }
        }
    }

    /**
     * Attaches this selection's links, but only once <em>every</em>
     * selection of the flow has been read.
     *
     * <p>The gate is what makes resolution mean what it says. A link declares
     * no target selection (D121): the target is found by the side it was read
     * from and its identifier alone, and finding exactly one pair is read as
     * "the identifier names one record". That reading holds only against the
     * flow's pairs <em>in full</em>. Attached at the draining of the first
     * selection, a link naming a record of a selection not read yet finds the
     * one pair that happens to carry the id — a record of the selection just
     * loaded — and is written to it: no wait, no incident, and the row closed
     * for good.
     * Nothing afterwards can tell the difference, which is the silent corruption
     * D-U3 exists to prevent.
     *
     * <p>The cost is that a flow's first links are written later than they used
     * to be — at the end of its whole source, not at the end of one selection's
     * pass. A flow declaring one selection, which is the common one, is
     * unaffected: its only selection draining is every selection draining.
     *
     * @return how much of the batch's record budget the phase spent — zero when
     *         the gate is shut, since it does no work then
     */
    private int attachIfEverySelectionIsRead(
            UUID flowId,
            FlowConfigEnvelope flow,
            String selection,
            SideLabel source,
            int remaining,
            Instant deadline,
            DSLContext lockedContext) {

        for (String declared : flow.selections()) {
            if (!progress.drained(lockedContext, flowId, declared, source, DEFAULT_SCOPE)) {
                LOG.debug("Flow {} holds back the links of '{}': '{}' has not been read yet, so an"
                        + " identifier selecting one pair does not yet mean it selects one record",
                        flowId, selection, declared);
                return 0;
            }
        }
        return attacher.attach(flowId, selection, LinkOrigin.LOAD, remaining, deadline, lockedContext);
    }

    /**
     * Starts a side over when the flow no longer selects what its cursor was
     * minted under.
     *
     * <p>Before a flow could declare a selection the scope was a constant, so a
     * persisted cursor was always replayed under the scope that produced it.
     * Now it is editable, and the two meet on the one path a configuration edit
     * has: edit, restart, resume (F12/D81 are not delivered, so a restart is
     * the only way an edit reaches a running flow). A cursor replayed under a
     * different selection is not merely stale — it is an offset into a listing
     * that no longer exists, or a keyset anchor past every newly covered record
     * — and nothing downstream would ever notice: the pass reports the side
     * drained, and the steady-state discovery that would find the gap (F17)
     * does not exist yet.
     *
     * <p>What is <em>not</em> undone is the pairs already created. A record
     * loaded under the old selection keeps its pair, exactly as removing a scope
     * leaves the pairs matched through it governed by their own state; this
     * decides what is read next, not what has already been synchronized.
     */
    private void forgetPassesTheScopeNoLongerDescribes(
            UUID flowId,
            String selection,
            FlowSelection scopes,
            SideLabel source,
            DSLContext lockedContext) {

        String declared = scopes.scopeFor(source).fingerprint();
        boolean changed = progress.find(lockedContext, flowId, selection, source, DEFAULT_SCOPE)
                .filter(recorded -> !recorded.scopeDescriptor().equals(declared))
                .isPresent();
        if (!changed) {
            return;
        }
        LOG.info("Flow {} selection {} side {}: the declared scope is not the one this "
                        + "pass's cursor was minted under; re-enumerating that side from the start",
                flowId, selection, source);
        progress.forget(lockedContext, flowId, selection, source, DEFAULT_SCOPE);
    }

    /** Reads the source side and hands each record to the sink. */
    private int load(
            UUID flowId,
            String selection,
            SideLabel side,
            ScopeDescriptor scope,
            Connector connector,
            DSLContext lockedContext,
            int records,
            Instant deadline,
            BatchTally tally) {

        return page(flowId, selection, side, scope, connector, lockedContext, records, deadline, tally,
                (entity, context) ->
                        sink.accept(new LoadedRecord(flowId, selection, side, entity), context));
    }

    /**
     * Pages one side of one selection until the budget runs out or the source
     * drains, committing after every page. Committing per page rather than per
     * batch is what bounds the cost of an interruption to the page in flight.
     *
     * <p>The deadline is checked <em>between</em> pages, never inside one: a
     * page already fetched from the external system is a call already paid for,
     * and dropping its records would mean fetching them again next batch.
     *
     * @param scope what this side's pass covers, as the flow declared it
     *              (`flow-selection`). Handed to the connector unread: only the
     *              system it addresses can say what it means (D98).
     * @return how many records this pass consumed of the budget
     */
    private int page(
            UUID flowId,
            String selection,
            SideLabel side,
            ScopeDescriptor scope,
            Connector connector,
            DSLContext lockedContext,
            int records,
            Instant deadline,
            BatchTally tally,
            BiPredicate<ExternalEntity, DSLContext> each) {

        Optional<PageCursor> cursor = progress
                .find(lockedContext, flowId, selection, side, DEFAULT_SCOPE)
                .flatMap(LoadProgress::cursor);

        int read = 0;
        do {
            Page<ExternalEntity> page = connector.listChanged(scope, Instant.EPOCH, cursor);
            int readOnThisPage = 0;
            int writtenOnThisPage = 0;
            for (ExternalEntity entity : page.items()) {
                if (each.test(entity, lockedContext)) {
                    writtenOnThisPage++;
                }
                read++;
                readOnThisPage++;
            }
            cursor = page.nextCursor();
            // Per page, in the same statement that moves the cursor: the numbers
            // an operator watches a long backfill by have to survive a node
            // handoff and a restart, and a counter kept in the process does not
            // (N11, OPS-14.2).
            progress.commit(lockedContext, flowId, selection, side, DEFAULT_SCOPE, scope, cursor,
                    readOnThisPage, writtenOnThisPage);
            // After the commit: the batch's report counts what the database
            // holds, so a page that died before its commit is not in it.
            tally.read(readOnThisPage, writtenOnThisPage);
        } while (cursor.isPresent() && read < records && clock.instant().isBefore(deadline));

        return read;
    }


}
