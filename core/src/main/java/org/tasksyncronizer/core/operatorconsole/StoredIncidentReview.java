package org.tasksyncronizer.core.operatorconsole;

import org.jooq.DSLContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tasksyncronizer.core.changedetection.WatermarkRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.RevisionReplayProgressRepository;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.pair.PairState;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * {@link IncidentReview} over the stored incidents and decisions.
 *
 * <p><b>Each item inside its own failure boundary.</b> An exception escaping a
 * step that runs first cancels the whole remainder of the tick — the poll and
 * the resumption of deferred pairs with it — and repeats on every tick, leaving
 * one stack trace behind. A failure on one decision costs one decision, and a
 * failure on one incident costs one incident.
 */
public final class StoredIncidentReview implements IncidentReview {

    private static final Logger LOG = LoggerFactory.getLogger(StoredIncidentReview.class);

    private final SyncIncidentRepository incidents;
    private final ResolutionRepository resolutions;
    private final PairLifecycle lifecycle;
    private final EntityPairRepository pairs;
    private final RevisionReplayProgressRepository replayProgress;
    /**
     * The cursors the one flow-level form moves (APL-7).
     *
     * <p>Reached directly, as {@code replayProgress} beside it is: applying a
     * decision means writing the store the form is <em>about</em>, and a port
     * per form would be a layer whose only content is the name of the class
     * behind it. What keeps this honest is the same thing that keeps that one
     * honest — every write here travels the {@link DSLContext} the tick was
     * handed, which is the connection holding the flow's advisory lock (D34).
     */
    private final WatermarkRepository watermarks;
    private final OperatorJournal journal;
    private final Clock clock;

    /** Without the flow-level forms, for a context that deploys no journal. */
    public StoredIncidentReview(
            SyncIncidentRepository incidents,
            ResolutionRepository resolutions,
            PairLifecycle lifecycle,
            EntityPairRepository pairs,
            RevisionReplayProgressRepository replayProgress,
            Clock clock) {
        this(incidents, resolutions, lifecycle, pairs, replayProgress,
                new WatermarkRepository(), OperatorJournal.none(), clock);
    }

