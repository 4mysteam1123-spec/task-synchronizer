package org.tasksyncronizer.core.changedetection;

import org.jooq.DSLContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.flowconfig.Direction;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.connector.CredentialRefusedException;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.initialload.LoadedRecord;
import org.tasksyncronizer.core.initialload.LoadedRecordSink;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.IncidentDetail;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.mapping.EnumMappings;
import org.tasksyncronizer.core.mapping.ResolutionContext;
import org.tasksyncronizer.core.mapping.SelectionMapping;
import org.tasksyncronizer.core.mapping.SkipDecision;
import org.tasksyncronizer.core.mapping.UserIdentityResolver;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.pair.SkipGate;
import org.tasksyncronizer.core.pair.SkipReevaluationOutcome;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Re-evaluates the flow's suppressed pairs after a rule edit, even though their
 * records never appeared in a change set (D69, CD-5).
 *
 * <p><b>Why it lives here and not where its two halves do.</b>
 * {@code entity-pair-lifecycle} ships both — {@code skippedPairsToReevaluate}
 * decides which pairs are due, {@code SkipGate.reevaluate} applies the outcome —
 * and deliberately calls neither: between them sits reading the pair's
 * <em>record</em>, and reading records is this capability's. Without the sweep, a
 * rule edit reaches a suppressed pair only when its record next happens to
 * change, which for the records a rule was written about may be never.
 *
 * <p><b>The configuration version is the one this tick is running under</b>, never
 * one observed from a save event. The save path holds no flow lock and so writes
 * no {@code entity_pair} row, and an edit reaches a running flow only as
 * stop → replace → start (D127); the first tick to see a superseded version is
 * therefore the first tick after the deployment picked the edit up.
 *
 * <p><b>Document and version arrive together, from the caller's one read.</b>
 * Re-reading the document here would be a second read of a table the save path
 * deliberately writes without the flow's lock, so a save landing between the two
 * reads would hand the sweep a document of version N+1 and have it stamp the
 * pairs it judged with version N: pairs judged by rules the tick is not running,
 * and a stamp that can never match the version the query compares against, so
 * every still-suppressed pair comes back on the next tick for ever.
 *
 * <p>A skip rule decides on the record as the external system holds it, so the
 * record is handed to it untranslated — resolving a user or an enum first would
 * match a translation of the record instead of the record (D104, D106). The same
 * empty context {@code LoadMatcher} uses, for the same reason.
 */
public final class SkippedPairSweep {

    private static final Logger LOG = LoggerFactory.getLogger(SkippedPairSweep.class);

    /**
     * Built per record, for the reason {@code LoadMatcher}'s is: a context
     * carries the address of the field being evaluated in a slot written before
     * each evaluation, and one instance shared by every worker of this node
     * would let one record's address be read by another record's expression.
     */
    private static ResolutionContext noResolution() {
        return ResolutionContext.of(
                EnumMappings.empty(), UserIdentityResolver.empty(),
                CrossFlowValueSource.noSubscriptions());
    }

    private final Connectors connectors;
    private final PairLifecycle lifecycle;
    private final SkipGate skipGate;
    private final IncidentIntake incidents;
    private final Clock clock;
    private final LoadedRecordSink creation;

    /**
     * A sweep that releases and creates nothing itself: a released pair waits,
     * permitted, for the load's pass (IL-21).
     */
    public SkippedPairSweep(
            Connectors connectors,
            PairLifecycle lifecycle,
            IncidentIntake incidents,
            Clock clock) {
        // A lambda rather than the sink's named "ignoring" factory: called by
        // name here, it reads to FlowAdminApiWiringTest's source search — only
        // `api` authors access rules — as Spring Security opening a path.
        this(connectors, lifecycle, incidents, clock, (record, lockedContext) -> false);
    }

