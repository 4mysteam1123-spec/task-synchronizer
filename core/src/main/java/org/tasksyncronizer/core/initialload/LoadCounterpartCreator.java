package org.tasksyncronizer.core.initialload;

import com.fasterxml.jackson.databind.JsonNode;
import org.jooq.DSLContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.RevisionRef;
import org.tasksyncronizer.core.canon.CanonEntity;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.enumdictionary.EnumDictionaries;
import org.tasksyncronizer.core.mapping.CanonComputation;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.mapping.DraftComputation;
import org.tasksyncronizer.core.mapping.EnumDictionary;
import org.tasksyncronizer.core.mapping.FieldComputation;
import org.tasksyncronizer.core.mapping.MappedField;
import org.tasksyncronizer.core.mapping.MappingComputer;
import org.tasksyncronizer.core.mapping.MappingOutcome;
import org.tasksyncronizer.core.mapping.PatchComputation;
import org.tasksyncronizer.core.mapping.RevisionReplay;
import org.tasksyncronizer.core.mapping.RevisionSource;
import org.tasksyncronizer.core.mapping.SelectionMapping;
import org.tasksyncronizer.core.mapping.SideMapping;
import org.tasksyncronizer.core.mapping.UserIdentityResolver;
import org.tasksyncronizer.core.operatorconsole.IncidentDetail;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
import org.tasksyncronizer.core.usermapping.UserIdentityResolvers;

import java.time.Instant;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.Optional;

/**
 * Creates the counterpart of a source record the load found no match for, by
 * running the flow's own mapping in both directions: the record is read into
 * canonical fields through the source side's {@code read} expressions, and
 * those are written back out through the counterpart side's {@code write} ones
 * (D100, D104).
 *
 * <p>Nothing here knows anything about either external system. That is the
 * point of the star topology: a load that special-cased a system would be the
 * first place a connector's semantics leaked into the core (D6).
 *
 * <p>A field that cannot be resolved is reported and left out, rather than
 * failing the record: one unmapped enum value would otherwise cost the whole
 * entity, and the analyst's correction (D69) has nothing to reach.
 */
public final class LoadCounterpartCreator implements CounterpartCreator {

    private static final Logger LOG = LoggerFactory.getLogger(LoadCounterpartCreator.class);

    private final FlowConfigRepository configs;
    private final Connectors connectors;
    private final UserIdentityResolvers users;
    /**
     * The connector pair's enum correspondences, per side and per tick (D136,
     * ENM-9). Beside {@code users} rather than inside the mapping: both belong
     * to a system rather than to a flow's document, and both are read afresh
     * every tick, which is what lets a value added to a running flow's
     * dictionary reach it on the next one.
     */
    private final EnumDictionaries dictionaries;
    /**
     * The one path a record takes through the mapping (D135). This class keeps
     * what writes — the incident, the pair, the progress, the metric — and
     * computes nothing of its own, so that the dry run showing an analyst what
     * a record would become is showing this, and not a second answer that
     * diverges on the first record where nobody can tell (DRY-14).
     */
    private final MappingComputer computer;
    private final RevisionReplayProgressRepository replayProgress;
    private final IncidentIntake incidents;
    private final LoadMetrics metrics;
    private final int revisionsPerBatch;

    public LoadCounterpartCreator(
            FlowConfigRepository configs,
            Connectors connectors,
            UserIdentityResolvers users,
            EnumDictionaries dictionaries,
            CrossFlowValueSource lookups,
            RevisionReplayProgressRepository replayProgress,
            IncidentIntake incidents) {
        this(configs, connectors, users, dictionaries, lookups, replayProgress, incidents,
                LoadMetrics.none());
    }

    public LoadCounterpartCreator(
            FlowConfigRepository configs,
            Connectors connectors,
            UserIdentityResolvers users,
            EnumDictionaries dictionaries,
            CrossFlowValueSource lookups,
            RevisionReplayProgressRepository replayProgress,
            IncidentIntake incidents,
            LoadMetrics metrics) {
        this(configs, connectors, users, dictionaries, lookups, replayProgress, incidents, metrics,
                InitialLoadBatchBudget.DEFAULT_REVISIONS);
    }

