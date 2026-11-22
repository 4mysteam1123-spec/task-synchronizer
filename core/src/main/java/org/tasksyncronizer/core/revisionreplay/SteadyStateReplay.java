package org.tasksyncronizer.core.revisionreplay;

import com.fasterxml.jackson.databind.JsonNode;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tasksyncronizer.core.canon.CanonCodec;
import org.tasksyncronizer.core.canon.EntityPairSnapshot;
import org.tasksyncronizer.core.canon.EntityPairSnapshotRepository;
import org.tasksyncronizer.core.changeapplication.CarriedPair;
import org.tasksyncronizer.core.changeapplication.ChangeApplication;
import org.tasksyncronizer.core.changeapplication.DiscardedValue;
import org.tasksyncronizer.core.changeapplication.MasterRule;
import org.tasksyncronizer.core.changeapplication.ComparedFields;
import org.tasksyncronizer.core.changeapplication.ConfiguredSelection;
import org.tasksyncronizer.core.changeapplication.SideState;
import org.tasksyncronizer.core.changeapplication.SnapshotComparison;
import org.tasksyncronizer.core.changeapplication.ThreeWayOutcome;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.PermissionDeniedException;
import org.tasksyncronizer.core.connector.RevisionRef;
import org.tasksyncronizer.core.connector.TargetMissingException;
import org.tasksyncronizer.core.connector.TransientConnectorException;
import org.tasksyncronizer.core.enumdictionary.EnumDictionaries;
import org.tasksyncronizer.core.flowconfig.Direction;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.initialload.LoadedRecord;
import org.tasksyncronizer.core.initialload.RevisionReplayProgress;
import org.tasksyncronizer.core.initialload.RevisionReplayProgressRepository;
import org.tasksyncronizer.core.mapping.CanonComputation;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.mapping.EnumDictionary;
import org.tasksyncronizer.core.mapping.FieldComputation;
import org.tasksyncronizer.core.mapping.MappingComputer;
import org.tasksyncronizer.core.mapping.MappingOutcome;
import org.tasksyncronizer.core.mapping.ResolutionContext;
import org.tasksyncronizer.core.mapping.RevisionReplay;
import org.tasksyncronizer.core.mapping.RevisionSource;
import org.tasksyncronizer.core.mapping.SelectionMapping;
import org.tasksyncronizer.core.mapping.SideMapping;
import org.tasksyncronizer.core.mapping.UserIdentityResolver;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.IncidentDetail;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.pair.PairState;
import org.tasksyncronizer.core.usermapping.UserIdentityResolvers;

import java.time.Clock;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Carries the revisions a source accumulated between two polls one at a time,
 * for a selection whose flow asked for it (RR-2 … RR-8, F20, D109–D115).
 *
 * <p><b>A decorator and not a branch.</b> It stands in front of the applying
 * half and hands every record it does not take on to it, so a deployment
 * without this bean behaves exactly as {@code change-application} shipped and a
 * flow that declares nothing behaves exactly as it did before the flag existed
 * (RR-1.1). What it takes on is narrow: the record is one its side still serves
 * — a tombstone goes straight on, because a record that is gone has no history
 * and what a deletion does to a pair is decided in one place (DEL-7, D135) —
 * the flag is on for this selection, the
 * side the record was read from keeps a history, the pair is one this may act
 * on, no skip rule suppresses the direction the history would travel in, the
 * record has actually moved away from what the pair agreed, and more than one
 * revision has accumulated since the last applied one. Anything else is the
 * ordinary path's, including the one-revision case — which is an ordinary
 * update by definition (RR-2.2) and is not made into a batch of one.
 *
 * <p><b>And it hands the record on afterwards too.</b> A batch carries the
 * record's <em>fields</em> and nothing else: a replay patch holds no link field
 * at all (D29). So a batch that ran through ends in the ordinary path all the
 * same, which is what compares the pair's links and what writes the carrier row
 * — the tick's watermark goes past the record whatever this made of it (CD-19),
 * so a link change not looked at here is not looked at again until somebody
 * edits the record.
 *
 * <p><b>It computes nothing of its own.</b> The walk over a history is
 * {@link RevisionReplay}'s, the same component the creation path walks (D135,
 * RR-3), the comparison that decides whether the target moved is
 * {@link SnapshotComparison}'s, the same one the applying half runs (APL-1), and
 * which pairs may be written through at all is {@link CarriedPair}'s, which the
 * applying half asks too. What is here is what <em>writes</em>: the update per
 * revision, the pair's checkpoint, and the incident a stop owes.
 *
 * <p><b>A stop is a checkpoint, never a rollback.</b> Revisions applied before
 * the stop stay applied — nothing can take an external write back — so the
 * snapshot and {@code revision_replay_progress.last_applied_revision} are moved
 * after every one of them, in one unit of work (RR-5, D111, D112). What the
 * next cycle then does is resume after the checkpoint, which is why the anchor
 * is the whole of the resumption mechanism and there is no second record of
 * where a batch got to.
 */
public final class SteadyStateReplay implements ChangeApplication {

    private static final Logger LOG = LoggerFactory.getLogger(SteadyStateReplay.class);

    /**
     * The {@code errorType} of a stop on a target that has moved, in one place
     * because two things key on it (RR-6.1, D113).
     *
     * <p>{@link Stop#diverged} produces it and {@link #countIfItWasAConflict}
     * recognizes it, and {@code errorType} is precisely the field this tree
     * reserves for explanations that may be reworded (OPS-7). Written out twice,
     * a rewording of one of them would stop the count without failing anything:
     * the branch would simply not match, no row would be written, and the
     * incident tests — which read the incident's own {@code errorType} and are
     * consistent with themselves — would all stay green.
     */
    private static final String TARGET_DIVERGED = "TargetDiverged";

    private final ChangeApplication next;
    private final Connectors connectors;
    private final EntityPairRepository pairs;
    private final PairLifecycle lifecycle;
    private final UserIdentityResolvers users;
    private final EnumDictionaries dictionaries;
    private final MappingComputer computer;
    private final RevisionReplayProgressRepository progress;
    private final IncidentIntake incidents;
    /**
     * Where a stopped batch is counted (RR-6, D113).
     *
     * <p>Asked for one thing only, and never for the tie-break: the declared
     * master takes no part in a replay at all, because laying the rest of a
     * history over a target that has moved would bring it to a state neither
     * side was ever in. What this is here for is that D113 requires the stop to
     * be counted, and the count is one aggregate over one journal rather than a
     * second number beside it.
     */
    private final MasterRule master;

