package org.tasksyncronizer.core.initialload;

import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tasksyncronizer.core.canon.EntityPairSnapshot;
import org.tasksyncronizer.core.canon.EntityPairSnapshotRepository;
import org.tasksyncronizer.core.canon.SnapshotLinks;
import org.tasksyncronizer.core.attachments.AttachmentIntake;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.TransientConnectorException;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.links.PendingLinks;
import org.tasksyncronizer.core.mapping.SelectionMapping;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.IncidentDetail;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.pair.PairState;
import org.tasksyncronizer.core.pair.EntityPairRepository;

import java.time.Clock;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Picks up the replays an interruption or a revision budget left half-done
 * (D86).
 *
 * <p>A pass of its own because the record that says a replay is unfinished is
 * not a record the load will read again: the source record's pair already
 * exists, so matching skips it, and without this pass an entity would sit
 * forever at the revision the process died on — with a counterpart in the
 * target system holding a state that never existed for long in the source.
 *
 * <p>It is also where such a pair's creation <em>finishes</em>: applying the
 * last revision is only half of it, and a pair left in {@code PENDING} with no
 * snapshot is invisible to the three-way comparison every later cycle runs
 * (D87). So a resumed replay that exhausts the history snapshots what it
 * applied and resolves the pair, exactly as an uninterrupted creation does.
 *
 * <p><b>A pair this pass parked is never picked up again.</b> Its progress row
 * survives — the entity's creation really is unfinished, and {@link
 * RevisionReplayProgressRepository#anyUnfinished} is what says so — but the
 * pair's state says the replay stopped for a reason no retry mends (D114). The
 * row therefore keeps costing one slot of the query's limit per batch, which is
 * the deliberate half of the trade: the alternative is re-issuing the call the
 * target refused once per tick and then transitioning a pair that is already
 * parked, which D12 defines no transition for and which would abort the whole
 * batch — before the load, so the flow's backfill would never finish either.
 */
public final class LoadReplayResumer implements ReplayResumer {

    private static final Logger LOG = LoggerFactory.getLogger(LoadReplayResumer.class);

    /**
     * The states a pair does not come back from on its own, and so the states
     * a replay is not resumed for. Both are entered by something that reported
     * why; leaving is an operator's, through {@code SYNCED}.
     */
    private static final Set<PairState> PARKED = EnumSet.of(PairState.ERROR, PairState.NEEDS_ATTENTION);

    private final FlowConfigRepository configs;
    private final RevisionReplayProgressRepository replayProgress;
    private final EntityPairRepository pairs;
    private final PairLifecycle lifecycle;
    private final LoadCounterpartCreator creator;
    private final IncidentIntake incidents;
    private final Clock clock;
    private final LoadedLinks links;
    private final AttachmentIntake attachments;

    public LoadReplayResumer(
            FlowConfigRepository configs,
            RevisionReplayProgressRepository replayProgress,
            EntityPairRepository pairs,
            PairLifecycle lifecycle,
            LoadCounterpartCreator creator,
            IncidentIntake incidents) {
        this(configs, replayProgress, pairs, lifecycle, creator, incidents, Clock.systemUTC());
    }

    public LoadReplayResumer(
            FlowConfigRepository configs,
            RevisionReplayProgressRepository replayProgress,
            EntityPairRepository pairs,
            PairLifecycle lifecycle,
            LoadCounterpartCreator creator,
            IncidentIntake incidents,
            Clock clock) {
        this(configs, replayProgress, pairs, lifecycle, creator, incidents, clock, LoadedLinks.none(),
                AttachmentIntake.none());
    }