    /**
     * @param revisionsPerBatch the most revisions one entity's replay applies
     *        before yielding the flow's lock ({@link InitialLoadBatchBudget})
     */
    public LoadCounterpartCreator(
            FlowConfigRepository configs,
            Connectors connectors,
            UserIdentityResolvers users,
            EnumDictionaries dictionaries,
            CrossFlowValueSource lookups,
            RevisionReplayProgressRepository replayProgress,
            IncidentIntake incidents,
            LoadMetrics metrics,
            int revisionsPerBatch) {
        if (revisionsPerBatch < 1) {
            throw new IllegalArgumentException("a replay that applies no revision never creates anything");
        }
        this.revisionsPerBatch = revisionsPerBatch;
        this.metrics = Objects.requireNonNull(metrics, "metrics");
        this.configs = Objects.requireNonNull(configs, "configs");
        this.connectors = Objects.requireNonNull(connectors, "connectors");
        this.users = Objects.requireNonNull(users, "users");
        this.dictionaries = Objects.requireNonNull(dictionaries, "dictionaries");
        this.computer = new MappingComputer(Objects.requireNonNull(lookups, "lookups"));
        this.replayProgress = Objects.requireNonNull(replayProgress, "replayProgress");
        this.incidents = Objects.requireNonNull(incidents, "incidents");
    }

    /**
     * The canonical model version this capability stamps the states it produces
     * with (D47). One, not zero: zero is what {@code entity_pair} carries while
     * a pair has never been canonized at all.
     */
    private static final int CANON_VERSION = 1;

    @Override
    public CreatedCounterpart create(
            LoadedRecord record, UUID pairId, CounterpartRecorder recorder, DSLContext lockedContext) {
        return create(record, pairId, recorder, lockedContext, true);
    }

    /**
     * A re-creation: one {@code create} out of the record as it stands, even
     * where the source declares {@code supportsRevisions} (IL-23). No replay
     * progress is written for it, so a steady-state anchor is set afresh from
     * the source's newest revision the first time one is asked for (RR-2).
     */
    @Override
    public CreatedCounterpart createFromCurrentState(
            LoadedRecord record, UUID pairId, CounterpartRecorder recorder, DSLContext lockedContext) {
        return create(record, pairId, recorder, lockedContext, false);
    }