    /**
     * Whether a pair's stop is already standing, so that a batch met again is
     * not counted again (RR-6.1).
     *
     * <p>Read only where a stop is about to be counted, which is the only place
     * this capability asks anything of {@code sync_incident} — and it asks it
     * through the one class that reads that table (OPS-6.3), never by a query
     * of its own.
     */
    private final BlockedReplays blocked;

    private final Clock clock;

    /**
     * Which (flow, selection, side) combinations have already been told that
     * their flag does nothing. Process-local and bounded by the selections the
     * flows this node serves declare, like the poll cycle's own warn-once sets.
     */
    private final Set<String> warnedAboutAnInertFlag = ConcurrentHashMap.newKeySet();

    /** The same, for a flow whose two connectors both keep a history. */
    private final Set<String> warnedAboutSharedAnchors = ConcurrentHashMap.newKeySet();

    /**
     * Without the journal — for a deployment that does not wire
     * {@code conflict-resolution}, where a stopped batch is filed as an incident
     * and counted by nobody, exactly as it was before that capability existed.
     */
    public SteadyStateReplay(
            ChangeApplication next,
            Connectors connectors,
            EntityPairRepository pairs,
            PairLifecycle lifecycle,
            UserIdentityResolvers users,
            EnumDictionaries dictionaries,
            CrossFlowValueSource lookups,
            RevisionReplayProgressRepository progress,
            IncidentIntake incidents) {

        this(next, connectors, pairs, lifecycle, users, dictionaries, lookups, progress, incidents,
                MasterRule.none(), new BlockedReplays(new SyncIncidentRepository()),
                Clock.systemUTC());
    }

    /**
     * @param master  where a stopped batch is counted (RR-6) — and nothing else:
     *                the tie-break is deliberately not asked inside a replay
     *                (RR-6.3)
     * @param blocked whether the pair's stop is already standing, so that the
     *                same batch met again on the next tick is not counted a
     *                second time (RR-6.1)
     */
    public SteadyStateReplay(
            ChangeApplication next,
            Connectors connectors,
            EntityPairRepository pairs,
            PairLifecycle lifecycle,
            UserIdentityResolvers users,
            EnumDictionaries dictionaries,
            CrossFlowValueSource lookups,
            RevisionReplayProgressRepository progress,
            IncidentIntake incidents,
            MasterRule master,
            BlockedReplays blocked,
            Clock clock) {

        this.master = Objects.requireNonNull(master, "master");
        this.blocked = Objects.requireNonNull(blocked, "blocked");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.next = Objects.requireNonNull(next, "next");
        this.connectors = Objects.requireNonNull(connectors, "connectors");
        this.pairs = Objects.requireNonNull(pairs, "pairs");
        this.lifecycle = Objects.requireNonNull(lifecycle, "lifecycle");
        this.users = Objects.requireNonNull(users, "users");
        this.dictionaries = Objects.requireNonNull(dictionaries, "dictionaries");
        this.computer = new MappingComputer(Objects.requireNonNull(lookups, "lookups"));
        this.progress = Objects.requireNonNull(progress, "progress");
        this.incidents = Objects.requireNonNull(incidents, "incidents");
    }

    @Override
    public void apply(LoadedRecord record, ConfiguredSelection selection, DSLContext lockedContext) {
        Objects.requireNonNull(selection, "selection");
        if (record.entity().deleted()) {
            // A record that is gone has no history to replay and no state to
            // replay it onto, and everything below would ask for one anyway: an
            // empty payload canonizes to every field moved, so the gate that
            // decides whether the source is worth asking says yes, and
            // `listRevisions` on a record the source no longer serves refuses —
            // which reaches `stop(anchorGone)` and parks the pair under
            // REVISION_REPLAY_BLOCKED, a cause about nothing that happened.
            // Worse than a wrong cause: `next.apply` is then never called, so
            // the tombstone reconciliation confirmed is never settled at all,
            // and the pair it parked is one no later pass may write through.
            // What a deletion does to a pair is DEL-7's and is decided in one
            // place (D135) — this is not it.
            next.apply(record, selection, lockedContext);
            return;
        }
        Subject subject = subjectOf(record, selection, lockedContext);
        if (subject == null) {
            next.apply(record, selection, lockedContext);
            return;
        }
        List<RevisionRef> accumulated;
        try {
            accumulated = subject.replay().historyAfter(subject.anchor());
        } catch (TransientConnectorException e) {
            // Nothing has been written and no checkpoint is owed, so this is the
            // one refusal that travels on rather than parking the pair: the
            // retry tiers exist for exactly "not now" (D19, D35), and the next
            // attempt starts from the same anchor with nothing to undo.
            throw e;
        } catch (PermissionDeniedException e) {
            // A refusal the connector named, and the one non-transient failure
            // here that is certainly *not* a purged anchor: the account may not
            // read this history. Filed as such, because the two send an operator
            // in opposite directions — one gives revisions up with a
            // SKIP_REVISION, the other restores a right and retries.
            stop(subject, Stop.historyRefused(subject.anchor(), e), lockedContext);
            return;
        } catch (ConnectorException e) {
            // RR-3.3: the anchor names a revision the source no longer holds
            // (CONN-16.3). Not "nothing new" and not a reason to read the
            // history from its start — that would replay what has already been
            // applied — so it is a stop like any other, with the anchor left
            // exactly where it is.
            stop(subject, Stop.anchorGone(subject.anchor(), e), lockedContext);
            return;
        }
        if (accumulated.size() <= 1) {
            // Nothing new, or one revision — which is an ordinary update, in
            // agreement with what incremental synchronization does without this
            // capability at all (RR-2.2).
            next.apply(record, selection, lockedContext);
            accumulated.forEach(revision -> anchorAfterAnOrdinaryUpdate(subject, revision, lockedContext));
            return;
        }
        BatchOutcome outcome = replay(subject, accumulated, lockedContext);
        if (outcome == BatchOutcome.STOPPED) {
            // Stopped: the pair is parked and is not one the ordinary path may
            // write through either — except a deferred one, which it would, so
            // the record is deliberately not handed on after a stop.
            return;
        }
        // The fields are carried; the links and the counterpart's own half of
        // the comparison are the ordinary path's (D29, LINK-24). It finds the
        // record standing exactly where the last applied revision left the
        // snapshot, so in the ordinary case this costs no external call at all.
        next.apply(record, selection, lockedContext);
        if (outcome == BatchOutcome.CARRIED) {
            recordThatTheHistoryWentThrough(subject, lockedContext);
        }
    }