    public StoredIncidentReview(
            SyncIncidentRepository incidents,
            ResolutionRepository resolutions,
            PairLifecycle lifecycle,
            EntityPairRepository pairs,
            RevisionReplayProgressRepository replayProgress,
            WatermarkRepository watermarks,
            OperatorJournal journal,
            Clock clock) {

        this.incidents = Objects.requireNonNull(incidents, "incidents");
        this.resolutions = Objects.requireNonNull(resolutions, "resolutions");
        this.lifecycle = Objects.requireNonNull(lifecycle, "lifecycle");
        this.pairs = Objects.requireNonNull(pairs, "pairs");
        this.replayProgress = Objects.requireNonNull(replayProgress, "replayProgress");
        this.watermarks = Objects.requireNonNull(watermarks, "watermarks");
        this.journal = Objects.requireNonNull(journal, "journal");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Applies the decisions an operator has accepted for this flow, oldest
     * first (OPS-8).
     *
     * <p>Applying does not close the incident: a decision that did not work must
     * leave the row open and its count moving (OPS-9). What it does is put the
     * pair back to work and mark the decision consumed, so that a decision is
     * acted on once rather than retried on the operator's behalf every tick.
     *
     * @return how many decisions this tick took off the queue, whatever their
     *         outcome
     */
    @Override
    public int applyAcceptedDecisions(
            UUID flowId, long runningVersion, int budget, Instant deadline, DSLContext lockedContext) {

        int spent = 0;
        // Bounded in the query: a stopped flow goes on accepting decisions
        // (OPS-8.2) and the runbook offers a manual insert, so the backlog the
        // first tick after a start meets is the ordinary case.
        for (Resolution resolution : resolutions.pending(lockedContext, flowId, budget)) {
            if (spent >= budget || !clock.instant().isBefore(deadline)) {
                return spent;
            }
            try {
                spent += apply(resolution, runningVersion, budget - spent, lockedContext);
            } catch (RuntimeException e) {
                // Reported and stepped over. The alternative — letting it out —
                // cancels the poll and the resumption of deferred pairs behind
                // it, every tick, for one decision nobody can see.
                //
                // Marked consumed all the same. A decision left pending after a
                // failure is re-applied on every tick for ever, which is the
                // platform retrying on the operator's behalf without their
                // having asked twice — and the incident staying open is what
                // tells them it did not work (OPS-9).
                LOG.warn("Decision {} of flow {} could not be applied; the tick carries on with the"
                        + " rest", resolution.id(), flowId, e);
                resolutions.markApplied(lockedContext, resolution.id(), clock.instant());
                spent++;
            }
        }
        return spent;
    }

    /**
     * Offers again every open incident this flow raised under some other
     * configuration version — the pull half of D69 (OPS-10).
     *
     * <p>A comparison, not a notification. The save path holds no flow lock,
     * runs on whichever node took the request (N11), and a lost signal is
     * undetectable — the incidents would simply stay open for ever with nobody
     * to ask. The suppressed-pair sweep settled this for pairs; this is the same
     * mechanic for incidents.
     *
     * <p>What the pull cannot cover is everything the platform does not observe:
     * a right granted in the external system, corrected data, a filled-in
     * directory. Those need the explicit decision, which is why both exist.
     *
     * @return how many incidents this tick reached a verdict on
     */
    @Override
    public int reevaluateOutdatedIncidents(
            UUID flowId, long runningVersion, int budget, Instant deadline, DSLContext lockedContext) {

        int reviewed = 0;
        for (SyncIncident incident :
                incidents.openRaisedUnderAnotherVersion(lockedContext, flowId, runningVersion, budget)) {

            if (!clock.instant().isBefore(deadline)) {
                return reviewed;
            }
            try {
                // The same verdict an operator's decision reaches, so that a
                // flow-level incident an edit has in fact fixed — a nativeField
                // corrected after a FIELD_MISSING, above all — is closed by the
                // edit rather than only by someone pressing a button. Without
                // it the pull can do nothing at all for a flow-level incident,
                // since there is no pair to put back to work.
                act(incident, runningVersion, lockedContext);
            } catch (RuntimeException e) {
                // Unstamped on purpose: no verdict was reached, the edit is
                // still owed to this incident, and the next tick has to offer it
                // again (OPS-10.3).
                LOG.warn("Incident {} of flow {} could not be re-evaluated; it is offered again next"
                        + " tick", incident.id(), flowId, e);
                continue;
            }
            reviewed++;
        }
        return reviewed;
    }

    /**
     * @param room how many incidents this decision may act on before the tick
     *             has to give the flow's lock back
     * @return how much of that room it used
     */
    private int apply(
            Resolution resolution, long runningVersion, int room, DSLContext lockedContext) {

        if (resolution.action() == ResolutionAction.REWIND_WATERMARK) {
            // The one form that names no incident, because it is about the flow
            // (APL-7). Handled before the lookup below rather than inside it: a
            // decision about the flow that had to name a bystanding cause would
            // have this tick retry that cause's pair and stamp its version on
            // the way past, and neither was asked for.
            rewindWatermark(resolution, lockedContext);
            resolutions.markApplied(lockedContext, resolution.id(), clock.instant());
            return 1;
        }

        if (resolution.action() == ResolutionAction.REREAD_PAIR) {
            // About the pair, as the rewind is about the flow (DEC-5).
            rereadPair(resolution, lockedContext);
            resolutions.markApplied(lockedContext, resolution.id(), clock.instant());
            return 1;
        }

        Optional<SyncIncident> incident = incidents.find(lockedContext, resolution.incidentId());
        if (resolution.action().settledByItsExecutor()) {
            // One pair, one event (DEC-1): taken here and carried out by the
            // applying half on the re-read this step owes — never by this step
            // reading or writing an external system itself (D153).
            releaseForItsExecutor(resolution, incident, runningVersion, lockedContext);
            resolutions.markApplied(lockedContext, resolution.id(), clock.instant());
            return 1;
        }
        if (incident.isEmpty()) {
            LOG.warn("Decision {} names incident {}, which no longer exists",
                    resolution.id(), resolution.incidentId());
            resolutions.markApplied(lockedContext, resolution.id(), clock.instant());
            return 1;
        }
        SyncIncident subject = incident.get();
        if (resolution.action() == ResolutionAction.SKIP_REVISION) {
            // One revision of one pair's history: the decision names it, so it
            // is about that incident and no other.
            skipRevision(subject, resolution, lockedContext);
            act(subject, runningVersion, lockedContext);
            resolutions.markApplied(lockedContext, resolution.id(), clock.instant());
            return 1;
        }

        if (subject.classifier().closedByAVerdict()) {
            // A report that a restore happened (RST-9.3): the decision means
            // "taken note of", there is nothing to put back to work and nothing
            // to re-read, and it answers every row of the cause at once.
            incidents.closeTheCause(lockedContext, subject, clock.instant());
            incidents.stampConsideredUnder(lockedContext, subject.id(), runningVersion);
            resolutions.markApplied(lockedContext, resolution.id(), clock.instant());
            return 1;
        }

        // "Retry this cause" means the cause and not the row: the idempotency
        // key is per pair (OPS-4.2), so one typo is one incident per affected
        // record, and an operator who has fixed the typo must not press a button
        // per record (OPS-10.2).
        //
        // The pairs stuck in ERROR or NEEDS_ATTENTION pass the retry's entry
        // point one at a time, within the room this tick has. Asked for one more
        // than there is room for, so that "there are more" can be told from
        // "that was all" — the difference between coming back next tick and
        // marking the decision done.
        List<SyncIncident> stuck =
                incidents.openOnTheSameCauseInStuckPairs(lockedContext, subject, room + 1);
        boolean moreThanFits = stuck.size() > room;
        List<SyncIncident> now = moreThanFits ? stuck.subList(0, room) : stuck;
        now.forEach(each -> act(each, runningVersion, lockedContext));
        // And every other pair the cause holds owes a re-read, whatever its
        // state (D150): a cause need not stop its pair at all — an unmapped
        // value drops out of the canon and the pair stays in SYNCED — and read
        // off the state, such a decision was marked applied having done nothing
        // (issue #92). One statement and no external call, so no share of the
        // room; the tick's re-read step carries the debts out within a budget of
        // its own.
        if (subject.classifier().carriedOutByAReread()) {
            oweTheCause(subject, lockedContext);
        }
        if (moreThanFits) {
            // Left pending on purpose: part of the cause is untouched, and the
            // next tick takes the remainder. Marked done here, the operator's
            // one press would have released some of their records and not
            // others, with nothing saying which.
            return now.size();
        }
        // The named incident last, in case its own pair was not stuck and so
        // never appeared in the query above — a verdict is still owed to it.
        act(subject, runningVersion, lockedContext);
        resolutions.markApplied(lockedContext, resolution.id(), clock.instant());
        return Math.max(1, now.size());
    }

    /**
     * A {@code REREAD_PAIR}: both sides of one pair owe a re-read (DEC-5,
     * PAIR-26). A stuck pair is retried in the same unit of work, as a verdict's
     * re-read always is; a pair that has since left the states the form admits
     * is refused rather than re-read for nothing (DEC-7).
     */
    private void rereadPair(Resolution resolution, DSLContext lockedContext) {
        Optional<EntityPair> pair = pairs.find(lockedContext, resolution.pairId());
        PairState state = pair.map(EntityPair::state).orElse(null);
        if (state == PairState.ERROR || state == PairState.NEEDS_ATTENTION) {
            lifecycle.retryOwingReread(lockedContext, resolution.pairId(), null);
        } else if (state == PairState.SYNCED || state == PairState.DEFERRED) {
            lifecycle.oweReread(lockedContext, resolution.flowId(), List.of(resolution.pairId()), null);
        } else {
            resolutions.settle(lockedContext, resolution.id(), DecisionOutcome.REFUSED,
                    "PairStateChanged", clock.instant());
        }
    }

    /**
     * Puts the pair a destructive or restoring decision is about where the
     * applying half works on it, and owes it a re-read (DEC-1, D150) — on the
     * side its incident names, or on both sides for a contested deletion — or
     * settles the decision now, where nothing could carry it out (DEC-7).
     *
     * <p>Its incident must still be open: one closed since means the pair went
     * through, and what the operator was shown no longer stands. A tombstone is
     * re-read only for a restore — the one form a record served again under it
     * is decided by (DEC-4, RST-3).
     */
    private void releaseForItsExecutor(
            Resolution resolution, Optional<SyncIncident> incident, long runningVersion,
            DSLContext lockedContext) {

        if (incident.isEmpty() || !incident.get().open()) {
            resolutions.settle(lockedContext, resolution.id(), DecisionOutcome.STALE,
                    "IncidentClosed", clock.instant());
            return;
        }
        SyncIncident subject = incident.get();
        Optional<EntityPair> pair = pairs.find(lockedContext, resolution.pairId());
        PairState state = pair.map(EntityPair::state).orElse(null);
        SideLabel side = subject.side();
        // Both sides of a live pair, and not the side the incident names. A
        // contested deletion names the survivor, which is the side a carried
        // deletion writes into — and in every flow of this repository that is
        // «Сфера», declared unpolled, whose debt is settled without a read
        // (CD-23.6): the decision would wait for a reconciliation pass while the
        // surface said the next tick carries it out. Either side's delivery
        // reaches the one comparison that meets the deletion — the survivor's
        // by reading its counterpart empty, the gone side's as DEL-8's absence
        // — so owing both lets whichever side the flow polls carry it out.
        SideLabel owed = subject.classifier() == IncidentClassifier.DELETE_CONTESTED ? null : side;
        if (state == PairState.ERROR || state == PairState.NEEDS_ATTENTION) {
            lifecycle.retryOwingReread(lockedContext, resolution.pairId(), owed);
        } else if (state == PairState.SYNCED || state == PairState.DEFERRED) {
            lifecycle.oweReread(lockedContext, resolution.flowId(), List.of(resolution.pairId()), owed);
        } else if (state == PairState.DELETED && resolution.action() == ResolutionAction.RESTORE_RECORD
                && side != null) {
            lifecycle.oweRereadOfATombstone(lockedContext, resolution.pairId(), side);
        } else {
            resolutions.settle(lockedContext, resolution.id(), DecisionOutcome.REFUSED,
                    "PairStateChanged", clock.instant());
            return;
        }
        incidents.stampConsideredUnder(lockedContext, subject.id(), runningVersion);
    }

    /**
     * Owes a re-read to every pair {@code subject}'s cause holds, on the side
     * each incident names (OPS-10, PAIR-26).
     *
     * <p>Grouped by side, so it is at most three statements whatever the number
     * of pairs. The states that may owe are the repository's to decide: a pair
     * in {@code PENDING} or {@code SKIPPED} has an executor of its own, and one
     * still stuck is owed through its retry instead.
     */
    private void oweTheCause(SyncIncident subject, DSLContext lockedContext) {
        Map<Optional<SideLabel>, List<UUID>> bySide = incidents.openPairsOfTheCause(lockedContext, subject)
                .stream()
                .collect(Collectors.groupingBy(
                        each -> Optional.ofNullable(each.side()),
                        Collectors.mapping(SyncIncidentRepository.PairOfACause::pairId, Collectors.toList())));
        bySide.forEach((side, pairIds) ->
                lifecycle.oweReread(lockedContext, subject.flowId(), pairIds, side.orElse(null)));
    }

    /**
     * Puts one incident's pair back to work and records that a verdict was
     * reached on it.
     *
     * <p>The stamp keeps the pull from offering the same incident again in the
     * same breath: the operator's decision is the newest word on this cause
     * (OPS-10).
     */
    private void act(SyncIncident incident, long runningVersion, DSLContext lockedContext) {
        retry(incident, lockedContext);
        if (incident.level() == IncidentLevel.FLOW) {
            // The one incident a verdict closes outright, because nothing else
            // ever could: closing follows a pair going through (OPS-9), and a
            // flow-level incident names no pair, so `closeFor`'s `pair_id IN
            // (…)` can never match it. Left open it would stop this flow on
            // every tick for ever (OPS-11.3) — an operator's Start undone by the
            // next execution, with no way out through the API, the shell or the
            // runbook.
            //
            // Not a claim that the cause is gone. The verdict says a tick
            // considered it under the operator's newest word; if the refusal is
            // still live, this same tick meets it again and raises it again,
            // which is the evidence OPS-9 asks for rather than a promise.
            incidents.closeById(lockedContext, incident.id(), clock.instant());
        }
        incidents.stampConsideredUnder(lockedContext, incident.id(), runningVersion);
    }

    /**
     * Winds this flow's cursors back to the bound the operator named, and says
     * in the journal that it happened (APL-7, OPS-12).
     *
     * <p>The journal entry is the point of the exercise and not decoration. A
     * cursor that moved backwards with nothing recording it is
     * indistinguishable from a cursor that was lost, which is exactly why the
     * platform offered no lever at all until the applying half made one
     * necessary — so the entry carries the bound and the operator's own reason,
     * and is written in the same unit of work as the move.
     *
     * <p>It does not close anything and does not touch a pair: what a rewind
     * buys is that the coming cycles read a window they have already been
     * through, which is safe because re-delivery produces no other outcome than
     * a single delivery (D4, CD-4).
     */
    private void rewindWatermark(Resolution resolution, DSLContext lockedContext) {
        Instant bound = resolution.bound();
        int moved = watermarks.rewind(lockedContext, resolution.flowId(), bound, clock.instant());
        journal.record(lockedContext, resolution.flowId(), JournalAction.WATERMARK_REWOUND,
                resolution.actor(),
                "wound " + moved + " cursor(s) back to " + bound + ": " + resolution.reason());
        LOG.info("Flow {} wound {} watermark row(s) back to {} on an operator's decision",
                resolution.flowId(), moved, bound);
    }

    /**
     * Marks the named revision as applied, which is what makes the replay resume
     * <em>after</em> it rather than from the start of the batch (D115).
     *
     * <p>Recorded against the side the replay reads from — the one the incident
     * names — because that is the id {@code revision_replay_progress} is keyed
     * by.
     */
    private void skipRevision(
            SyncIncident incident, Resolution resolution, DSLContext lockedContext) {

        String sourceId = incident.side() == null ? null : idOn(incident, incident.side());
        if (sourceId == null || incident.selection() == null) {
            LOG.warn("Decision {} skips a revision on incident {}, which names no source record",
                    resolution.id(), incident.id());
            return;
        }
        replayProgress.applied(lockedContext, incident.flowId(), incident.selection(),
                sourceId, resolution.revision());
    }

    private static String idOn(SyncIncident incident, SideLabel side) {
        return side == SideLabel.A
                ? incident.externalIdA() : incident.externalIdB();
    }

    /**
     * Puts the pair back to work, if there is one at all — and, unless the
     * cause has an executor of its own, owes the side the incident names a
     * re-read (D150).
     *
     * <p>The target is {@link PairLifecycle#retry}'s to choose (PAIR-24) and
     * emphatically not this capability's: a pair with a snapshot goes back to
     * {@code SYNCED} without the snapshot advancing, one without a snapshot goes
     * back to {@code PENDING}, and a caller choosing for itself would eventually
     * create a pair twice.
     *
     * <p>A retry alone carries nothing out. What moves a pair is its record
     * passing through the applying half, and a poll tick delivers only the
     * records of its overlap window — so a pair whose record lies behind the
     * cursor, retried and nothing else, is found again by nobody. The debt is
     * what makes the tick read it; for a stuck pair it is written in one unit of
     * work with the retry (PAIR-26.1), and for a pair that is not stuck — the
     * cause may never have stopped it — it is the whole of the verdict.
     *
     * <p>A flow-level incident names no pair: the verdict is reached and the
     * incident is stamped, and what closes it is the verdict itself, since no
     * pair's success can ever speak for it (see {@link #act}). For a pair-level
     * one what closes it is the pair going through (OPS-9).
     */
    private void retry(SyncIncident incident, DSLContext lockedContext) {
        UUID pairId = incident.pairId();
        if (pairId == null) {
            return;
        }
        Optional<EntityPair> pair = pairs.find(lockedContext, pairId);
        if (pair.isEmpty()) {
            return;
        }
        boolean owes = incident.classifier().carriedOutByAReread();
        PairState state = pair.get().state();
        if (state == PairState.ERROR || state == PairState.NEEDS_ATTENTION) {
            if (owes) {
                lifecycle.retryOwingReread(lockedContext, pairId, incident.side());
            } else {
                lifecycle.retry(lockedContext, pairId);
            }
        } else if (owes) {
            lifecycle.oweReread(lockedContext, incident.flowId(), List.of(pairId), incident.side());
        }
    }
}