    private CreatedCounterpart create(
            LoadedRecord record, UUID pairId, CounterpartRecorder recorder, DSLContext lockedContext,
            boolean replayingHistory) {

        Site site = new Site(pairId, null, lockedContext);

        JsonNode document = configs.find(lockedContext, record.flowId())
                .orElseThrow(() -> new IllegalStateException(
                        "Flow " + record.flowId() + " lost its configuration mid-load"))
                .document();
        FlowConfigEnvelope envelope = FlowConfigEnvelope.of(document);
        SelectionMapping mapping = SelectionMapping.of(envelope, record.selection());
        SideLabel targetSide = record.side().other();

        Connector source = connectors.forSide(envelope, record.side());
        Connector target = connectors.forSide(envelope, targetSide);

        // Everything up to the draft is a read of the source and a run of the
        // flow's own mapping: it writes nothing to the target system, so a
        // failure in it is a creation that never happened and may be retried
        // whole. Past the create call it never can be — see
        // CounterpartNotAttemptedException.
        List<RevisionRef> history;
        DraftComputation draft;
        CanonComputation canon;
        UserIdentityResolver sourceUsers;
        UserIdentityResolver targetUsers;
        EnumDictionary sourceEnums;
        EnumDictionary targetEnums;
        try {
            // Inside the try, and once per record rather than once per field:
            // the registry a side resolves against is a property of the flow's
            // side, and the resolver is bound to the registry as this pass sees
            // it (UM-8, UM-11). Binding it is a read of `user_mapping` over the
            // locked connection on the pass's first record — a transient
            // database failure there is a creation that never happened, and
            // escaping as a plain RuntimeException would leave the reservation
            // LoadMatcher has already committed standing, with the record
            // reported CREATE_UNCONFIRMED and never loaded again.
            sourceUsers = users.forSide(lockedContext, envelope, record.side());
            targetUsers = users.forSide(lockedContext, envelope, targetSide);
            // The same, and for the same reasons, for the pair's enum
            // correspondences: bound per pass, read over the locked connection,
            // and discarded with the tick (ENM-9).
            sourceEnums = dictionaries.forSide(lockedContext, envelope, record.side());
            targetEnums = dictionaries.forSide(lockedContext, envelope, targetSide);
            history = replayingHistory && source.capabilities().supportsRevisions()
                    ? source.listRevisions(record.entity().id(), Optional.empty())
                    : List.of();
            ExternalEntity first = history.isEmpty()
                    ? record.entity()
                    : source.getAtRevision(record.entity().id(), history.get(0).revision());
            canon = canonOf(record, first, mapping.side(record.side()), sourceUsers, sourceEnums, site);
            draft = draftOf(record, canon, mapping.side(targetSide), targetUsers, targetEnums, site);
        } catch (RuntimeException e) {
            throw new CounterpartNotAttemptedException(
                    "Flow " + record.flowId() + " could not build the counterpart of '"
                            + record.entity().id() + "'; nothing was written to the target system", e);
        }

        String created = target.create(draft.draft());
        // Nothing at all between the create and the recording of what it
        // returned — not even a log line. The id is written onto the pair the
        // moment `create` returns, and anything that can throw in between
        // widens the window in which the target system holds a record no
        // `entity_pair` row names: an appender failing on IO, a LinkageError
        // from a mismatched logging backend, an OOM while formatting. Such a
        // pair is reported as CREATE_UNCONFIRMED and is recoverable from no
        // backup but its own (D123) — the next backfill of the selection makes
        // a *second* copy of the record.
        recorder.created(created);
        // The one irreversible thing this platform does. A pair is permanent
        // (F13) and `entity_pair` is the only record of it — and until this
        // line the act left no trace in the log at all: a flow pointed at a
        // system that already held the records made a second copy of every one
        // of them, without a single line naming any of them.
        //
        // DEBUG because a backfill does this once per record and may do it a
        // hundred thousand times; the batch's own INFO summary is what an
        // operator reads in ordinary operation, and this is what they turn on
        // when the question is *which* records. The draft's values are
        // deliberately not in it: a canonical value is business data, and a
        // log line is not where D91's boundary should have to be re-argued.
        LOG.debug("Flow {} selection {}: created '{}' on side {} as the counterpart of '{}' on side {}",
                record.flowId(), record.selection(), created, targetSide,
                record.entity().id(), record.side());
        metrics.write(record.flowId(), record.selection());

        if (history.isEmpty()) {
            // Either a source that keeps no history, or one that keeps history
            // for an entity it happens to have none for. Still an entity to
            // create; nothing to replay (D88).
            // The snapshot is what the draft carried, not the source's whole
            // canon (IL-22): a value that did not resolve on write never
            // reached the target, and standing in the snapshot it would make
            // the source read as unmoved once the dictionary is corrected.
            CanonComputation carried = carriedTo(record, target, created, mapping.side(targetSide),
                    targetUsers, targetEnums, canon.without(draft.holes()), draft.holes());
            return CreatedCounterpart.complete(
                    created, canonEntity(record, record.entity().updatedAt(), carried));
        }
        return replay(record, mapping, targetSide, source, target, history, created,
                canon.without(draft.holes()), draft.holes(),
                sourceUsers, targetUsers, sourceEnums, targetEnums,
                site.withCounterpart(created), lockedContext);
    }

    /**
     * The state a snapshot is built from (D87), and the links that state names.
     *
     * <p>The two are separate on purpose. The fields were written to the
     * counterpart by the create this state describes; the links were not — an
     * entity is created without them and they are attached by a later phase
     * (D29, D31) — so a snapshot built from the fields describes what was
     * applied, while the links travel on to the phase that will apply them.
     */
    private static CanonEntity canonEntity(LoadedRecord record, Instant updatedAt, CanonComputation state) {
        return new CanonEntity(
                record.entity().id(), record.selection(), updatedAt, false,
                state.links(), state.values(), CANON_VERSION);
    }