    /**
     * How a batch ended, and the three endings are three different things to do
     * next.
     *
     * <p>{@link #TARGET_GONE} is the one that is neither of the other two: the
     * revisions applied before it stand, the ones after it are not applied, and
     * the anchor is emphatically <em>not</em> moved to the newest revision —
     * that would give the unapplied ones up in silence. The record goes on to
     * the ordinary path all the same, because that is where a deletion is
     * settled (DEL-8, RR-4.6).
     */
    private enum BatchOutcome {
        /** Every accumulated revision was applied. */
        CARRIED,
        /** A divergence or a technical failure; the pair is parked and filed (RR-7). */
        STOPPED,
        /** The receiving side no longer holds the record (CONN-23). */
        TARGET_GONE
    }

    /**
     * Everything one call resolved once, or {@code null} where this capability
     * has nothing to do with the record.
     */
    private record Subject(
            LoadedRecord record,
            EntityPair pair,
            SideLabel here,
            SideLabel there,
            String counterpartId,
            EntityPairSnapshot snapshot,
            SelectionMapping mapping,
            Connector target,
            RevisionReplay replay,
            UserIdentityResolver targetUsers,
            EnumDictionary targetEnums,
            String anchor) {

        String sourceId() {
            return record.entity().id();
        }
    }

    /**
     * Whether this record is one whose history this carries, and everything
     * needed to carry it.
     *
     * <p>Every refusal here ends in the ordinary path rather than in silence:
     * what this capability declines to do is still a change somebody made.
     *
     * <p><b>The order of the questions is the cost of asking them.</b> The last
     * one — how much history has accumulated — is the only one that costs an
     * external call, and the overlap window re-delivers every record edited
     * within Δ on every cycle, the platform's own writes among them (CD-8). Read
     * unconditionally, that would be one {@code listRevisions} per such record
     * per cycle under the flow's advisory lock, to be told for almost all of
     * them that nothing accumulated — which is exactly the read the ordinary
     * path refuses to make of the counterpart.
     */
    private Subject subjectOf(
            LoadedRecord record, ConfiguredSelection selection, DSLContext lockedContext) {

        FlowConfigEnvelope envelope = selection.envelope();
        if (!RevisionReplaySettings.of(envelope, record.selection()).replayUpdateRevisions()) {
            return null;
        }
        SideLabel here = record.side();
        SideLabel there = here.other();
        Connector source = connectors.forSide(envelope, here);
        if (!source.capabilities().supportsRevisions()) {
            warnOnceAboutAnInertFlag(record, envelope);
            return null;
        }
        if (connectors.forSide(envelope, there).capabilities().supportsRevisions()) {
            warnOnceAboutSharedAnchors(record, envelope);
            return null;
        }
        CarriedPair carried = CarriedPair.of(lockedContext, pairs, record).orElse(null);
        if (carried == null) {
            return null;
        }
        SelectionMapping mapping = selection.mapping();
        if (aRuleSuppressesTheDirection(record, envelope, mapping)) {
            return null;
        }
        UserIdentityResolver sourceUsers = users.forSide(lockedContext, envelope, here);
        UserIdentityResolver targetUsers = users.forSide(lockedContext, envelope, there);
        EnumDictionary sourceEnums = dictionaries.forSide(lockedContext, envelope, here);
        EnumDictionary targetEnums = dictionaries.forSide(lockedContext, envelope, there);
        RevisionReplay replay = replayOf(record.entity().id(), source,
                mapping.side(here), mapping.side(there),
                sourceUsers, targetUsers, sourceEnums, targetEnums);

        if (!theRecordMovedFromTheSnapshot(record, carried, mapping, replay)) {
            return null;
        }
        String anchor = anchorOf(record, replay, carried, lockedContext);
        if (anchor == null) {
            return null;
        }
        return new Subject(record, carried.pair(), here, there, carried.counterpartId(),
                carried.snapshot(), mapping, connectors.forSide(envelope, there), replay,
                targetUsers, targetEnums, anchor);
    }

    /**
     * Whether a skip rule forbids the operation a replay would perform (D106,
     * CD-7).
     *
     * <p>Declined here rather than suppressed inside the batch, and the record
     * goes to the ordinary path — which asks the same question, acts on it
     * through {@code SkipGate} and reports the rules nobody could evaluate. Two
     * places acting on one decision would file the same undecided rule twice per
     * record; two places <em>deciding</em> would be worse still.
     *
     * <p>Without this the flag turns a rule off: a flow whose {@code skipRules}
     * forbid carrying a closed project's records {@code toExternal} suppresses
     * them on every one-revision cycle, and would write them on the first cycle
     * where the source happened to have gained two. The rule is asked about the
     * record as its own system holds it (D104), which is the record the tick was
     * handed.
     */
    private boolean aRuleSuppressesTheDirection(
            LoadedRecord record, FlowConfigEnvelope envelope, SelectionMapping mapping) {

        Direction direction = envelope.directionFrom(record.side());
        boolean suppressed = mapping.skipRules().decide(record.entity().nativePayload(), direction,
                ResolutionContext.resolvingNothing()).suppressed();
        if (suppressed) {
            LOG.debug("A rule suppresses {} for '{}' of flow {}; its history is not replayed and the"
                            + " record travels the ordinary path, which suppresses it there (CD-7)",
                    direction, record.entity().id(), record.flowId());
        }
        return suppressed;
    }

    /**
     * Whether the side the tick was handed stands anywhere apart from what the
     * pair agreed — the gate that decides whether the source is asked for a
     * history at all.
     *
     * <p>The same question the applying half asks before reading the
     * counterpart, and asked for the same reason: it costs one canonization of a
     * record already in hand and saves one external round trip per unmoved
     * record per cycle. Values only, because a replay patch carries no link
     * field at all (D29) — a record whose links alone changed has nothing here
     * to replay, and the ordinary path carries that change.
     *
     * <p>The computations are read for the answer and not raised: this is a
     * question, and the record is canonized again — with its incidents reported
     * — either by the replay's own first step or by the ordinary path.
     *
     * <p>What follows from it and must not be assumed away: a record whose
     * revisions cancel out between two cycles is not replayed on that cycle. The
     * anchor stays where it is, so those revisions are still owed, and they
     * travel with the batch of the first cycle on which the record has in fact
     * moved.
     */
    private boolean theRecordMovedFromTheSnapshot(
            LoadedRecord record, CarriedPair carried, SelectionMapping mapping, RevisionReplay replay) {

        SideState here = SideState.of(carried.here(),
                SideState.readableFieldsOf(mapping.side(carried.here())),
                replay.canonOf(record.entity()).values());
        return SnapshotComparison.movedInValues(
                carried.snapshot(), here, ComparedFields.outsideTheComparison(mapping));
    }