    /**
     * @param links       where the links of an entity whose creation finishes
     *                    here go — a replay that yielded left them unrecorded,
     *                    because they are the links of the state finally applied
     *                    (D29, D87)
     * @param attachments where that entity's attachment references go, in the
     *                    same unit of work (IL-20.1, LINK-32.1). <b>This is the
     *                    second and last place a load puts them on the books</b>:
     *                    a record whose history is deeper than the batch's
     *                    revision budget never reaches {@code LoadMatcher.finish}
     *                    at all — the creation returns early and this pass
     *                    finishes it — so without an intake here such a record's
     *                    attachments are on nobody's books, permanently. Polling
     *                    would not repair it either: a record the load created
     *                    and nobody edits afterwards is never delivered again
     *                    (CD-2), and the attachment job, finding no row, reports
     *                    that there is nothing to carry
     */
    public LoadReplayResumer(
            FlowConfigRepository configs,
            RevisionReplayProgressRepository replayProgress,
            EntityPairRepository pairs,
            PairLifecycle lifecycle,
            LoadCounterpartCreator creator,
            IncidentIntake incidents,
            Clock clock,
            LoadedLinks links,
            AttachmentIntake attachments) {
        this.links = Objects.requireNonNull(links, "links");
        this.attachments = Objects.requireNonNull(attachments, "attachments");
        this.configs = Objects.requireNonNull(configs, "configs");
        this.replayProgress = Objects.requireNonNull(replayProgress, "replayProgress");
        this.pairs = Objects.requireNonNull(pairs, "pairs");
        this.lifecycle = Objects.requireNonNull(lifecycle, "lifecycle");
        this.creator = Objects.requireNonNull(creator, "creator");
        this.incidents = Objects.requireNonNull(incidents, "incidents");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public int resume(
            UUID flowId,
            String selection,
            SideLabel sourceSide,
            int budget,
            Instant deadline,
            DSLContext lockedContext) {

        int resumed = 0;
        // Counted in entities, which is what the batch's budget counts: a
        // record whose history is deep costs the batch one record here and the
        // rest of its revisions on a later pass, because the creator yields at
        // its own revision bound.
        for (RevisionReplayProgress progress
                : replayProgress.unfinished(lockedContext, flowId, selection, budget)) {

            if (resumed >= budget || !clock.instant().isBefore(deadline)) {
                return resumed;
            }
            Optional<EntityPair> pair = pairs.findBySideId(
                    lockedContext, flowId, selection, sourceSide, progress.externalId());
            if (pair.isEmpty()) {
                LOG.warn("Flow {} has replay progress for '{}' but no pair names it; skipping",
                        flowId, progress.externalId());
                continue;
            }
            if (PARKED.contains(pair.get().state())) {
                // The replay was already stopped and reported, and the row
                // stays because the entity's creation is genuinely unfinished
                // (anyUnfinished reads it). Attempting it again would re-issue
                // the very call the target refused, once per tick, and then
                // park a pair that is already parked — a transition D12 does
                // not define, raised out of a pass that runs before the load
                // and wedges the whole batch for good. Clearing the pair is an
                // operator's, and there is no path back into this pass that
                // does not go through PairState.SYNCED.
                LOG.debug("Pair {} is parked in {}; its blocked replay is not attempted again",
                        pair.get().id(), pair.get().state());
                continue;
            }
            Optional<String> counterpart = counterpartOf(pair.get(), sourceSide);
            if (counterpart.isEmpty()) {
                // Not reachable through a load: the created id is recorded on
                // the pair before any revision is applied on top of it, so a
                // progress row always has one. Kept as a refusal rather than a
                // guess, because guessing would create a second entity.
                LOG.warn("Pair {} names no counterpart yet; its interrupted creation is not resumable here",
                        pair.get().id());
                continue;
            }

            resumeOne(flowId, selection, sourceSide, progress, pair.get(), counterpart.get(), lockedContext);
            resumed++;
        }
        return resumed;
    }

    private void resumeOne(
            UUID flowId,
            String selection,
            SideLabel sourceSide,
            RevisionReplayProgress progress,
            EntityPair pair,
            String counterpartId,
            DSLContext lockedContext) {

        ResumedReplay outcome;
        try {
            outcome = creator.resumeFrom(flowId, selection, pair.id(), sourceSide, progress.externalId(),
                    counterpartId, progress.lastAppliedRevision(), lockedContext);
        } catch (TransientConnectorException e) {
            // A timeout, a 5xx, an open circuit: "not now", not "never" (D19,
            // D35). Parking the pair on it would make an ordinary network
            // failure a terminal state an operator has to clear by hand, while
            // the progress row already records exactly where to resume.
            throw e;
        } catch (ConnectorException e) {
            // A replay that cannot go on, for a reason no retry mends. Restarting
            // would rewrite history already applied; jumping to the latest state
            // is the collapsed creation D84 forbids. Both are worse than stopping
            // where an operator can see it (D114).
            //
            // The cause is deliberately NOT named. Two sides raise this same
            // exception type — the source, asked for a revision it no longer
            // holds, and the target, refusing the patch that revision produced —
            // and this frame cannot tell them apart. Naming one of them puts an
            // operator in the wrong system: the first version of this message
            // said "no longer held by the source" and was first triggered by a
            // target that answered 400 to a perfectly present revision. What the
            // connector said is carried through instead, because that text does
            // name the side.
            incidents.raise(lockedContext, RaisedIncident.onPair(
                    flowId, selection, pair.id(), sourceSide, progress.externalId(), counterpartId,
                    IncidentDetail.of(IncidentClassifier.REVISION_REPLAY_BLOCKED, java.util.Map.of(
                            "revision", progress.lastAppliedRevision(),
                            "side", sourceSide.name(),
                            "message", "replay stopped after this revision and cannot go on: "
                                    + e.getMessage()))));
            // D114 parks such a pair in NEEDS_ATTENTION; D12 draws that state
            // from SYNCED alone, and a pair mid-creation has never been there.
            // ERROR is the parked state PENDING does reach, and the one D69's
            // retry reads.
            lifecycle.transition(lockedContext, pair.id(), PairState.ERROR);
            return;
        }

        if (!outcome.complete()) {
            return;
        }
        // The history is exhausted: the pair's first snapshot is the state of
        // the last applied revision (D87), and only now does it leave PENDING.
        //
        // One unit of work, for the reason LoadMatcher.finish is: on the plain
        // connection FlowLock hands out these are three commits, and a pair
        // left SYNCED without its link_attachment row reads to every later pass
        // as an entity that has the links it is meant to have — while the links
        // the replay actually applied are lost with no record that they were.
        SelectionMapping mapping = mappingOf(flowId, selection, lockedContext);
        lockedContext.transaction(configuration -> {
            DSLContext unit = DSL.using(configuration);
            EntityPairSnapshotRepository snapshots = new EntityPairSnapshotRepository(unit);
            // Over the links the pair already has, never over `of(...)`'s "not
            // written". `save` writes the links column unconditionally — it has
            // to, or "these links were never established" would be unreachable
            // once anything had been (CANON-10) — so the caller owes it the
            // truth. This method is reached for a pair that is no longer
            // PENDING as well (see the transition below), and for one of those
            // the baseline is established: rolled back to NULL, the next
            // comparison would align the pair afresh off both sides, and a side
            // whose links have since moved would be read as agreeing.
            SnapshotLinks established = snapshots.findById(pair.id())
                    .map(EntityPairSnapshot::links)
                    .orElseGet(SnapshotLinks::notWritten);
            snapshots.save(EntityPairSnapshot.of(pair.id(), outcome.applied())
                    .withLinks(established));
            if (pair.state() == PairState.PENDING) {
                lifecycle.transition(unit, pair.id(), PairState.SYNCED);
            }
            links.recordPending(unit, new PendingLinks(
                    pair.id(), flowId, selection, sourceSide, outcome.applied().links()));
            attachments.record(unit, flowId, pair.id(), sourceSide,
                    outcome.applied().fields(), mapping);
        });
    }

    /**
     * The flow's mapping for this selection — read here because the attachment
     * intake reads which canonical fields are {@code kind: attachmentRef} out of
     * it.
     *
     * <p>Off the <em>stored</em> document, like every other live handler: a
     * document replaced while this pass was running is applied by the next tick,
     * not half-way through this one (D127).
     */
    private SelectionMapping mappingOf(UUID flowId, String selection, DSLContext lockedContext) {
        return SelectionMapping.of(
                FlowConfigEnvelope.of(configs.find(lockedContext, flowId)
                        .orElseThrow(() -> new IllegalStateException(
                                "flow " + flowId + " has no stored document; its replay cannot be finished"))
                        .document()),
                selection);
    }

    private static Optional<String> counterpartOf(EntityPair pair, SideLabel sourceSide) {
        return Optional.ofNullable(pair.identity().idOn(sourceSide.other()));
    }
}