    /**
     * Creation as the source system recorded it happening: the first revision
     * creates the counterpart, and every later one is applied as an update of
     * its own, in the order the history returned them (D84, F17).
     *
     * <p>Creating straight at the latest revision is what this exists to avoid.
     * It would discard the history the steady-state extension builds on, and —
     * for a target whose status model requires passing through intermediate
     * statuses — would not even be a legal write.
     *
     * <p>Progress is recorded after each applied revision, not at the end: what
     * an interruption must not cost is the writes already made to the external
     * system, which no rollback can take back.
     *
     * <p>Bounded by the batch's revision budget. An entity whose history is
     * deeper than that has its remaining revisions applied by the resume pass
     * of a later batch: a replay is resumable by construction (D86), and one
     * entity holding the flow's advisory lock for a thousand synchronous writes
     * is the poll-cycle starvation §7.7 and D34 forbid.
     */
    private CreatedCounterpart replay(
            LoadedRecord record,
            SelectionMapping mapping,
            SideLabel targetSide,
            Connector source,
            Connector target,
            List<RevisionRef> history,
            String counterpartId,
            CanonComputation applied,
            Set<String> holes,
            UserIdentityResolver sourceUsers,
            UserIdentityResolver targetUsers,
            EnumDictionary sourceEnums,
            EnumDictionary targetEnums,
            Site site,
            DSLContext lockedContext) {

        SideMapping sourceMapping = mapping.side(record.side());
        SideMapping targetMapping = mapping.side(targetSide);
        String sourceId = record.entity().id();

        RevisionRef first = history.get(0);
        replayProgress.applied(lockedContext, record.flowId(), record.selection(), sourceId, first.revision());

        List<RevisionRef> rest = history.subList(1, history.size());
        int stopAfter = Math.min(rest.size(), revisionsPerBatch - 1);
        RevisionRef last = first;
        // The walk is the component's and the writes are this method's: each
        // step is computed only when it is asked for, so a patch reaches the
        // receiving system before the next revision is read and a refusal
        // part-way through leaves what was already written where it is.
        Iterator<RevisionReplay.Step> steps = replayOf(sourceId, source, sourceMapping, targetMapping,
                sourceUsers, targetUsers, sourceEnums, targetEnums)
                .from(applied, rest.subList(0, stopAfter));
        while (steps.hasNext()) {
            RevisionReplay.Step step = steps.next();
            reportAll(record, step.state().computations(), record.side(), site);
            reportAll(record, step.patch().computations(), targetSide, site);
            step.patch().patch().ifPresent(patch -> {
                target.update(counterpartId, patch);
                metrics.write(record.flowId(), record.selection());
            });
            replayProgress.applied(
                    lockedContext, record.flowId(), record.selection(), sourceId, step.revision().revision());
            applied = step.carried();
            holes = step.patch().holes();
            last = step.revision();
        }

        // The state of the last revision that was actually applied — not of the
        // record the load read, which is ahead of it whenever a replay stopped
        // short, and never of an intermediate revision (D87) — less what no
        // write carried (IL-22).
        if (stopAfter < rest.size()) {
            // Yielded at the batch's revision budget. The pair stays PENDING and
            // the resume pass finishes it, rather than this one entity holding
            // the flow's lock for as many writes as it has history (D34). No
            // read of the target for the gaps: this state is not stored, and
            // the resume starts from an empty base that recomputes them.
            LOG.info("Replay of {} yielded after {} revisions with {} left; the resume pass continues it",
                    sourceId, stopAfter + 1, rest.size() - stopAfter);
            return CreatedCounterpart.partial(counterpartId, canonEntity(record, last.changedAt(), applied));
        }
        CanonComputation carried = carriedTo(record, target, counterpartId, targetMapping,
                targetUsers, targetEnums, applied, holes);
        replayProgress.creationComplete(lockedContext, record.flowId(), record.selection(), sourceId);
        return CreatedCounterpart.complete(counterpartId, canonEntity(record, last.changedAt(), carried));
    }