    /**
     * The revision this pair's history has been carried up to, establishing one
     * where the pair has none.
     *
     * <p>A pair created while the source kept no history — or one whose record
     * is read from the side the backfill never loaded — has no row, and there is
     * no honest way to invent a past for it: the history before this moment was
     * never carried, and replaying it now would write states the target has
     * already been through. So the newest revision the source holds becomes the
     * anchor, this cycle's change travels the ordinary way, and every cycle
     * after it replays what accumulates.
     *
     * @return the anchor, or {@code null} when the source keeps no history for
     *         this record at all, or would not say — for which there is nothing
     *         to replay and nothing to anchor
     */
    private String anchorOf(
            LoadedRecord record, RevisionReplay replay, CarriedPair carried, DSLContext lockedContext) {

        Optional<RevisionReplayProgress> recorded =
                progress.find(lockedContext, record.flowId(), record.selection(), record.entity().id());
        if (recorded.isPresent()) {
            return recorded.get().lastAppliedRevision();
        }
        List<RevisionRef> history;
        try {
            history = replay.history();
        } catch (TransientConnectorException e) {
            // "Not now", and nothing has been written: the retry tiers own it
            // (D19, D35), exactly as they own the same refusal from
            // `historyAfter` one call along. Swallowed here it would be
            // indistinguishable from a source that keeps no history.
            throw e;
        } catch (PermissionDeniedException e) {
            // A permanent refusal the connector named. Filed against the pair
            // rather than logged — an account that may read work items and not
            // their revisions makes this flag inert on every record of every
            // cycle, for ever, and a WARN per record is the shape of report
            // nobody ever reads. The pair is not moved: the change itself still
            // travels the ordinary way, and stopping the record over a history
            // it does not need would cost more than the flag is worth.
            reportThatTheHistoryCouldNotBeRead(record, carried, e, lockedContext);
            return null;
        } catch (ConnectorException e) {
            // Anything else the connector could not classify. Nothing is owed
            // and nothing was written: this call exists only to find out where
            // to start counting from. Letting it out would take down the poll of
            // this side over a record the ordinary path would have carried
            // without asking the source for a history at all.
            LOG.warn("Flow {}: the history of '{}' could not be read, so no anchor is established"
                            + " this cycle and its change travels the ordinary way",
                    record.flowId(), record.entity().id(), e);
            return null;
        }
        if (history.isEmpty()) {
            return null;
        }
        String newest = history.get(history.size() - 1).revision();
        progress.carriedUpTo(lockedContext, record.flowId(), record.selection(),
                record.entity().id(), newest);
        LOG.info("Flow {}: '{}' had no replay progress, so its history is anchored at {} and"
                        + " replayed from the next revision on",
                record.flowId(), record.entity().id(), newest);
        return null;
    }

    /**
     * A refusal on the source's history, filed where an operator sees it
     * (RR-7, OPS-3 read from the other end).
     *
     * <p>Under {@code PERMISSION_DENIED} and not under
     * {@code REVISION_REPLAY_BLOCKED}: nothing is blocked — the record's change
     * travels collapsed on this very cycle — and filing it as a blocked replay
     * would put the pair in front of a rebasing pass's hold (RR-9) over a batch
     * that was never begun.
     */
    private void reportThatTheHistoryCouldNotBeRead(
            LoadedRecord record,
            CarriedPair carried,
            PermissionDeniedException refusal,
            DSLContext lockedContext) {

        LOG.warn("Flow {}: the history of '{}' was refused, so its accumulated revisions are not"
                        + " replayed and its change travels collapsed",
                record.flowId(), record.entity().id(), refusal);
        incidents.raise(lockedContext, RaisedIncident.onPair(
                record.flowId(), record.selection(), carried.pair().id(),
                carried.here(), record.entity().id(), carried.counterpartId(),
                IncidentDetail.of(IncidentClassifier.PERMISSION_DENIED, Map.of(
                        "side", carried.here().name(),
                        "errorType", refusal.getClass().getSimpleName(),
                        "message", "the integration account may read this record but not its"
                                + " revisions, so per-revision replay does nothing for it: the"
                                + " change travels collapsed, as it would with the flag off"))));
    }

    /**
     * Moves the anchor past a single revision the ordinary path has just
     * carried (RR-2.2).
     *
     * <p>Only when that path left the pair somewhere this may act on again. A
     * pair it escalated holds a change it did not carry, and an anchor moved
     * past it would say the opposite — the revision would never be offered
     * again, by this capability or by anything else.
     */
    private void anchorAfterAnOrdinaryUpdate(
            Subject subject, RevisionRef revision, DSLContext lockedContext) {

        PairState after = pairs.find(lockedContext, subject.pair().id())
                .map(EntityPair::state).orElse(null);
        if (after == null || !CarriedPair.mayBeCarriedTo(after)) {
            LOG.debug("Pair {} is {} after the ordinary path ran, so the anchor stays at {}",
                    subject.pair().id(), after, subject.anchor());
            return;
        }
        progress.carriedUpTo(lockedContext, subject.record().flowId(), subject.record().selection(),
                subject.sourceId(), revision.revision());
    }

