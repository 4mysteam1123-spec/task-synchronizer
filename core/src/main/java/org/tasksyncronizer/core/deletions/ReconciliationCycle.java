package org.tasksyncronizer.core.deletions;

import org.jooq.DSLContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tasksyncronizer.core.changeapplication.ChangeApplication;
import org.tasksyncronizer.core.changeapplication.ConfiguredSelection;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.Page;
import org.tasksyncronizer.core.connector.PageCursor;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
import org.tasksyncronizer.core.connector.TransientConnectorException;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.flowconfig.StoredFlowConfig;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.initialload.LoadProgressRepository;
import org.tasksyncronizer.core.initialload.LoadedRecord;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.IncidentClosing;
import org.tasksyncronizer.core.operatorconsole.IncidentDetail;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
import org.tasksyncronizer.core.orchestration.FlowJobHandler;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.pair.PairState;
import org.tasksyncronizer.core.selection.FlowSelection;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * One tick of the reconciliation pass: the only mechanism by which this platform
 * learns that a record was physically deleted (D22, DEL-12).
 *
 * <p><b>Identities, not content.</b> §6.4 puts three obligations on
 * reconciliation — physical deletions, edits that do not move {@code updated_at},
 * and records back-dated into the past — and only the first is built here. A
 * content pass would mean one {@code get} per pair per reconciliation, which is
 * the read volume of a full reload, and the other two have no customer: neither
 * system this repository connects behaves that way. A pass that pretended to
 * close three obligations would be worse than one that closes a single one and
 * says so.
 *
 * <p><b>Nothing is concluded until a whole enumeration is in.</b> A pass cut
 * short by its budget would otherwise call every pair it had not yet reached
 * deleted — the whole selection at once — so the identifiers accumulate across
 * as many ticks as it takes, in the pass's own store, and the diff runs only
 * once the side has been read through (DEL-12.1). And even then the enumeration
 * only <em>finds</em> a candidate: the flow creates records on both sides for as
 * long as the pass is running (F17), so a page read early does not contain a
 * record created late. What <em>concludes</em> anything is an addressed read of
 * that one identifier (DEL-12.2).
 *
 * <p><b>The confirming read has three outcomes and the third is a refusal.</b>
 * It concludes nothing, leaves the candidate to the next pass, and never
 * escapes this handler: candidates are confirmed one after another, and a
 * refusal let out would end the reconciliation of the whole selection over one
 * record — and over a record that is permanently unreadable, would end every
 * subsequent one too. That is deliberately unlike the write paths, where a
 * transient refusal goes to the retry tiers because work is owed; here nothing
 * is written, nothing is owed, and the candidate comes back with the pass's own
 * daily rhythm.
 *
 * <p><b>It is a job kind because it writes {@code entity_pair} rows</b> (D34),
 * and the cleanup of expired tombstones is a <em>step</em> of it rather than a
 * kind of its own: a kind whose handler does nothing in the ordinary case still
 * takes the flow's lock every tick to find that out.
 */
public final class ReconciliationCycle implements FlowJobHandler {

    private static final Logger LOG = LoggerFactory.getLogger(ReconciliationCycle.class);

    /** The one scope every flow is reconciled under, shared with every other cursor. */
    public static final String DEFAULT_SCOPE = ReconciledDeletions.DEFAULT_SCOPE;

    /**
     * The two resting states an operator holds a pair in, and the two an applier
     * refuses to write through ({@code CarriedPair}).
     *
     * <p>Named here rather than asked of {@code CarriedPair.mayBeCarriedTo}: the
     * question is not "may a change be carried to this pair" but "is the way out
     * of this state an operator's". The two answers differ on the other three
     * states {@code CarriedPair} also refuses — {@code PENDING} is DEL-14's and
     * is answered below, {@code SKIPPED} has no counterpart to make a tombstone
     * of (DEL-3.4), and {@code DELETED} is already one.
     */
    private static final Set<PairState> PARKED =
            EnumSet.of(PairState.ERROR, PairState.NEEDS_ATTENTION);

    private final FlowConfigRepository configs;
    private final Connectors connectors;
    private final ReconciliationPassRepository passes;
    private final LoadProgressRepository loads;
    private final EntityPairRepository pairs;
    private final PairLifecycle lifecycle;
    private final ChangeApplication application;
    private final IncidentIntake incidents;
    private final IncidentClosing closing;
    private final ReconciliationSettings settings;
    private final Clock clock;