    /**
     * Applies what is left of an entity's history to a counterpart that already
     * exists, starting after the revision last recorded as applied (D86).
     *
     * <p>The anchor is handed to {@code listRevisions} as {@code sinceRevision}.
     * A connector that filters server-side returns only what follows it; one
     * that cannot returns the whole history, and the anchor's position in it is
     * what the core truncates by (D110). A connector that holds the anchor no
     * longer fails the call, which is what stops a resumed replay from silently
     * restarting or jumping ahead.
     *
     * <p>Bounded by the same revision budget a first replay is, and finishes
     * the pair's creation only when the history runs out — a resume that
     * yielded early is picked up by the next batch's pass.
     *
     * @return how many revisions this call applied, the state they left the
     *         counterpart in, and whether the history is now exhausted
     */
    public ResumedReplay resumeFrom(
            UUID flowId,
            String selection,
            UUID pairId,
            SideLabel sourceSide,
            String sourceId,
            String counterpartId,
            String lastApplied,
            DSLContext lockedContext) {

        Site site = new Site(pairId, counterpartId, lockedContext);

        JsonNode document = configs.find(lockedContext, flowId)
                .orElseThrow(() -> new IllegalStateException("Flow " + flowId + " lost its configuration mid-load"))
                .document();
        FlowConfigEnvelope envelope = FlowConfigEnvelope.of(document);
        SelectionMapping mapping = SelectionMapping.of(envelope, selection);
        SideMapping sourceMapping = mapping.side(sourceSide);
        SideMapping targetMapping = mapping.side(sourceSide.other());
        Connector source = connectors.forSide(envelope, sourceSide);
        Connector target = connectors.forSide(envelope, sourceSide.other());
        UserIdentityResolver sourceUsers = users.forSide(lockedContext, envelope, sourceSide);
        UserIdentityResolver targetUsers = users.forSide(lockedContext, envelope, sourceSide.other());
        EnumDictionary sourceEnums = dictionaries.forSide(lockedContext, envelope, sourceSide);
        EnumDictionary targetEnums = dictionaries.forSide(lockedContext, envelope, sourceSide.other());

        RevisionReplay replay = replayOf(sourceId, source, sourceMapping, targetMapping,
                sourceUsers, targetUsers, sourceEnums, targetEnums);
        List<RevisionRef> remaining = replay.historyAfter(lastApplied);
        LoadedRecord subject = new LoadedRecord(flowId, selection, sourceSide,
                source.getAtRevision(sourceId, lastApplied));
        // From an empty base and not from the source at the last applied
        // revision (IL-22.6): that state does not say which of its fields the
        // target received, and a value that did not resolve on write would be
        // taken for delivered. The first patch carries the next revision whole
        // — by content exactly that revision (D84), and rewriting a value the
        // target already holds is idempotent.
        CanonComputation applied = new CanonComputation(Map.of(), Map.of(), List.of());
        Set<String> holes = Set.of();
        Instant at = subject.entity().updatedAt();
        if (remaining.isEmpty()) {
            // Nothing left to apply — the node stopped after the last revision's
            // progress committed and before the creation was completed. The
            // anchor's state does not say which of its fields went either, so it
            // is rewritten whole from the same empty base, by the same rule: a
            // gap of that write is a gap of the snapshot, and a value that has
            // resolved since goes now rather than being taken for delivered.
            CanonComputation anchor = canonOf(
                    subject, subject.entity(), sourceMapping, sourceUsers, sourceEnums, site);
            PatchComputation rewrite = computer.patchOf(
                    targetMapping, applied.values(), anchor.values(), targetUsers, targetEnums);
            reportAll(subject, rewrite.computations(), sourceSide.other(), site);
            rewrite.patch().ifPresent(patch -> {
                target.update(counterpartId, patch);
                metrics.write(flowId, selection);
            });
            holes = rewrite.holes();
            applied = anchor.without(holes);
        }

        int stopAfter = Math.min(remaining.size(), revisionsPerBatch);
        int count = 0;
        Iterator<RevisionReplay.Step> steps = replay.from(applied, remaining.subList(0, stopAfter));
        while (steps.hasNext()) {
            RevisionReplay.Step step = steps.next();
            reportAll(subject, step.state().computations(), sourceSide, site);
            reportAll(subject, step.patch().computations(), sourceSide.other(), site);
            step.patch().patch().ifPresent(patch -> {
                target.update(counterpartId, patch);
                metrics.write(flowId, selection);
            });
            replayProgress.applied(lockedContext, flowId, selection, sourceId, step.revision().revision());
            applied = step.carried();
            holes = step.patch().holes();
            at = step.revision().changedAt();
            count++;
        }

        if (stopAfter < remaining.size()) {
            LOG.info("Resumed replay of {} yielded after {} revisions with {} left",
                    sourceId, count, remaining.size() - stopAfter);
            return new ResumedReplay(count, canonEntity(subject, at, applied), false);
        }
        CanonComputation carried = carriedTo(subject, target, counterpartId, targetMapping,
                targetUsers, targetEnums, applied, holes);
        replayProgress.creationComplete(lockedContext, flowId, selection, sourceId);
        return new ResumedReplay(count, canonEntity(subject, at, carried), true);
    }