    /**
     * Applies the accumulated revisions in order, stopping on the first one that
     * cannot be applied (RR-2, RR-4, RR-5).
     *
     * @return how the batch ended, which is three different things to do next
     */
    private BatchOutcome replay(
            Subject subject, List<RevisionRef> accumulated, DSLContext lockedContext) {
        LOG.info("Flow {}: {} revisions accumulated for '{}' since {}; they are carried one at a"
                        + " time rather than collapsed into one update (D109)",
                subject.record().flowId(), accumulated.size(), subject.sourceId(), subject.anchor());

        // Where the target stands, as the pair last agreed it. Never a fresh
        // read of the source at the anchor: the counterpart holds what was
        // written to it, and a patch computed from anything else would either
        // re-send what is already there or skip what is not.
        Map<String, JsonNode> applied = subject.snapshot().fields();
        Set<String> excluded = ComparedFields.outsideTheComparison(subject.mapping());
        Iterator<RevisionReplay.Step> steps = subject.replay()
                .from(new CanonComputation(applied, Map.of(), List.of()), accumulated);

        Stop stop = null;
        boolean signalled = false;
        int at = 0;
        while (steps.hasNext()) {
            // Named before the step is asked for, because a read that fails is
            // still about a revision: the detail carries it, and it is what an
            // operator names in a SKIP_REVISION. Taken off the step, a failure
            // inside `next()` would leave the incident naming the revision
            // before it — which a skip would move the anchor to and change
            // nothing.
            String revision = accumulated.get(at++).revision();
            RevisionReplay.Step step;
            try {
                step = steps.next();
            } catch (ConnectorException e) {
                // Reading the source at a revision, which is as much a technical
                // stop as the write is: the history cannot be walked past it.
                stop = Stop.technical(revision, e);
                break;
            }
            Set<String> diverged =
                    targetFieldsThatMovedAway(subject, applied, step.state().values(), excluded);
            if (!diverged.isEmpty()) {
                stop = Stop.diverged(revision, diverged);
                break;
            }
            reportAll(subject, step.state().computations(), subject.here(), lockedContext);
            reportAll(subject, step.patch().computations(), subject.there(), lockedContext);
            try {
                step.patch().patch().ifPresent(
                        patch -> subject.target().update(subject.counterpartId(), patch));
            } catch (TargetMissingException e) {
                // RR-4.6, DEL-8.4: the receiving side no longer holds the record
                // this batch is carrying a history to, so there is nowhere to
                // carry it. Not a stop of the batch in the sense RR-7 reports:
                // the revisions applied before it stay applied, none after it is
                // applied this cycle, and no incident about a blocked replay is
                // raised — the situation is a deletion signal, and the verdict
                // about a deletion comes from reconciling the pair (DEL-8).
                //
                // Read as an unclassified permanent refusal it would park the
                // pair under a cause about something else, and an operator would
                // go looking for a target system that had refused a write when
                // what happened is that the record is gone.
                LOG.info("Flow {}: the target of pair {}'s replayed history is gone at revision {};"
                                + " the applied revisions stand and the pair is reconciled by the"
                                + " ordinary path in this same tick (RR-4.6, DEL-8)",
                        subject.record().flowId(), subject.pair().id(), revision);
                signalled = true;
                break;
            } catch (ConnectorException e) {
                stop = Stop.technical(revision, e);
                break;
            }
            // What the patch carried, not the revision's whole state: a value
            // that did not resolve on write never reached the target, so the
            // field keeps what the pair agreed (RR-5.4, APL-6.4) — and the
            // next revision's check reads the untouched target against that.
            applied = advancedBy(applied, step.carried().values());
            checkpoint(subject, revision, applied, lockedContext);
        }
        if (stop != null) {
            stop(subject, stop, lockedContext);
            return BatchOutcome.STOPPED;
        }
        return signalled ? BatchOutcome.TARGET_GONE : BatchOutcome.CARRIED;
    }

    /**
     * What the pair agreed, moved on by exactly what this revision carries.
     *
     * <p>{@code atThisRevision} is what the revision's patch carried — its
     * state less the fields whose value did not resolve on write (RR-5.4) —
     * so a field the target never received keeps the value the pair agreed.
     *
     * <p><b>Laid over and never substituted for.</b> A revision's canonical
     * state holds the fields the source's mapping produced a value for — so a
     * field only the <em>counterpart</em> reads is not in it, and neither is one
     * whose mapping could not resolve on this revision (an enum value with no
     * correspondence, a person the registry does not carry). Written as the
     * whole snapshot, either would erase the pair's baseline for that field: the
     * next revision's comparison then reads the counterpart's untouched value as
     * an edit made there, stopping the batch over a field nobody moved, and the
     * first ordinary cycle after the batch carries that value <em>backwards</em>
     * into the source. It is the rule {@code DetectedChangeApplier.snapshotAfter}
     * follows for the same reason: nothing removes a field from a snapshot,
     * because what a field's disappearance means is {@code deletions}' (APL-3.3,
     * D14).
     */
    private static Map<String, JsonNode> advancedBy(
            Map<String, JsonNode> agreed, Map<String, JsonNode> atThisRevision) {

        Map<String, JsonNode> advanced = new LinkedHashMap<>(agreed);
        advanced.putAll(atThisRevision);
        return advanced;
    }

    /**
     * The canonical fields on which the target has moved away from what the pair
     * agreed — the three-way comparison of §6.1 run once per revision, before
     * that revision is applied (RR-4.1, APL-1).
     *
     * <p>The same comparison the applying half runs, over the same three
     * corners: the baseline is what the pair last agreed, one side is the state
     * the revision about to be applied carries, and the other is the
     * counterpart as it stands right now.
     *
     * <p><b>Three corners and not two, and the third is what keeps this from
     * stopping on nothing.</b> Read as "has the counterpart moved since the
     * baseline", a counterpart somebody moved to the <em>same</em> value the
     * revision carries would be a stop — and that is not a conflict but §6.1's
     * own converged row, as well as the ordinary shape of a write whose
     * checkpoint did not commit.
     *
     * <p><b>What the counterpart does not read takes no part.</b> A field
     * outside its declared reads is unknown there rather than absent there
     * (APL-1.4) — folded together, every stamp the source system writes on every
     * edit would read as the counterpart having deleted it.
     */
    private Set<String> targetFieldsThatMovedAway(
            Subject subject,
            Map<String, JsonNode> agreed,
            Map<String, JsonNode> atThisRevision,
            Set<String> excluded) {

        Set<String> reads = SideState.readableFieldsOf(subject.mapping().side(subject.there()));
        Optional<ExternalEntity> served = subject.target().get(subject.counterpartId())
                .filter(entity -> !entity.deleted());
        SideState target = served.isEmpty()
                ? SideState.deleted(subject.there(), reads)
                : SideState.of(subject.there(), reads, computer.canonOf(
                        subject.mapping().side(subject.there()), served.get(),
                        subject.targetUsers(), subject.targetEnums()).values());
        SideState source = SideState.of(subject.here(),
                SideState.readableFieldsOf(subject.mapping().side(subject.here())), atThisRevision);
        SideState onA = subject.here() == SideLabel.A ? source : target;
        SideState onB = subject.here() == SideLabel.A ? target : source;

        EntityPairSnapshot baseline = new EntityPairSnapshot(subject.pair().id(), agreed,
                CanonCodec.fieldHashes(agreed), subject.snapshot().links(),
                subject.snapshot().canonVersion());
        Set<String> moved = new LinkedHashSet<>();
        SnapshotComparison.of(baseline, onA, onB, excluded).forEach((field, outcome) -> {
            switch (outcome) {
                case ThreeWayOutcome.InAgreement ignored -> { }
                case ThreeWayOutcome.ChangedOnOneSide changed -> {
                    // The source moving is the ordinary case — it is what this
                    // revision is. The counterpart moving is not.
                    if (changed.side() == subject.there()) {
                        moved.add(field);
                    }
                }
                case ThreeWayOutcome.Converged ignored -> {
                    // Both corners arrived at one value: nothing to settle, and
                    // the write below simply finds the value already there.
                }
                case ThreeWayOutcome.Diverged ignored -> moved.add(field);
            }
        });
        return moved;
    }