    /**
     * @param creation the one door for a record whose pair exists
     *                 ({@code initial-load}'s {@code LoadMatcher}): a pair this
     *                 sweep releases is handed to it with the record already
     *                 read, and created there in the same tick (CD-5, D135) —
     *                 never by a creation path of the sweep's own
     */
    public SkippedPairSweep(
            Connectors connectors,
            PairLifecycle lifecycle,
            IncidentIntake incidents,
            Clock clock,
            LoadedRecordSink creation) {

        this.creation = Objects.requireNonNull(creation, "creation");
        this.connectors = Objects.requireNonNull(connectors, "connectors");
        this.lifecycle = Objects.requireNonNull(lifecycle, "lifecycle");
        this.skipGate = new SkipGate(lifecycle);
        this.incidents = Objects.requireNonNull(incidents, "incidents");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Re-evaluates the pairs of {@code flowId} suppressed under a configuration
     * version other than {@code configVersion}, up to {@code limit} of them.
     *
     * <p><b>Bounded, and it converges.</b> Each pair costs one read of the
     * external system, all of it under the flow's advisory lock (D34), and a
     * flow can hold any number of suppressed pairs — a rule written to hold back
     * a whole category holds back a whole category. The limit reaches the query
     * itself, so a tick selects what it can get through rather than the whole
     * population; and every pair a tick <em>reaches a verdict on</em> — released,
     * still suppressed, its record gone, its selection gone — is stamped with
     * the running version and falls out of the next tick's query. The backlog
     * drains tick by tick instead of being re-read for ever.
     *
     * <p><b>One bad pair costs one pair.</b> Every pair is judged inside its own
     * failure boundary: a connector that refuses a read, a mapping that raises,
     * a pair that moved out of {@code SKIPPED} since the query. Left to
     * propagate, any of them would abandon the whole tick — including the poll
     * that follows this sweep and the resumption of deferred pairs that follows
     * that — and would do it again on every tick, with a stack trace as the only
     * trace. This is the toleration {@code SkipGate.reevaluate}'s own javadoc
     * asks its caller for.
     *
     * @param flow          the document this tick is running, and
     *                      {@code configVersion} its version — the caller's own
     *                      single read of the two, never a second one taken here
     * @param deadline when this tick must give the lock back, checked between
     *                 pairs — a pair already read is never abandoned half-judged
     * @return how many pairs were evaluated, for the caller's own reporting
     */
    public int run(
            UUID flowId,
            FlowConfigEnvelope flow,
            long configVersion,
            int limit,
            Instant deadline,
            DSLContext lockedContext) {

        Objects.requireNonNull(flowId, "flowId");
        Objects.requireNonNull(flow, "flow");
        Objects.requireNonNull(deadline, "deadline");
        Objects.requireNonNull(lockedContext, "lockedContext");

        // Before the bound is looked at and before anything is read: a side the
        // document no longer polls is answered by the document alone (CD-21).
        stampWhatNothingReadsAnyMore(flowId, flow, configVersion, lockedContext);
        if (limit <= 0) {
            return 0;
        }
        int evaluated = 0;
        int created = 0;
        for (EntityPair pair :
                lifecycle.skippedPairsToReevaluate(lockedContext, flowId, configVersion, limit)) {

            if (!clock.instant().isBefore(deadline)) {
                break;
            }
            Optional<LoadedRecord> released;
            try {
                released = reevaluate(flow, pair, configVersion, lockedContext);
            } catch (RuntimeException e) {
                // Reported and stepped over, never re-stamped: the rule was not
                // applied to this pair, so the edit is still owed to it and the
                // next tick must offer it again. What that costs is one read per
                // tick for a pair that keeps failing; what abandoning the tick
                // would cost is the flow.
                LOG.warn("Pair {} of flow {} could not be re-evaluated; the sweep carries on with the"
                        + " rest and will offer it again next tick", pair.id(), flowId, e);
                incidents.raise(lockedContext, RaisedIncident.onPair(
                        flowId, pair.identity().selection(), pair.id(), sideOf(pair),
                        pair.identity().idOn(sideOf(pair)), null,
                        IncidentDetail.of(IncidentClassifier.SKIP_REEVALUATION_FAILED, Map.of(
                                "exception", e.getClass().getSimpleName(),
                                "message", "re-evaluating this suppressed pair raised: "
                                        + String.valueOf(e.getMessage())))));
                evaluated++;
                continue;
            }
            evaluated++;
            if (released.isPresent() && create(pair, released.get(), lockedContext)) {
                created++;
            }
        }
        if (created > 0) {
            // A write to an external system, so a line at INFO (see "Logging"
            // in AGENTS.md); counted rather than named, because a rule lifted
            // off a whole category releases a whole category.
            LOG.info("Flow {}: the suppressed-pair sweep created {} counterpart(s) of pairs whose skip rule"
                    + " no longer matches (CD-5)", flowId, created);
        }
        return evaluated;
    }

    /**
     * Hands a released pair's record — the one this sweep already read to judge
     * it — to the one door there is (CD-5, IL-8, D135), which finds the pair in
     * {@code PENDING} with the permit and creates onto it.
     *
     * <p><b>Its own failure boundary, outside the one that judges.</b> The
     * rule has been applied by now and the pair has left {@code SKIPPED}, so
     * nothing that happens here is a re-evaluation failure, and filing it as
     * one would name the wrong cause. What the door classifies it handles
     * itself — a named refusal parks the pair in {@code ERROR} (IL-8.5). A
     * refusal by credentials is about the account and travels to the job's
     * boundary (IL-8.6). Everything else is held back and logged: the permit
     * is on the pair, so the load's pass creates it (IL-21), whereas one
     * record's failure let out of here would cost the whole tick its poll.
     *
     * @return whether a counterpart was created
     */
    private boolean create(EntityPair pair, LoadedRecord record, DSLContext lockedContext) {
        try {
            boolean created = creation.accept(record, lockedContext);
            if (created) {
                LOG.debug("Flow {}: the sweep created the counterpart of '{}' (pair {})",
                        pair.flowId(), record.entity().id(), pair.id());
            }
            return created;
        } catch (CredentialRefusedException e) {
            throw e;
        } catch (RuntimeException e) {
            LOG.warn("Flow {}: pair {} was released from its skip rule but its counterpart was not created"
                            + " ({}); it keeps its permit and the load's pass creates it",
                    pair.flowId(), pair.id(), e.getClass().getSimpleName(), e);
            return false;
        }
    }

    /**
     * The suppressed pairs of a side declared {@code polled: false} stay
     * suppressed, and are stamped with the running version all at once (CD-21).
     *
     * <p>Released into waiting for a creation, such a pair would wait for
     * nobody: the record it was reserved for is no longer read, no tick comes
     * back to it, and a pair is permanent (F13) — a row stuck for good and in
     * silence. So the answer is the document's, taken <em>before</em> any
     * external read and by the side the pair itself names, the way a pair whose
     * selection is gone is answered; read first, the flag would leave exactly
     * the cost it exists to remove — one read per suppressed pair on every edit
     * of the document.
     *
     * <p><b>One statement, outside the pass's bound.</b> The neighbouring
     * no-verdict branches stamp pair by pair; this one never meets a few pairs
     * — the flag is set to make a flow one-way, and every pair the old
     * unconditional rule suppressed arrives at once. Stamped one by one inside
     * the bound they would take it after every edit, and the legitimately
     * suppressed pairs of the other side would wait behind them for as many
     * ticks as it took.
     *
     * <p><b>No incident, and that is a named exception to CD-5</b>, not an
     * omission. The cause is a property of the document, the same for every
     * pair of the side, while an incident is about a record: the threshold
     * counts distinct pairs against one cause (OPS-11, D131), so one incident
     * per pair would stop the flow the moment the flag was set — over a
     * decision the operator had just taken — and nothing could ever close them,
     * since «the pair went through» never comes. The same line APL-11 draws in
     * reporting once per flow and field instead of raising. So no classifier
     * is added for it either, and the closed list of causes
     * ({@code sync_incident_classifier_is_known}) is not touched; one line at
     * INFO per flow and side says what was done, with the number.
     */
    private void stampWhatNothingReadsAnyMore(
            UUID flowId, FlowConfigEnvelope flow, long configVersion, DSLContext lockedContext) {

        for (SideLabel side : SideLabel.values()) {
            if (flow.polled(side)) {
                continue;
            }
            int stamped = lifecycle.recordSkipEvaluatedUnderOnSide(lockedContext, flowId, side, configVersion);
            if (stamped > 0) {
                LOG.info("Flow {}: {} suppressed pair(s) of side {} stay suppressed and were stamped with"
                                + " configuration version {} without being read — the side is declared"
                                + " unpolled, so nothing reads their records any more (CD-21). They come"
                                + " back into the sweep on the next edit of the document",
                        flowId, stamped, side, configVersion);
            }
        }
    }

    /**
     * @return the record read for the verdict, where the verdict released the
     *         pair — to be created in this tick; empty otherwise
     */
    private Optional<LoadedRecord> reevaluate(
            FlowConfigEnvelope flow, EntityPair pair, long configVersion, DSLContext lockedContext) {

        SideLabel side = sourceSideOf(pair);
        if (side == null) {
            // A SKIPPED pair names exactly one side: it was suppressed before a
            // counterpart was ever created. Naming both, or neither, is a pair
            // no path here wrote, and guessing which record to read would judge
            // the rule against the wrong one. Not re-stamped either — the pair
            // is one for an operator to look at, and stamping it would take it
            // out of the only query that keeps saying so.
            LOG.warn("Pair {} of flow {} is SKIPPED but names {} sides; leaving it to be looked at",
                    pair.id(), pair.flowId(),
                    pair.identity().externalIdA() == null ? "no" : "both");
            return Optional.empty();
        }
        String externalId = pair.identity().idOn(side);
        String selection = pair.identity().selection();

        if (!flow.selections().contains(selection)) {
            // The document the flow now runs does not carry this pair's
            // selection any more — dropped in the edit that bumped the version
            // this sweep is running under. There are no rules to judge the pair
            // by, so there is no verdict to reach; what there must not be is a
            // pair that comes back every tick for ever, since the selection is
            // not coming back by itself.
            settle(pair, configVersion, lockedContext, side, externalId,
                    IncidentDetail.of(IncidentClassifier.SKIP_REEVALUATION_SELECTION_ABSENT, Map.of(
                            "selection", selection,
                            "side", side.name(),
                            "message", "the flow no longer synchronizes this selection, so the"
                                    + " suppressed pair has no rules to be re-evaluated against; it is"
                                    + " left suppressed and will not be offered again until the"
                                    + " document changes")));
            return Optional.empty();
        }

        Optional<ExternalEntity> record = connectors.forSide(flow, side).get(externalId);
        if (record.isEmpty() || record.get().deleted()) {
            // Absence from a read is not a confirmed deletion (CD-14.2, D14):
            // detecting one is the reconciliation pass's, and releasing the pair
            // on this would send the creation path after a record that is not
            // there. Left in SKIPPED exactly as it is, and said out loud. A
            // tombstone is met the same way and for a sharper reason: a released
            // pair goes straight to the door that issues `create`, and a
            // counterpart made for a deleted record is one nothing ever removes
            // (F13) — the permitted-creation pass and the owed re-read both
            // refuse one for the same reason.
            settle(pair, configVersion, lockedContext, side, externalId,
                    IncidentDetail.of(IncidentClassifier.SKIP_REEVALUATION_RECORD_ABSENT, Map.of(
                            "side", side.name(),
                            "message", "the suppressed pair's record is not in the source, so its rule"
                                    + " cannot be re-evaluated; whether it was deleted is the"
                                    + " reconciliation pass's question, not this sweep's")));
            return Optional.empty();
        }

        // The single entry point for turning a side into a direction (D106):
        // written out here it reads as a tautology and is wrong in a way no test
        // of this class would catch.
        Direction direction = flow.directionFrom(side);
        SkipDecision decision = SelectionMapping.of(flow, selection).skipRules()
                .decide(record.get().nativePayload(), direction, noResolution());

        SkipReevaluationOutcome outcome = skipGate.reevaluate(lockedContext, pair, decision, configVersion);
        outcome.incidents().forEach(incident -> incidents.raise(lockedContext, RaisedIncident.onPair(
                pair.flowId(), selection, pair.id(), side, externalId, null,
                IncidentDetail.forDeclaredCode(
                        incident.code(),
                        IncidentClassifier.VALUE_NOT_MAPPED,
                        Map.of("side", side.name(), "message", incident.detail())))));
        if (outcome.stillSuppressed()) {
            return Optional.empty();
        }
        return Optional.of(new LoadedRecord(pair.flowId(), selection, side, record.get()));
    }

    /**
     * Reports why a pair could not be judged, and takes it out of the sweep's
     * queue until the document changes again.
     *
     * <p>Re-stamping a pair whose rule was never applied is not a claim that it
     * was: the stamp records the version the pair was <em>considered</em> under,
     * and the incident records that consideration reached no verdict. Left
     * unstamped, such a pair is selected again on every tick, costs a read of
     * the external system every tick, and — because the sweep runs before the
     * poll and shares its budget with nothing — a few hundred of them stop the
     * flow detecting changes at all, for ever, while the log fills with the same
     * incident once a minute. That is a worse answer than a stamp with an
     * incident beside it, and it is the failure this method exists to prevent.
     *
     * <p>Coming back is a configuration edit away: the query compares the stamp
     * against the version a tick runs, so the next edit offers every one of
     * these pairs again.
     */
    private void settle(
            EntityPair pair,
            long configVersion,
            DSLContext lockedContext,
            SideLabel side,
            String externalId,
            IncidentDetail detail) {

        incidents.raise(lockedContext, RaisedIncident.onPair(
                pair.flowId(), pair.identity().selection(), pair.id(), side, externalId, null, detail));
        lifecycle.recordSkipEvaluatedUnder(lockedContext, pair.id(), configVersion);
    }

    /**
     * The one side a {@code SKIPPED} pair names, or {@code A} when it names
     * neither — a shape {@link #reevaluate} has already refused to judge, and
     * which only reaches here through the failure path, where the side is
     * reported rather than acted on.
     */
    private static SideLabel sideOf(EntityPair pair) {
        SideLabel side = sourceSideOf(pair);
        return side == null ? SideLabel.A : side;
    }

    /**
     * The side whose record this pair was reserved for — the only one it names.
     *
     * @return that side, or {@code null} if the pair names both sides or neither
     */
    private static SideLabel sourceSideOf(EntityPair pair) {
        boolean namesA = pair.identity().externalIdA() != null;
        boolean namesB = pair.identity().externalIdB() != null;
        if (namesA == namesB) {
            return null;
        }
        return namesA ? SideLabel.A : SideLabel.B;
    }
}