    /**
     * The replay of one entity's history through this flow's mapping.
     *
     * <p>The connector is adapted to {@link RevisionSource}, which offers the
     * two reads a replay makes and no write at all — the same component walks
     * this history for a dry run, outside any tick, and must not be able to
     * write there either (IL-19.2).
     */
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
     * One state of the record in canonical terms, through the side's own read
     * expressions — fields and links kept apart, because they are written to
     * the counterpart at different moments (D29, D31).
     *
     * <p>A link's targets are ids of the system this state was read from. They
     * stay that way here: translating them into the counterpart's ids needs the
     * pairs of the records they name, which is what the attachment phase does
     * once those records have been loaded.
     */
    private CanonComputation canonOf(
            LoadedRecord record,
            ExternalEntity state,
            SideMapping source,
            UserIdentityResolver sourceUsers,
            EnumDictionary sourceEnums,
            Site site) {

        CanonComputation computed = computer.canonOf(source, state, sourceUsers, sourceEnums);
        // The record as it was read: a $resolveUser that found no identity for a
        // login failed on the value in *this* side's record, and that is where an
        // operator has to go and correct it.
        reportAll(record, computed.computations(), record.side(), site);
        return computed;
    }

    /**
     * The draft the counterpart is created from — every field of that side that
     * has a write channel and a canonical value to write (D118).
     */
    private DraftComputation draftOf(
            LoadedRecord record,
            CanonComputation state,
            SideMapping target,
            UserIdentityResolver targetUsers,
            EnumDictionary targetEnums,
            Site site) {

        DraftComputation computed =
                computer.draftOf(target, record.selection(), state, targetUsers, targetEnums);
        reportAll(record, computed.computations(), record.side().other(), site);
        return computed;
    }

    /**
     * The state a pair's first snapshot is built from, once creation is
     * finished: what went to the target, and — for each field that did not
     * because its value did not resolve on write — what the target holds for it
     * instead, read back once by the id {@code create} returned (IL-22, the form
     * of APL-6.1). A gap the target does not read stays out of the snapshot
     * (APL-1.4), and with no gap the target reads, nothing is read at all.
     *
     * <p><b>Nothing leaves this method.</b> The create has been issued and its
     * id recorded, so an exception reaching {@code LoadMatcher} from here would
     * be read as a creation that may be retried — and the pair would get a
     * second counterpart (F13, D149). Whatever the read answers short of a
     * record, the gaps are simply left out and the pair goes on as usual; a
     * value the target set by default then reads, after the dictionary is
     * corrected, as both sides having moved — visible, where the alternative is
     * a duplicate nobody can undo.
     *
     * @param carried the state less its gaps — what the draft and any replayed
     *                patches actually wrote
     */
    private CanonComputation carriedTo(
            LoadedRecord record,
            Connector target,
            String counterpartId,
            SideMapping targetMapping,
            UserIdentityResolver targetUsers,
            EnumDictionary targetEnums,
            CanonComputation carried,
            Set<String> holes) {

        Set<String> readable = new LinkedHashSet<>();
        holes.stream().filter(targetMapping::reads).forEach(readable::add);
        if (readable.isEmpty()) {
            return carried;
        }
        Optional<ExternalEntity> there;
        CanonComputation read;
        try {
            there = target.get(counterpartId);
            read = there.isEmpty() ? null : computer.canonOf(targetMapping, there.get(), targetUsers, targetEnums);
        } catch (RuntimeException e) {
            // The type and never the message: a connector's message carries
            // what the server said (LogLinesCarryNoExceptionMessageTest).
            LOG.warn("Flow {} selection {}: reading '{}' back after its creation failed ({});"
                            + " fields {} are left out of its first snapshot",
                    record.flowId(), record.selection(), counterpartId, e.getClass().getSimpleName(), readable);
            return carried;
        }
        if (read == null) {
            // A replica catching up, or a refusal misread as absence (APL-6.5):
            // nothing it says is evidence about the gaps.
            LOG.warn("Flow {} selection {}: '{}' read back as absent straight after its creation;"
                            + " fields {} are left out of its first snapshot",
                    record.flowId(), record.selection(), counterpartId, readable);
            return carried;
        }
        Map<String, JsonNode> values = new LinkedHashMap<>(carried.values());
        for (String field : readable) {
            JsonNode value = read.values().get(field);
            if (value != null) {
                values.put(field, value);
            }
        }
        return new CanonComputation(values, carried.links(), carried.computations());
    }