    /**
     * Records one applied revision: the pair's snapshot recomputed from it, and
     * the anchor moved to it — in one unit of work (RR-5, D112).
     *
     * <p>{@code FlowLock} hands a handler a plain connection, so these would
     * otherwise be two commits, and the surviving half of a torn write is
     * actively wrong in either direction: an anchor ahead of the snapshot has
     * the next cycle compute a patch from a state the target never reached, and
     * a snapshot ahead of the anchor has the revision applied a second time.
     *
     * <p>Per revision rather than at the end of the batch, for the reason the
     * creation path records progress per revision: what an interruption must not
     * cost is the writes already made to the external system, which no rollback
     * can take back.
     */
    private void checkpoint(
            Subject subject, String revision, Map<String, JsonNode> applied, DSLContext lockedContext) {

        lockedContext.transaction(configuration -> {
            DSLContext unit = DSL.using(configuration);
            // Built from the transaction's own context and never from the
            // caller's: EntityPairSnapshotRepository binds its DSLContext at
            // construction, so one built outside would write over the pool
            // rather than over the connection holding the flow's lock (D34).
            new EntityPairSnapshotRepository(unit).save(new EntityPairSnapshot(
                    subject.pair().id(), applied, CanonCodec.fieldHashes(applied),
                    // The links the pair already has, carried over untouched: a
                    // replay patch carries no link field at all (D29), so
                    // rolling the links back to "never written" would have the
                    // next comparison align them afresh off both sides.
                    subject.snapshot().links(), subject.snapshot().canonVersion()));
            progress.carriedUpTo(unit, subject.record().flowId(), subject.record().selection(),
                    subject.sourceId(), revision);
        });
    }

    /**
     * Stamps the pair as one this tick carried through (OPS-9.4).
     *
     * <p><b>A self-transition, and the reason it is not decoration.</b> The
     * incident-closing session reads {@code state_entered_at} as "this job
     * carried the pair through", so a batch that ran through and moved no state
     * leaves every incident of that pair open for ever — including the
     * {@code REVISION_REPLAY_BLOCKED} whose {@code RETRY_CAUSE} produced this
     * very batch, which goes on counting towards the flow's threshold (OPS-11.3)
     * and goes on being displayed as a block that is gone. It is the same
     * {@code SYNCED -> SYNCED} the applying half writes after a successful
     * update, and for the same reason.
     *
     * <p>Read back rather than assumed, and after the ordinary path has run: a
     * pair that path escalated over a divergence of its own was not carried
     * through, and a deferred one does not leave {@code DEFERRED} at all
     * (APL-10.3).
     */
    private void recordThatTheHistoryWentThrough(Subject subject, DSLContext lockedContext) {
        PairState now = pairs.find(lockedContext, subject.pair().id())
                .map(EntityPair::state).orElse(null);
        if (now != PairState.SYNCED) {
            LOG.debug("Pair {} is {} once its history had been replayed, so nothing is stamped",
                    subject.pair().id(), now);
            return;
        }
        lifecycle.transition(lockedContext, subject.pair().id(), PairState.SYNCED);
    }