    /**
     * How many ticks this process has run per flow, which is what rotates the
     * order its (selection, side) pairs are reconciled in — the same reason the
     * poll cycle rotates, and the same defect if it did not: a tick cut short by
     * its deadline would leave the same unit last every time, and that unit
     * would never be reconciled at all (CD-16).
     */
    private final ConcurrentHashMap<UUID, AtomicInteger> ticks = new ConcurrentHashMap<>();

    public ReconciliationCycle(
            FlowConfigRepository configs,
            Connectors connectors,
            ReconciliationPassRepository passes,
            LoadProgressRepository loads,
            EntityPairRepository pairs,
            PairLifecycle lifecycle,
            ChangeApplication application,
            IncidentIntake incidents,
            ReconciliationSettings settings,
            Clock clock) {

        this(configs, connectors, passes, loads, pairs, lifecycle, application, incidents,
                IncidentClosing.none(), settings, clock);
    }

    public ReconciliationCycle(
            FlowConfigRepository configs,
            Connectors connectors,
            ReconciliationPassRepository passes,
            LoadProgressRepository loads,
            EntityPairRepository pairs,
            PairLifecycle lifecycle,
            ChangeApplication application,
            IncidentIntake incidents,
            IncidentClosing closing,
            ReconciliationSettings settings,
            Clock clock) {

        this.configs = Objects.requireNonNull(configs, "configs");
        this.connectors = Objects.requireNonNull(connectors, "connectors");
        this.passes = Objects.requireNonNull(passes, "passes");
        this.loads = Objects.requireNonNull(loads, "loads");
        this.pairs = Objects.requireNonNull(pairs, "pairs");
        this.lifecycle = Objects.requireNonNull(lifecycle, "lifecycle");
        this.application = Objects.requireNonNull(application, "application");
        this.incidents = Objects.requireNonNull(incidents, "incidents");
        this.closing = Objects.requireNonNull(closing, "closing");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Runs one tick for {@code flowId}.
     *
     * <p>The document is re-read here, every tick, and not cached across them
     * (D127) — and the declaration is re-read with it: a flow whose document
     * stopped declaring the transfer between its activation and this tick
     * reconciles nothing, rather than carrying on because the schedule row
     * outlived the declaration.
     *
     * <p><b>It closes the incidents of the pairs it put right, like every other
     * job that moves a pair</b> (OPS-9). {@code DELETED} is a state a pair went
     * through ({@code PairIncidentClosing}), and this is the only job that ever
     * puts one there — so without the session a {@code DELETE_CONTESTED} an
     * operator has since settled by hand stays open for the life of the
     * tombstone and is then removed by the cascade behind {@code
     * deleteTombstone}, having never been closed by anything. In a {@code
     * finally}, and suppressing its own failure when one is already travelling,
     * for the reason the poll cycle's bookkeeping is: a refusal at the level of
     * the flow is exactly what makes a tick throw.
     */
    @Override
    public void run(UUID flowId, DSLContext lockedContext) {
        Optional<StoredFlowConfig> stored = configs.find(lockedContext, flowId);
        if (stored.isEmpty()) {
            LOG.warn("Flow {} has no stored configuration; its reconciliation pass has nothing to"
                    + " read", flowId);
            return;
        }
        FlowConfigEnvelope flow = FlowConfigEnvelope.of(stored.get().document());
        if (!DeletionsSettings.of(flow).transferDeletions()) {
            LOG.info("Flow {} no longer declares the transfer of deletions; its reconciliation pass"
                    + " does nothing and should be unscheduled by the next activation", flowId);
            return;
        }

        Instant deadline = clock.instant().plus(settings.time());
        IncidentClosing.Session closingSession = context -> { };
        RuntimeException carried = null;
        try {
            closingSession = closing.open(lockedContext, flowId);
            List<Unit> units = unitsToReconcile(flowId, flow, lockedContext);
            if (units.isEmpty()) {
                return;
            }
            int share = Math.max(1, settings.reads() / units.size());
            int start = Math.floorMod(ticksOf(flowId).getAndIncrement(), units.size());
            for (int step = 0; step < units.size(); step++) {
                if (!clock.instant().isBefore(deadline)) {
                    LOG.info("Flow {} gave its lock back after {} of {} (selection, side) pairs; the"
                            + " rest are reconciled first next tick", flowId, step, units.size());
                    return;
                }
                reconcile(stored.get(), flow, units.get((start + step) % units.size()),
                        share, deadline, lockedContext);
            }
            closeRoundIfEveryUnitIsThrough(flowId, units, deadline, lockedContext);
        } catch (RuntimeException e) {
            carried = e;
            throw e;
        } finally {
            finish(flowId, closingSession, lockedContext, carried);
        }
    }

    /**
     * The bookkeeping every exit of a tick owes, and which never replaces the
     * failure that is travelling (OPS-9).
     *
     * <p>A throw out of a {@code finally} takes the place of the exception it
     * was leaving with, so a failure here would reach db-scheduler instead of
     * the connector's refusal that stopped the tick — and the retry tier, the
     * log and the operator would all be told the wrong thing.
     */
    private void finish(
            UUID flowId,
            IncidentClosing.Session closingSession,
            DSLContext lockedContext,
            RuntimeException carried) {

        try {
            closingSession.closeWhatWentThrough(lockedContext);
        } catch (RuntimeException e) {
            if (carried == null) {
                throw e;
            }
            carried.addSuppressed(e);
            LOG.warn("Flow {} could not finish its incident bookkeeping after a failed"
                    + " reconciliation tick; the failure that stopped it is what travels on",
                    flowId, e);
        }
    }

    /** One side of one selection, with what the tick resolved for it once. */
    private record Unit(UUID flowId, String selection, SideLabel side, ScopeDescriptor scope) {
    }

    /**
     * Every (selection, side) this flow reconciles — both sides of every
     * selection that has left its backfill behind.
     *
     * <p><b>Both sides unconditionally</b> (DEL-12.5), a side declared
     * {@code polled: false} included (FC-10). A side the poll does not read is a
     * side whose deletions would otherwise leave pairs pointing at nothing, and
     * every later tick writing to an identifier that is gone. The flag closes
     * the direction <em>out</em> of that side, so a deletion found there is not
     * carried (DEL-11.4) — which the applying half decides with the platform's
     * one predicate — but it is still found and recorded here, and carried on
     * the first pass after the flag comes back. No branch on the flag is
     * written in this method, and none may be.
     *
     * <p><b>The gate is the backfill's cursor and deliberately not its
     * completion</b> — the same signal {@code change-detection} opens polling on
     * (DEL-12.4). Completion is also false while a pair is deferred or a replay
     * is unfinished, states a pair can sit in indefinitely, so gating on it
     * would let one stuck pair keep a selection from ever being reconciled.
     */
    private List<Unit> unitsToReconcile(
            UUID flowId, FlowConfigEnvelope flow, DSLContext lockedContext) {

        List<Unit> units = new ArrayList<>();
        for (String selection : flow.selections()) {
            if (!loads.drainedUnder(lockedContext, flowId, selection, flow.externalSide(), DEFAULT_SCOPE,
                    FlowSelection.of(flow, selection).scopeFor(flow.externalSide()))) {
                LOG.debug("Flow {} selection {} is still being backfilled; its reconciliation holds"
                        + " off until the source side has been read through", flowId, selection);
                continue;
            }
            FlowSelection scopes = FlowSelection.of(flow, selection);
            for (SideLabel side : SideLabel.values()) {
                units.add(new Unit(flowId, selection, side, scopes.scopeFor(side)));
            }
        }
        return units;
    }

    /** Reconciles one (selection, side): enumerate, then diff what was enumerated. */
    private void reconcile(
            StoredFlowConfig stored,
            FlowConfigEnvelope flow,
            Unit unit,
            int share,
            Instant deadline,
            DSLContext lockedContext) {

        ReconciliationPass pass = passFor(unit, lockedContext);
        if (pass.finished()) {
            // Its enumeration is kept until every unit of this flow has diffed,
            // because cleaning up a tombstone has to see that *neither* side
            // serves the record (DEL-2.3).
            return;
        }
        int spent = 0;
        if (!pass.enumerationComplete()) {
            Enumerated enumerated = enumerate(flow, unit, pass, share, deadline, lockedContext);
            pass = enumerated.pass();
            // What the enumeration actually read, not a flat write-off of the
            // whole share: the budget bounds the enumeration and the addressed
            // reads that confirm candidates alike, and a unit that finishes its
            // enumeration on the same tick it diffs on would otherwise spend up
            // to twice what the deployment allowed it.
            spent = enumerated.read();
            if (!pass.enumerationComplete()) {
                // DEL-12.1: nothing is concluded from a part of a side.
                return;
            }
        }
        diff(stored, flow, unit, pass, Math.max(1, share - spent), deadline, lockedContext);
    }

    /** A tick's worth of enumeration: where the pass stands, and what it cost. */
    private record Enumerated(ReconciliationPass pass, int read) {
    }

    /**
     * The pass this unit is on, starting one where there is none and forgetting
     * one that was enumerated under a scope the flow no longer declares.
     *
     * <p>Forgotten whole rather than re-filtered: a stored enumeration belongs
     * to the filtering that produced it, and carried into another one it is a
     * listing of records that were never in it (DEL-12.3).
     */
    private ReconciliationPass passFor(Unit unit, DSLContext lockedContext) {
        Optional<ReconciliationPass> stored = passes.find(
                lockedContext, unit.flowId(), unit.selection(), unit.side(), DEFAULT_SCOPE);
        if (stored.isPresent() && !stored.get().wasEnumeratedUnder(unit.scope().fingerprint())) {
            LOG.info("Flow {} selection {} side {}: the declared scope is not the one this pass was"
                            + " enumerated under; what it collected is forgotten and the enumeration"
                            + " starts again", unit.flowId(), unit.selection(), unit.side());
            passes.forget(lockedContext, stored.get().id());
            stored = Optional.empty();
        }
        return stored.orElseGet(() -> passes.begin(lockedContext, unit.flowId(), unit.selection(),
                unit.side(), DEFAULT_SCOPE, unit.scope(), clock.instant()));
    }

    /** Reads as much of this side's identifiers as the budget and the deadline allow. */
    private Enumerated enumerate(
            FlowConfigEnvelope flow,
            Unit unit,
            ReconciliationPass pass,
            int share,
            Instant deadline,
            DSLContext lockedContext) {

        Connector connector = connectors.forSide(flow, unit.side());
        Optional<PageCursor> cursor = pass.nextCursor();
        int read = 0;
        do {
            Page<String> page = connector.listIds(unit.scope(), cursor);
            passes.recordEnumerated(lockedContext, pass.id(), page.items());
            read += page.items().size();
            cursor = page.nextCursor();
        } while (cursor.isPresent() && read < share && clock.instant().isBefore(deadline));

        boolean complete = cursor.isEmpty();
        if (complete) {
            // Deliberately without the count: it is a COUNT(*) over as many rows
            // as the side has records, on the connection holding the flow's
            // advisory lock, and as an argument it would be computed whether or
            // not debug is on. The same number is printed once per reconciled
            // unit by `diff`, at INFO.
            LOG.debug("Flow {} selection {} side {}: enumeration complete",
                    unit.flowId(), unit.selection(), unit.side());
        }
        return new Enumerated(passes.advance(lockedContext, pass.id(), cursor, complete), read);
    }

    /**
     * Confirms, one at a time, the pairs whose identifier the completed
     * enumeration did not return.
     *
     * <p>An identifier that turns out to be <em>served</em> after all is recorded
     * as such, so it stops being a candidate — that is the ordinary outcome of
     * the race the pass runs against the flow's own creations (DEL-12.2). An
     * identifier the read concluded anything about is recorded too, or a pair
     * whose deletion is contested or not carried would be re-read on every tick
     * of this pass, for ever.
     */
    private void diff(
            StoredFlowConfig stored,
            FlowConfigEnvelope flow,
            Unit unit,
            ReconciliationPass pass,
            int budget,
            Instant deadline,
            DSLContext lockedContext) {

        List<ReconciliationCandidate> candidates = passes.candidates(lockedContext, pass, budget);
        Connector connector = connectors.forSide(flow, unit.side());
        Tally tally = new Tally();
        for (ReconciliationCandidate candidate : candidates) {
            if (!clock.instant().isBefore(deadline)) {
                return;
            }
            confirm(stored, flow, unit, pass, connector, candidate, lockedContext, tally);
        }
        tally.report(unit, candidates.size());
        if (candidates.size() == budget) {
            // The budget, not the end of the candidates: there may be more, so
            // this reconciliation has not got through and does not say it has.
            return;
        }
        if (!resurrectReturnedTombstones(
                stored, unit, pass, connector, budget - candidates.size(), deadline, lockedContext)) {
            // The same reason as above, for the tombstones: the ones past the
            // cursor are owed a read before this reconciliation has got through.
            return;
        }
        passes.markDiffDone(lockedContext, pass.id());
        passes.recordReconciled(lockedContext, unit.flowId(), unit.selection(), unit.side(),
                DEFAULT_SCOPE, clock.instant());
        LOG.info("Flow {} selection {} side {} reconciled through: {} identifiers enumerated",
                unit.flowId(), unit.selection(), unit.side(),
                passes.enumeratedCount(lockedContext, pass.id()));
    }

    /**
     * One addressed read, and the three things it can say (DEL-12.2, DEL-12.6).
     *
     * <p>The refusal is the one that had to be designed rather than inherited,
     * and it exists for two measured cases: a work item whose team project was
     * deleted refuses the read instead of answering empty (TFS-21), and a
     * refusal by credentials arrives under the same status (CONN-21). Folded
     * into "came back empty", either would delete a whole selection over one
     * revoked right; folded into "came back with the record", either would be a
     * quiet "all is well".
     */
    private void confirm(
            StoredFlowConfig stored,
            FlowConfigEnvelope flow,
            Unit unit,
            ReconciliationPass pass,
            Connector connector,
            ReconciliationCandidate candidate,
            DSLContext lockedContext,
            Tally tally) {

        Optional<ExternalEntity> served;
        try {
            served = connector.get(candidate.externalId());
        } catch (TransientConnectorException e) {
            // Nothing is written and nothing is owed, so the candidate simply
            // comes back with the next pass. Let out of this handler it would
            // end the reconciliation of the whole selection over one record.
            LOG.warn("Flow {} selection {} side {}: {} could not be read this pass; it is left"
                            + " unresolved and is a candidate again next time",
                    unit.flowId(), unit.selection(), unit.side(), candidate.externalId(), e);
            tally.unresolved++;
            return;
        } catch (ConnectorException e) {
            // A refusal the connector classified as permanent: the pair cannot
            // be reconciled at all until somebody acts, so it is filed against
            // the pair under the cause the connector named rather than left to
            // a log nobody reads.
            LOG.warn("Flow {} selection {} side {}: {} is permanently unreadable; the pair is filed"
                            + " and the pass goes on with the other candidates",
                    unit.flowId(), unit.selection(), unit.side(), candidate.externalId(), e);
            incidents.raise(lockedContext, RaisedIncident.onPair(
                    unit.flowId(), unit.selection(), candidate.pairId(), unit.side(),
                    candidate.externalId(), null,
                    // `of` and not `forDeclaredCode`: the latter exists for a
                    // code an operator wrote in a document (OPS-5), and it says
                    // so in the message it builds — "the mapping declared code
                    // 'X', which the platform's vocabulary of causes does not
                    // carry". There is no operator's text here, and an exception
                    // class name is not a declared code, so that sentence would
                    // send an operator looking for a bad `onUnmapped.code` in a
                    // mapping section that has none.
                    IncidentDetail.of(IncidentClassifier.PERMISSION_DENIED, Map.of(
                            "errorType", e.getClass().getSimpleName(),
                            "message", "reconciliation cannot confirm whether this record"
                                    + " still exists, so nothing about its deletion is"
                                    + " concluded (DEL-12.6)"))));
            passes.recordAccountedFor(lockedContext, pass.id(), candidate.externalId(), false);
            tally.unresolved++;
            return;
        }

        if (served.filter(entity -> !entity.deleted()).isPresent()) {
            // The ordinary outcome of the race against the flow's own creations:
            // the record was made after the page that would have carried it was
            // read (F17). Recorded as served, so the pass stops asking and the
            // tombstone sweep can see the side still has it.
            passes.recordAccountedFor(lockedContext, pass.id(), candidate.externalId(), true);
            tally.aliveAfterAll++;
            return;
        }
        passes.recordAccountedFor(lockedContext, pass.id(), candidate.externalId(), false);
        tally.confirmedDeleted++;
        concludeDeleted(stored, flow, unit, candidate, lockedContext);
    }

    /**
     * Hands the applying half every tombstone whose record this side's
     * completed enumeration served again, read by address (RST-3, DEL-2.3).
     *
     * <p><b>Once per pass and side</b>, at the end of the diff: the pass is
     * finished after it, so a tombstone whose restore is off is found again —
     * and its incident's counter moved — once per reconciliation, never once per
     * tick of it. What becomes of the pair is decided where the poll tick's
     * delivery of the same record is decided (D135); this only finds it. The
     * tombstone is not cleaned up meanwhile: the sweep keeps one a side still
     * serves.
     *
     * <p><b>Walked by a cursor, across as many ticks as the budget takes.</b>
     * A tombstone that stays one is taken out of the next query by nothing but
     * the pass's cursor, so each handled one moves it; and the diff is done only
     * when a query comes back short of the budget — before that, the tombstones
     * behind the cursor have not been read, and the next tick goes on from it.
     *
     * <p>A read that refuses or comes back empty concludes nothing here; the
     * enumeration and the read raced, and the next pass asks again.
     *
     * @return whether every served tombstone of this pass has been handled
     */
    private boolean resurrectReturnedTombstones(
            StoredFlowConfig stored, Unit unit, ReconciliationPass pass, Connector connector,
            int budget, Instant deadline, DSLContext lockedContext) {

        List<ReconciliationCandidate> returned = passes.servedTombstones(lockedContext, pass, budget);
        for (ReconciliationCandidate tombstone : returned) {
            if (!clock.instant().isBefore(deadline)) {
                return false;
            }
            resurrect(stored, unit, connector, tombstone, lockedContext);
            passes.recordTombstoneHandled(lockedContext, pass.id(), tombstone.pairId());
        }
        return returned.size() < budget;
    }

    /** One served tombstone: read by address, and handed on if its record is really there. */
    private void resurrect(
            StoredFlowConfig stored, Unit unit, Connector connector, ReconciliationCandidate returned,
            DSLContext lockedContext) {

        Optional<ExternalEntity> served;
        try {
            served = connector.get(returned.externalId());
        } catch (TransientConnectorException e) {
            LOG.warn("Flow {} selection {} side {}: tombstone {} is enumerated again and its record"
                            + " could not be read this pass",
                    unit.flowId(), unit.selection(), unit.side(), returned.pairId(), e);
            return;
        } catch (ConnectorException e) {
            LOG.warn("Flow {} selection {} side {}: tombstone {} is enumerated again and its record"
                            + " refused the read; nothing is concluded",
                    unit.flowId(), unit.selection(), unit.side(), returned.pairId(), e);
            return;
        }
        if (served.isEmpty() || served.get().deleted()) {
            return;
        }
        application.apply(
                new LoadedRecord(unit.flowId(), unit.selection(), unit.side(), served.get()),
                ConfiguredSelection.of(stored, unit.selection()),
                lockedContext);
    }

    /**
     * What one diff found, told apart by outcome (task 1.11).
     *
     * <p>Three numbers rather than one, because "a candidate" and "a deletion"
     * are the two an operator must never read as the same thing: the first is
     * the enumeration racing the flow's own creations, and on a busy selection
     * there are always some. A ratio that climbs is the signal — either the
     * reconciliation interval has grown past what the creation rate makes sense
     * at, or something is refusing reads.
     */
    private static final class Tally {

        private int confirmedDeleted;
        private int aliveAfterAll;
        private int unresolved;

        void report(Unit unit, int candidates) {
            if (candidates == 0) {
                return;
            }
            LOG.info("Flow {} selection {} side {}: {} candidates, of which {} confirmed deleted,"
                            + " {} served after all, {} left unresolved for the next pass",
                    unit.flowId(), unit.selection(), unit.side(),
                    candidates, confirmedDeleted, aliveAfterAll, unresolved);
        }
    }

    /**
     * What a confirmed deletion does to the pair.
     *
     * <p><b>A pair in {@code PENDING} is not a tombstone</b> (DEL-14): it may
     * never have had a second side at all, and a tombstone means the record is
     * gone from both. Nor can it simply be released — the counterpart may have
     * been created, and a released pair is a record in an external system that
     * nothing will ever name again (F13). So it is presented under the cause
     * whose investigation is exactly this one: go and see whether the external
     * system holds a record the platform does not name.
     *
     * <p><b>A pair an operator already holds is settled here and not there.</b>
     * {@code ERROR} and {@code NEEDS_ATTENTION} are states {@link
     * org.tasksyncronizer.core.changeapplication.CarriedPair} does not let an
     * applier write through — deliberately, because writing around a parked pair
     * answers a question that is open — so handed on they would be dropped with
     * a {@code LOG.debug} and nothing else. That is not a deletion deferred, it
     * is a deletion lost: {@code ERROR -> DELETED} and {@code NEEDS_ATTENTION ->
     * DELETED} are the very edges DEL-3 added, and nothing would ever traverse
     * them. It would also break the one remedy {@code DELETE_CONTESTED} offers
     * an operator — settle it by hand, and the next pass finds both sides gone —
     * since the pair {@code contestDeletion} parked is exactly a parked pair.
     *
     * <p>What such a pair gets is the tombstone case and nothing else: one
     * addressed read of the counterpart, and {@code markDeleted} only if it is
     * gone too (DEL-3, PAIR-16). A surviving counterpart is left exactly where
     * it is — carrying a deletion past a dispute nobody has settled is what
     * DEL-7 forbids, and the pair is already presented.
     *
     * <p>Everything else goes to the applying half, which owns the comparison
     * that decides whether the deletion travels (APL-3.3, DEL-7). It is handed
     * the record as a tombstone — an identifier, and the statement that the
     * system no longer serves it — which is the same shape a connector that
     * keeps tombstones would have returned from {@code listChanged}.
     */
    private void concludeDeleted(
            StoredFlowConfig stored, FlowConfigEnvelope flow, Unit unit,
            ReconciliationCandidate candidate, DSLContext lockedContext) {

        Optional<EntityPair> pair = pairs.find(lockedContext, candidate.pairId());
        if (pair.isEmpty()) {
            return;
        }
        if (PARKED.contains(pair.get().state())) {
            tombstoneIfTheCounterpartIsGoneToo(flow, unit, pair.get(), lockedContext);
            return;
        }
        if (pair.get().state() == PairState.PENDING) {
            LOG.warn("Flow {} selection {}: the record pair {} was reserved for is gone, and the"
                            + " counterpart may have been created; presented rather than released"
                            + " (DEL-14)", unit.flowId(), unit.selection(), candidate.pairId());
            lockedContext.transaction(configuration -> {
                DSLContext inOne = org.jooq.impl.DSL.using(configuration);
                lifecycle.transition(inOne, candidate.pairId(), PairState.ERROR);
                incidents.raise(inOne, RaisedIncident.onPair(
                        unit.flowId(), unit.selection(), candidate.pairId(), unit.side(),
                        candidate.externalId(), null,
                        IncidentDetail.of(IncidentClassifier.CREATE_UNCONFIRMED, Map.of(
                                "message", "the source record this pair was reserved for no longer"
                                        + " exists; go and see whether a counterpart was created"
                                        + " in the other system that nothing here names (DEL-14)"))));
            });
            return;
        }
        application.apply(
                new LoadedRecord(unit.flowId(), unit.selection(), unit.side(),
                        ExternalEntity.tombstone(candidate.externalId(), clock.instant())),
                ConfiguredSelection.of(stored, unit.selection()),
                lockedContext);
    }

    /**
     * The tombstone half of a confirmed deletion, for a pair no applier may
     * write through (DEL-3, PAIR-16).
     *
     * <p>One addressed read, and the same three outcomes as every other
     * confirming read this platform makes: gone is a tombstone, served is a
     * dispute nobody has settled, and a refusal concludes nothing and leaves the
     * pair for the next pass (DEL-8.5, DEL-12.6). The counterpart identifier may
     * be missing — a pair that never gained one — and there is nothing to
     * confirm then either.
     *
     * <p>That read is a second one for this candidate, over the budget's one per
     * candidate, and it is left unmetered: it happens only for a candidate that
     * is both confirmed deleted and held by an operator, which is rare enough
     * that metering it would cost more in machinery than it saves in reads.
     */
    private void tombstoneIfTheCounterpartIsGoneToo(
            FlowConfigEnvelope flow, Unit unit, EntityPair pair, DSLContext lockedContext) {

        SideLabel other = unit.side().other();
        String counterpartId = pair.identity().idOn(other);
        if (counterpartId == null) {
            LOG.info("Flow {} selection {}: pair {} is {} and names no record on side {}, so there"
                            + " is nothing to confirm a tombstone against",
                    unit.flowId(), unit.selection(), pair.id(), pair.state(), other);
            return;
        }
        Optional<ExternalEntity> served;
        try {
            served = connectors.forSide(flow, other).get(counterpartId);
        } catch (RuntimeException refused) {
            LOG.warn("Flow {} selection {}: pair {} is {} and its record on side {} could not be"
                            + " read, so nothing is concluded; it is a candidate again next pass",
                    unit.flowId(), unit.selection(), pair.id(), pair.state(), other, refused);
            return;
        }
        if (served.filter(entity -> !entity.deleted()).isPresent()) {
            LOG.info("Flow {} selection {}: pair {} is {} and side {} still serves its record, so"
                            + " the deletion is not carried and the pair is left where an operator"
                            + " put it (DEL-7)",
                    unit.flowId(), unit.selection(), pair.id(), pair.state(), other);
            return;
        }
        LOG.info("Flow {} selection {}: pair {} was {} and neither side serves the record any more;"
                        + " it becomes a tombstone (PAIR-16, DEL-3)",
                unit.flowId(), unit.selection(), pair.id(), pair.state());
        lifecycle.markDeleted(lockedContext, pair.id());
    }

    /**
     * When every unit of this flow has reconciled through: clean up the
     * tombstones whose retention has run out, and release what the passes
     * accumulated (DEL-2.2, DEL-12).
     *
     * <p><b>Both at the end of the round rather than at the end of each
     * unit.</b> A tombstone is only cleaned up when <em>neither</em> side serves
     * the record (DEL-2.3), and that question can only be answered while both
     * sides' enumerations are still in hand — released at the end of its own
     * unit, one side's enumeration would be gone by the time the other's
     * finished.
     */
    private void closeRoundIfEveryUnitIsThrough(
            UUID flowId, List<Unit> units, Instant deadline, DSLContext lockedContext) {

        List<ReconciliationPass> current = forgetPassesOfUnitsTheFlowNoLongerHas(
                flowId, units, passes.passesOf(lockedContext, flowId), lockedContext);
        if (current.size() < units.size() || !current.stream().allMatch(ReconciliationPass::finished)) {
            return;
        }
        sweepTombstones(flowId, deadline, lockedContext);
        current.forEach(pass -> passes.forget(lockedContext, pass.id()));
        LOG.info("Flow {} finished a reconciliation round over {} (selection, side) pairs; what they"
                + " enumerated is released, and the next round enumerates afresh", flowId, units.size());
    }

    /**
     * Drops the rows left by a (selection, side) this flow no longer reconciles,
     * so that one of them cannot hold the round open for ever.
     *
     * <p><b>A round closes on "every unit is through", and the rows are what
     * answers it.</b> A selection removed from the document (D127: stop →
     * replace → start) while its pass stood mid-enumeration leaves a row nothing
     * ever touches again — {@link #reconcile} is called for the units the
     * document declares and {@link ReconciliationPassRepository#forget} only
     * from here — so {@code allMatch(finished)} is false for the life of the
     * deployment. Two things stop with it, and neither says so: the tombstone
     * sweep never runs again, which is the only caller of {@code
     * deleteTombstone}; and every round's enumeration accumulates in {@code
     * reconciliation_enumerated_id} instead of being released.
     *
     * <p>Forgotten rather than skipped in the count, for the reason
     * {@link #passFor} forgets a pass enumerated under another scope: what such
     * a row holds is a listing of a side this flow does not reconcile, and there
     * is no later moment at which it becomes useful again.
     */
    private List<ReconciliationPass> forgetPassesOfUnitsTheFlowNoLongerHas(
            UUID flowId, List<Unit> units, List<ReconciliationPass> current, DSLContext lockedContext) {

        List<ReconciliationPass> kept = new ArrayList<>();
        for (ReconciliationPass pass : current) {
            boolean declared = units.stream().anyMatch(unit ->
                    unit.selection().equals(pass.selection()) && unit.side() == pass.side());
            if (declared) {
                kept.add(pass);
                continue;
            }
            LOG.info("Flow {} selection {} side {}: this flow no longer reconciles that pair, so"
                            + " what its pass collected is released; kept, it would hold every"
                            + " later round open and the tombstone sweep with it",
                    flowId, pass.selection(), pass.side());
            passes.forget(lockedContext, pass.id());
        }
        return kept;
    }

    /**
     * Cleans up the tombstones whose retention has run out and which neither
     * side is still serving (D23, DEL-2.2, DEL-2.3).
     *
     * <p>The check costs nothing, because the enumeration is already in hand —
     * which is why DEL-2.3 asks for it rather than for a read. What it is
     * guarding against is the one thing a cleaned-up tombstone loses: while the
     * row stands, a record that comes back is recognized as a restoration
     * (PAIR-18); once it is gone, the ordinary creation path makes a second
     * counterpart for it, silently (F17, F13).
     */
    private void sweepTombstones(UUID flowId, Instant deadline, DSLContext lockedContext) {
        Instant cutoff = clock.instant().minus(settings.tombstoneRetention());
        for (EntityPair tombstone
                : pairs.expiredTombstones(lockedContext, flowId, cutoff, settings.reads())) {
            if (!clock.instant().isBefore(deadline)) {
                return;
            }
            if (stillServed(flowId, tombstone, lockedContext)) {
                LOG.info("Flow {}: tombstone {} has outlived its retention and is kept — a side is"
                                + " still serving the record, so it may be a restoration (DEL-2.3)",
                        flowId, tombstone.id());
                continue;
            }
            pairs.deleteTombstone(lockedContext, tombstone.id());
        }
    }

    private boolean stillServed(UUID flowId, EntityPair tombstone, DSLContext lockedContext) {
        for (SideLabel side : SideLabel.values()) {
            if (passes.stillServed(lockedContext, flowId, tombstone.identity().selection(), side,
                    tombstone.identity().idOn(side))) {
                return true;
            }
        }
        return false;
    }

    private AtomicInteger ticksOf(UUID flowId) {
        return ticks.computeIfAbsent(flowId, key -> new AtomicInteger());
    }
}