    /**
     * Turns what the mapping computed into what the platform does about it: an
     * incident is filed, a deferral is logged, and everything the component
     * declined to evaluate — a link, a field with no value, a field that did not
     * change — is nothing this path acts on.
     *
     * <p>The positions the component now returns alongside each outcome are read
     * by nobody here, deliberately (IL-19.3): they exist for a reader that works
     * outside a tick, and the transfer's behavior does not depend on them.
     */
    private void reportAll(
            LoadedRecord record, List<FieldComputation> computations, SideLabel side, Site site) {

        for (FieldComputation computation : computations) {
            if (!(computation instanceof FieldComputation.Evaluated evaluated)) {
                continue;
            }
            switch (evaluated.outcome()) {
                case MappingOutcome.Resolved ignored -> { }
                case MappingOutcome.Absent ignored -> {
                    // The field is not in this record (D10) — deliberately not
                    // propagated, and not an error either.
                }
                case MappingOutcome.Incident incident ->
                        report(record, computation.field(), incident, side, site);
                case MappingOutcome.Deferred deferred -> LOG.debug(
                        "Field '{}' of {} defers on {}; a create carries no lookups (D118)",
                        computation.field().canonField(), record.entity().id(), deferred.reason());
            }
        }
    }

    /**
     * Where a mapping's own incident becomes a stored one (OPS-6).
     *
     * <p>The classifier is the mapping's, and the code an {@code onUnmapped}
     * policy declares is an operator's text: nothing constrains that key to the
     * vocabulary, so it can name a code nothing knows. Such a code is carried in
     * the detail as what the document said and the row is filed under the kind's
     * own default, rather than failing the write and taking the whole batch with
     * it — a report that cannot be filed must not become a second, worse
     * failure.
     *
     * <p>Assembled through {@link IncidentDetail#forMappedField}, which is what
     * keeps a declared code from turning a report into a second, worse failure:
     * a code naming a real classifier that does not admit {@code canonField} or
     * {@code nativeField} — {@code MATCH_AMBIGUOUS}, {@code RATE_LIMITED} and
     * five more — would otherwise raise out of {@code canonOf}/{@code draftOf}
     * and out of {@code create} as a {@code CounterpartNotAttemptedException},
     * leaving the record permanently untransferred with no incident to say
     * why. It is the same assembly the applying half uses, and it is shared
     * rather than repeated because what it encodes is OPS-5's fallback rule: two
     * copies of it drift into two classifiers for one cause without failing
     * anything.
     *
     * @param side the side the cause is <em>about</em>, which is not derivable
     *             there: both directions pass through it, and a read that failed
     *             ({@code canonOf}) is about the side the record came from while
     *             a write that failed ({@code draftOf}, {@code patchOf}) is
     *             about the side being written. Derived one way for both, half
     *             the incidents send an operator to the other system to look for
     *             a value that only exists in this one
     */
    private void report(
            LoadedRecord record,
            MappedField field,
            MappingOutcome.Incident incident,
            SideLabel side,
            Site site) {

        incidents.raise(site.lockedContext(), RaisedIncident.onPair(
                record.flowId(), record.selection(), site.pairId(), record.side(),
                record.entity().id(), site.counterpartId(),
                IncidentDetail.forMappedField(field, side, incident)));
    }

    /**
     * What one call of this creator is reporting <em>about</em>: the pair, the
     * counterpart if one exists yet, and the connection the flow's lock is held
     * on (D34).
     *
     * <p>One parameter rather than three, threaded through the mapping passes
     * that can raise. Those passes exist to turn a record into a draft or a
     * patch; giving each of them three more arguments about incident reporting
     * would make the reporting look like part of the mapping.
     */
    private record Site(UUID pairId, String counterpartId, DSLContext lockedContext) {

        /**
         * The same site, now that the counterpart exists: everything raised
         * during a replay names the record an operator would go and look at,
         * which is the created one and not only the source it came from.
         */
        Site withCounterpart(String counterpartId) {
            return new Site(pairId, counterpartId, lockedContext);
        }
    }
}