    /**
     * Why a batch stopped, and what the operator is told about it (RR-4, RR-7).
     *
     * @param fields the canonical fields the stop is <em>about</em>, one
     *               incident each — empty where the cause names no field
     */
    private record Stop(String revision, String errorType, String message, Set<String> fields,
                        ConnectorException refusal) {

        /**
         * <b>The refusal is carried beside the detail and never inside it.</b>
         * A connector words its refusal about the request it refused — a work
         * item id, a change time, a page size — and the detail is hashed whole
         * into the fingerprint the threshold groups by (OPS-4, OPS-11). Spliced
         * into the message, one outage becomes a hundred causes of one pair
         * each: the threshold never fires and {@code v_incidents_by_cause}
         * shows no spike. It is also the reason {@code DetailField}'s
         * vocabulary spells no external response body (D91, OPS-7). So it goes
         * to the log, where a stack trace is worth more anyway.
         */
        Stop(String revision, String errorType, String message, Set<String> fields) {
            this(revision, errorType, message, fields, null);
        }

        /**
         * The target moved away from what the pair agreed, so the history cannot
         * be laid on top of it (RR-4.1, D111).
         *
         * <p><b>One incident per field, and the message says the same thing on
         * every one of them.</b> The detail is hashed whole into the fingerprint
         * the threshold groups by, and the threshold counts distinct pairs
         * <em>within</em> a fingerprint (OPS-4, OPS-11) — so a row naming the
         * whole set gives a pair that diverged on {@code {title}} a different
         * cause from one that diverged on {@code {title, status}}, every pair
         * becomes a cause holding exactly itself, and a mapping that does not
         * round-trip shows up in {@code v_incidents_by_cause} as a hundred
         * unrelated causes rather than as the one spike it is. It is
         * {@code BOTH_SIDES_DIVERGED}'s shape, for the reason stated there.
         */
        static Stop diverged(String revision, Set<String> fields) {
            return new Stop(revision, TARGET_DIVERGED,
                    "the target moved on this field since the pair last agreed, so this revision"
                            + " cannot be applied on top of it. History is replayed revision by"
                            + " revision precisely because the target may refuse a state its own"
                            + " model cannot reach, and continuing past this point would rewrite"
                            + " somebody's edit from behind (D111). Note that a mapping that does"
                            + " not round-trip presents here as a divergence: the value read back"
                            + " is not the value that was written.",
                    fields);
        }

        /** The source or the target refused, at this revision (RR-4.2, D111). */
        static Stop technical(String revision, ConnectorException refusal) {
            return new Stop(revision, refusal.getClass().getSimpleName(),
                    "the replay stopped at this revision on a refusal from one of the two"
                            + " systems. What the system said about this particular request is in"
                            + " the flow's log against this revision; the cause an operator acts on"
                            + " is the refusal itself, which is why the detail names its type and"
                            + " not its wording.",
                    Set.of(), refusal);
        }

        /**
         * The source served the record and refused its history, on a pair that
         * already has an anchor (RR-4.2, D111).
         *
         * <p><b>Told apart from a purged anchor, which arrives as the same
         * non-transient refusal and means the opposite.</b> There the history is
         * gone and the revisions before the first surviving one can be carried
         * by nothing, so the way out is a {@code SKIP_REVISION} that gives them
         * up; here the history is intact and unread, so the way out is the right
         * restored and a {@code RETRY_CAUSE} — and a skip would step over
         * revisions nothing has lost.
         *
         * <p>And <b>blocked</b> rather than {@code PERMISSION_DENIED}, which is
         * what the same refusal raises one call earlier: that one meets a pair
         * with no anchor, where no batch was ever begun and the change travels
         * collapsed at no cost. This one meets a remainder that is owed, and a
         * rebasing pass has to hold the pair (RR-9) rather than flatten a
         * snapshot that is half a history behind.
         */
        static Stop historyRefused(String anchor, ConnectorException refusal) {
            return new Stop(anchor, refusal.getClass().getSimpleName(),
                    "the source served this record and refused its history, so the revisions"
                            + " accumulated since the anchor could not be read and nothing was"
                            + " replayed. The revision named here is the anchor and is already"
                            + " applied: the history is intact and unread, so what moves the pair on"
                            + " is the access restored and a RETRY_CAUSE — not a SKIP_REVISION,"
                            + " which would give up revisions nothing has lost.",
                    Set.of(), refusal);
        }

        /**
         * The source no longer holds the anchor, so the history cannot be walked
         * from it at all (RR-3.3, CONN-16.3).
         *
         * <p><b>Told apart from an ordinary technical stop because the way out
         * of it is different.</b> Every other stop names the revision that could
         * not be applied, and {@code SKIP_REVISION} on that revision steps over
         * it; here the detail names the <em>anchor</em>, which has already been
         * applied — recorded again it changes nothing, and the next cycle fails
         * identically. So the message says which revision an operator has to
         * name instead, and the {@code errorType} keeps the two cases apart on
         * the console rather than leaving them both as the connector's exception
         * class.
         */
        static Stop anchorGone(String anchor, ConnectorException refusal) {
            return new Stop(anchor, "AnchorNotInHistory",
                    "the source no longer holds the revision this pair's history was carried up"
                            + " to, so there is nothing to resume from and nothing is replayed."
                            + " The revision named here is that"
                            + " anchor and is already applied — a SKIP_REVISION naming it records"
                            + " what is already recorded and changes nothing. What moves the pair"
                            + " on is a SKIP_REVISION naming a revision the source still holds,"
                            + " the oldest of them being the least that is lost; the revisions"
                            + " before it are gone from the source and cannot be carried by"
                            + " anything.",
                    Set.of(), refusal);
        }
    }

    /**
     * Parks the pair where an operator can see it, with the revision the replay
     * stopped at (RR-7, D114).
     *
     * <p><b>The anchor is not touched here.</b> It already names the last
     * revision that went through, and that is what the resumption reads: an
     * operator who removes the cause has the replay carry on from the next
     * revision (RR-7.2), and one who decides the revision itself cannot be
     * expressed records a {@code SKIP_REVISION}, which moves the anchor past it
     * without applying it (RR-8, D115).
     *
     * <p>A deferred pair is presented and not moved, exactly as a divergence
     * over a value leaves it (APL-10.3): the way out of {@code DEFERRED} is
     * closed to a plain transition, and taking it would leave the pair's
     * {@code pending_operation} rows where the expiry sweep no longer looks.
     */
    private void stop(Subject subject, Stop stop, DSLContext lockedContext) {
        // Read before the stop is filed, because filing it is what makes the
        // answer true: the row this asks about is the one the transaction below
        // raises (RR-6.1).
        boolean alreadyStopped = countable(stop)
                && blocked.holds(lockedContext, subject.record().flowId(), subject.pair().id());
        LOG.warn("Flow {}: the replay of '{}' stopped at revision {} ({}); everything applied up to"
                        + " the checkpoint stays applied and the pair waits for an operator",
                subject.record().flowId(), subject.sourceId(), stop.revision(), stop.errorType(),
                // Deliberately the whole refusal, and deliberately only here:
                // what the external system said about this one request is a
                // diagnosis, not a cause, and a cause is what the detail holds.
                stop.refusal());
        lockedContext.transaction(configuration -> {
            DSLContext unit = DSL.using(configuration);
            if (subject.pair().state() == PairState.DEFERRED) {
                LOG.info("Pair {} waits on a dependency, so it stays DEFERRED and the stop is only"
                        + " reported (APL-10.3)", subject.pair().id());
            } else {
                lifecycle.transition(unit, subject.pair().id(), PairState.NEEDS_ATTENTION);
            }
            if (stop.fields().isEmpty()) {
                raiseTheStop(subject, stop, null, unit);
                return;
            }
            for (String field : new TreeSet<>(stop.fields())) {
                raiseTheStop(subject, stop, field, unit);
            }
        });
        countIfItWasAConflict(subject, stop, alreadyStopped, lockedContext);
    }

    /**
     * A batch stopped by a <em>conflict</em> is one event of the count D73 asks
     * for (RR-6.1, D113).
     *
     * <p><b>One row per stopped batch, however many revisions went through
     * before it.</b> A row per applied revision would answer a different
     * question and would grow with the length of a history; what is being
     * counted is how often the platform met a target that had moved, and that
     * happened once.
     *
     * <p><b>It carries no discarded value, because nothing was discarded.</b>
     * The stop declines to write; the revisions before it stand and the ones
     * after it are simply not applied. It is in this journal all the same so
     * that the answer to "how often" stays one aggregate over one table —
     * a counter of its own beside it would be a second number about one event,
     * parting company exactly when one of the two did not get written.
     *
     * <p><b>A technical stop is not counted</b> (RR-6.2). A refusal from a
     * connector is an incident of its own class (D111), not a conflict, and
     * counted here it would drown the signal this count exists to give.
     *
     * <p><b>And a batch whose stop is already standing is not a second stopped
     * batch.</b> A pair parked in {@code NEEDS_ATTENTION} is refused by
     * {@code CarriedPair} on every later tick, so there the "once" holds by
     * itself; a {@code DEFERRED} pair is not moved by a stop (APL-10.3) and is
     * admitted again, meets the same checkpoint and the same divergence, and
     * stops again — for as long as the cycle keeps delivering the record.
     * Counted per entry, one such pair writes a row a tick, and the aggregate
     * D73 asks for reads a single stuck record as a flow full of conflicts.
     * {@code sync_incident} absorbs the repeat in a firing counter (OPS-4);
     * this journal cannot, because a row's address carries its moment (CR-8) —
     * so the repeat is recognized before it is written, by the same "stopped
     * and undecided" question RR-9's hold is made of.
     *
     * <p>Named by the field the batch stood on, the lowest where several moved:
     * the incidents above are one per field, and this is one per batch, so it
     * picks one deterministically rather than writing a row the count would
     * then read as several events.
     */
    private void countIfItWasAConflict(
            Subject subject, Stop stop, boolean alreadyStopped, DSLContext lockedContext) {

        if (!countable(stop) || alreadyStopped) {
            return;
        }
        master.recordDiscarded(lockedContext, DiscardedValue.replayStopped(
                subject.record().flowId(), subject.record().selection(), subject.pair().id(),
                new TreeSet<>(stop.fields()).first(), clock.instant()));
    }

    /**
     * Whether this stop is the kind the count is about — a conflict, naming the
     * field it stood on (RR-6.1, RR-6.2).
     *
     * <p>A technical stop is not counted: a refusal from a connector is an
     * incident of its own class (D111), and counted here it would drown the
     * signal this count exists to give.
     */
    private static boolean countable(Stop stop) {
        return TARGET_DIVERGED.equals(stop.errorType()) && !stop.fields().isEmpty();
    }

    /** One row of the stop: the cause, and the one field it is about if it names one. */
    private void raiseTheStop(Subject subject, Stop stop, String field, DSLContext unit) {
        Map<String, String> detail = new LinkedHashMap<>();
        detail.put("revision", stop.revision());
        detail.put("side", subject.here().name());
        detail.put("errorType", stop.errorType());
        detail.put("message", stop.message());
        // Dropped by IncidentDetail where there is none, which is what keeps a
        // cause that names no field from carrying an empty one into its
        // fingerprint.
        detail.put("canonField", field);
        incidents.raise(unit, RaisedIncident.onPair(
                subject.record().flowId(), subject.record().selection(), subject.pair().id(),
                subject.here(), subject.sourceId(), subject.counterpartId(),
                IncidentDetail.of(IncidentClassifier.REVISION_REPLAY_BLOCKED, detail)));
    }

    /**
     * Turns what the mapping computed into what the platform does about it —
     * the same reading the creation path gives it (D135).
     */
    private void reportAll(
            Subject subject,
            List<FieldComputation> computations,
            SideLabel side,
            DSLContext lockedContext) {

        for (FieldComputation computation : computations) {
            if (!(computation instanceof FieldComputation.Evaluated evaluated)) {
                continue;
            }
            if (evaluated.outcome() instanceof MappingOutcome.Incident incident) {
                incidents.raise(lockedContext, RaisedIncident.onPair(
                        subject.record().flowId(), subject.record().selection(), subject.pair().id(),
                        subject.here(), subject.sourceId(), subject.counterpartId(),
                        IncidentDetail.forMappedField(computation.field(), side, incident)));
            }
        }
    }

    /** The replay of one entity's history through this flow's mapping (D135, RR-3). */
    private RevisionReplay replayOf(
            String sourceId,
            Connector source,
            SideMapping sourceMapping,
            SideMapping targetMapping,
            UserIdentityResolver sourceUsers,
            UserIdentityResolver targetUsers,
            EnumDictionary sourceEnums,
            EnumDictionary targetEnums) {

        return new RevisionReplay(computer, new RevisionSource() {

            @Override
            public List<RevisionRef> revisions(String entityId, Optional<String> sinceRevision) {
                return source.listRevisions(entityId, sinceRevision);
            }

            @Override
            public ExternalEntity at(String entityId, String revision) {
                return source.getAtRevision(entityId, revision);
            }
        }, sourceId, sourceMapping, targetMapping, sourceUsers, targetUsers,
                sourceEnums, targetEnums);
    }

    /**
     * Said once per flow, selection and side, and not at save time (RR-1,
     * task 1.2).
     *
     * <p>Which connectors a deployment serves and what they can do is a property
     * of these nodes rather than of the document: a save on one node judged by
     * what another node happens to have deployed would refuse — or accept — for
     * a reason the analyst cannot see. So the flag is accepted and says here
     * that it does nothing, which is the honest half of "warn, do not refuse".
     */
    private void warnOnceAboutAnInertFlag(LoadedRecord record, FlowConfigEnvelope envelope) {
        if (!warnedAboutAnInertFlag.add(key(record))) {
            return;
        }
        LOG.warn("Flow {} selection {} asks for per-revision replay, but connector '{}' on side {}"
                        + " declares no revision history: the flag does nothing for records read"
                        + " from that side, and their changes travel collapsed as before (RR-1)",
                record.flowId(), record.selection(), envelope.connectorOf(record.side()),
                record.side());
    }

    /**
     * The one shape of flow this capability refuses to act on, and why.
     *
     * <p>{@code revision_replay_progress} is keyed {@code (flow_id, selection,
     * external_id)} and carries no side — it was written for the backfill, which
     * reads one source side (D86, V9). In steady state both sides are polled
     * (F17), so where both connectors keep a history two records with the same
     * identifier on opposite sides share one anchor row: one side's revision
     * reference would be handed to the other side's {@code listRevisions}, and
     * two numeric identifier spaces meeting on {@code "1234"} is the ordinary
     * case rather than a corner. Refused rather than mitigated, because the fix
     * is a column in a table this capability does not own.
     */
    private void warnOnceAboutSharedAnchors(LoadedRecord record, FlowConfigEnvelope envelope) {
        if (!warnedAboutSharedAnchors.add(record.flowId() + "|" + record.selection())) {
            return;
        }
        LOG.warn("Flow {} selection {} has a history on both sides ('{}' and '{}'), and replay"
                        + " progress is keyed by identifier alone: the two sides would share one"
                        + " anchor row wherever their identifiers coincide. No history is replayed"
                        + " for this selection, and its changes travel collapsed as before",
                record.flowId(), record.selection(),
                envelope.connectorOf(SideLabel.A), envelope.connectorOf(SideLabel.B));
    }

    private static String key(LoadedRecord record) {
        return record.flowId() + "|" + record.selection() + "|" + record.side();
    }
}
