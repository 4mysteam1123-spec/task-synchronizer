package org.tasksyncronizer.core.initialload;

import com.fasterxml.jackson.databind.JsonNode;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tasksyncronizer.core.canon.EntityPairSnapshot;
import org.tasksyncronizer.core.canon.EntityPairSnapshotRepository;
import org.tasksyncronizer.core.canon.SnapshotLinks;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.CreateRefusedException;
import org.tasksyncronizer.core.connector.CredentialRefusedException;
import org.tasksyncronizer.core.connector.FieldRefusedException;
import org.tasksyncronizer.core.connector.PermissionDeniedException;
import org.tasksyncronizer.core.flowconfig.Direction;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.attachments.AttachmentIntake;
import org.tasksyncronizer.core.links.PendingLinks;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.mapping.SelectionMapping;
import org.tasksyncronizer.core.mapping.EnumMappings;
import org.tasksyncronizer.core.mapping.ResolutionContext;
import org.tasksyncronizer.core.mapping.SkipDecision;
import org.tasksyncronizer.core.mapping.UserIdentityResolver;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairIdentity;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.FormerExternalId;
import org.tasksyncronizer.core.pair.FormerExternalIdRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.mapping.MappingOutcome;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.IncidentDetail;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
import org.tasksyncronizer.core.pair.PairState;
import org.tasksyncronizer.core.pair.SkipGate;
import org.tasksyncronizer.core.pair.SkipGateOutcome;
import org.tasksyncronizer.core.pair.SkipReevaluationOutcome;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * What a batch does with each record it read: recognize the counterpart its
 * {@code entity_pair} row names, or create one where no row names it (IL-18,
 * D123).
 *
 * <p><b>The pair row is the only place a counterpart is looked for.</b> The
 * receiving system is never read to find one — not by enumeration, not by a
 * read by id, not by a search over a field's value — so a source record with no
 * row is unmatched, full stop.
 *
 * <p><b>The pair is written before the counterpart is created.</b> An external
 * {@code create} is not covered by the batch's transaction, so exactly one of
 * the two orderings is crash-safe: creating first leaves, for an instant, an
 * entity in the target system that no row names — and the resumed batch, seeing
 * an unmatched record, creates it again. Reserving first leaves a pair naming a
 * counterpart that may or may not exist, which is a recorded uncertainty the
 * resume path can act on.
 */
public final class LoadMatcher implements LoadedRecordSink {

    private static final Logger LOG = LoggerFactory.getLogger(LoadMatcher.class);

    /**
     * A skip rule decides on the record as the external system holds it: its
     * condition is written against native values, and resolving a user or an
     * enum first would have it match a translation of the record instead of the
     * record (D104, D106).
     *
     * <p>Built per record and deliberately <b>not</b> a constant. A context
     * carries the address of the field being evaluated, which is a slot written
     * before each evaluation — one instance shared by every thread and every
     * db-scheduler worker of this node would let one record's address be read by
     * another record's expression. Today the only thing written into it here is
     * the clearing {@code SkipRules.decide} performs, so a shared instance would
     * be harmless; it would stop being harmless the first time this instance
     * reached a field evaluation, silently and on live data. The allocation is
     * one object per record considered.
     */
    private static ResolutionContext noResolution() {
        return ResolutionContext.of(
                EnumMappings.empty(), UserIdentityResolver.empty(),
                CrossFlowValueSource.noSubscriptions());
    }

    private final FlowConfigRepository configs;
    private final PairLifecycle lifecycle;
    private final EntityPairRepository pairs;
    private final CounterpartCreator creator;
    private final IncidentIntake incidents;
    private final SkipGate skipGate;
    private final LoadedLinks links;
    private final AttachmentIntake attachments;
    /**
     * What tells a re-creation from a creation (IL-23, RST-9): a pair loses a
     * number on a side only by being rebound for a restore, and the rebinding
     * journals it.
     */
    private final FormerExternalIdRepository formerIds = new FormerExternalIdRepository();

    public LoadMatcher(
            FlowConfigRepository configs,
            PairLifecycle lifecycle,
            EntityPairRepository pairs,
            CounterpartCreator creator,
            IncidentIntake incidents) {
        this(configs, lifecycle, pairs, creator, incidents, LoadedLinks.none());
    }

    /**
     * @param links what an entity was created without, and which records have
     *              become linkable — the load's half of the two-pass creation
     *              of D29
     */
    public LoadMatcher(
            FlowConfigRepository configs,
            PairLifecycle lifecycle,
            EntityPairRepository pairs,
            CounterpartCreator creator,
            IncidentIntake incidents,
            LoadedLinks links) {
        this(configs, lifecycle, pairs, creator, incidents, links, AttachmentIntake.none());
    }

    /**
     * @param attachments where the references this record carries are recorded
     *                    (IL-20). The load reads the record whole and canonizes
     *                    it, so the references are already in hand; a second
     *                    read for them would be a second read of the same thing,
     *                    which D28 forbids even for resumption. The bytes are
     *                    not this pass's work and never will be — the attachment
     *                    job carries them, and a phase here would be a phase
     *                    waiting for nothing in particular
     */
    public LoadMatcher(
            FlowConfigRepository configs,
            PairLifecycle lifecycle,
            EntityPairRepository pairs,
            CounterpartCreator creator,
            IncidentIntake incidents,
            LoadedLinks links,
            AttachmentIntake attachments) {
        this.links = Objects.requireNonNull(links, "links");
        this.attachments = Objects.requireNonNull(attachments, "attachments");
        this.skipGate = new SkipGate(Objects.requireNonNull(lifecycle, "lifecycle"));
        this.configs = Objects.requireNonNull(configs, "configs");
        this.lifecycle = Objects.requireNonNull(lifecycle, "lifecycle");
        this.pairs = Objects.requireNonNull(pairs, "pairs");
        this.creator = Objects.requireNonNull(creator, "creator");
        this.incidents = Objects.requireNonNull(incidents, "incidents");
    }

    @Override
    public boolean accept(LoadedRecord record, DSLContext lockedContext) {
        Optional<EntityPair> existing = pairs.findBySideId(
                lockedContext, record.flowId(), record.selection(), record.side(), record.entity().id());
        if (existing.isPresent()) {
            return acceptPaired(record, existing.get(), lockedContext);
        }

        // No row names this record, so it has no counterpart — and there is
        // nowhere else to look for one (IL-18.2).
        return create(record, envelopeOf(record, lockedContext), lockedContext);
    }

    /**
     * The one door for a record whose pair already exists (IL-8, D135) —
     * decided by the pair and never by who brought the record: a page re-read
     * after an interruption, the poll tick's overlap window, an owed re-read,
     * the D69 sweep, or the pass creating permitted pairs.
     *
     * <ul>
     *   <li>a pair naming its counterpart was handled — doing it again is what
     *       D4's idempotency forbids;
     *   <li>{@code SKIPPED} — the rule is judged again on this record (PAIR-7's
     *       first trigger), and a released pair is created in this delivery;
     *   <li>{@code PENDING} with the permit — no {@code create} that could have
     *       written was issued, so it is created onto the reservation;
     *   <li>{@code PENDING} without it — a {@code create} was issued and its
     *       outcome is unknown: {@code CREATE_UNCONFIRMED}, and no second one.
     * </ul>
     */
    private boolean acceptPaired(LoadedRecord record, EntityPair pair, DSLContext lockedContext) {
        boolean namesCounterpart = pair.identity().idOn(record.side().other()) != null;
        if (!namesCounterpart && pair.state() == PairState.SKIPPED) {
            return reconsiderSkipped(record, pair, lockedContext);
        }
        if (!namesCounterpart && pair.state() == PairState.PENDING) {
            if (pairs.createPermittedAt(lockedContext, pair.id()).isPresent()) {
                return createOnto(record, envelopeOf(record, lockedContext), pair, true, lockedContext);
            }
            reportUnconfirmed(record, pair, lockedContext);
            return false;
        }
        // The one thing that is re-issued. Recording the pair and ending the
        // waits that named this record are two commits on an autocommit
        // connection, so an interruption between them leaves waits recorded
        // for a record that has since arrived — and D28 forbids re-probing, so
        // nothing would ever notice. Every pair waiting on it would sit until
        // the deferred-work TTL moved it to ERROR with a D30 alert about a
        // dependency that is in fact there. Ending a wait is idempotent, so
        // re-issuing it costs one update of nothing on the ordinary path.
        announceLoaded(record, pair, lockedContext);
        return false;
    }

    /**
     * PAIR-7's first trigger: a suppressed pair's record arrived, so its rule
     * is judged again against it — the same decision a creation takes, over
     * the record as the external system holds it. Released, the pair carries
     * the permit and is created in the same delivery; still suppressed, it
     * stays, and records the version it was judged under only where that
     * differs from the one it carries (the overlap window re-delivers such a
     * record every cycle, and a write per cycle would say nothing new).
     */
    private boolean reconsiderSkipped(LoadedRecord record, EntityPair pair, DSLContext lockedContext) {
        FlowConfigEnvelope envelope = envelopeOf(record, lockedContext);
        long configVersion = configs.versionOf(lockedContext, record.flowId()).orElse(0L);
        SelectionMapping mapping = SelectionMapping.of(envelope, record.selection());
        SkipDecision decision = mapping.skipRules()
                .decide(record.entity().nativePayload(), envelope.directionFrom(record.side()), noResolution());
        if (decision.suppressed() && Long.valueOf(configVersion).equals(pair.skipConfigVersion())) {
            return false;
        }
        SkipReevaluationOutcome outcome = skipGate.reevaluate(lockedContext, pair, decision, configVersion);
        report(outcome.incidents(), pair, record, lockedContext);
        if (outcome.stillSuppressed()) {
            return false;
        }
        return issue(record, outcome.pair(), mapping, true, lockedContext);
    }

    private FlowConfigEnvelope envelopeOf(LoadedRecord record, DSLContext lockedContext) {
        JsonNode document = configs.find(lockedContext, record.flowId())
                .orElseThrow(() -> new IllegalStateException(
                        "Flow " + record.flowId() + " lost its configuration mid-load"))
                .document();
        return FlowConfigEnvelope.of(document);
    }

    /**
     * Ends the waits this record's pair satisfies, if it satisfies any yet.
     *
     * <p>A pair naming no counterpart names nothing a link can point at, and a
     * pair parked in {@code SKIPPED} names none on purpose: in both cases the
     * waiting pairs are still waiting, and resolving their dependency would
     * resume them into writing a link to an entity that does not exist.
     */
    private void announceLoaded(LoadedRecord record, EntityPair pair, DSLContext lockedContext) {
        if (pair.identity().idOn(record.side().other()) == null) {
            return;
        }
        links.recordLoaded(lockedContext, record.flowId(), record.side(), record.entity().id());
    }

    /**
     * A pair in {@code PENDING} that names no counterpart and carries no permit
     * is a creation whose {@code create} was issued — the permit is taken away
     * before it, and nothing else takes it — and whose outcome is unknown: the
     * counterpart may exist under an id nothing here knows (IL-8.2, PAIR-25).
     *
     * <p>Reported rather than reconciled, and reported <em>immediately</em>:
     * the contract offers no way to ask the target system "which record did you
     * create for this", and searching the receiving system for the created
     * entity went with matching (IL-18) — so there is nothing to attempt before
     * raising. A retry would be a coin flip between a duplicate and a correct
     * guess, and the whole point of writing the pair first was to make this case
     * visible instead of invisible.
     *
     * <p>The message says what is true by construction and nothing else: that
     * a {@code create} was issued. It used to speak of an interrupted batch,
     * which the poll tick has none of. Rewording it splits the cause's
     * fingerprint, which {@code docs/deployment.md} says under <i>Upgrading</i>.
     */
    private void reportUnconfirmed(LoadedRecord record, EntityPair pair, DSLContext lockedContext) {
        incidents.raise(lockedContext, RaisedIncident.onPair(
                record.flowId(), record.selection(), pair.id(), record.side(), record.entity().id(),
                null,
                IncidentDetail.of(IncidentClassifier.CREATE_UNCONFIRMED, java.util.Map.of(
                        "side", record.side().name(),
                        "message", "a create was issued for this record's counterpart and its outcome is"
                                + " unknown: the counterpart may exist in the target system under an id"
                                + " nothing here records. Look for it there before deciding anything; the"
                                + " platform will not create it again"))));
    }

    /**
     * Reserves the pair, asks whether this creation is suppressed at all,
     * takes the permit away, creates the counterpart, records what it turned
     * out to be, and snapshots what was applied — in that order, and never the
     * reverse.
     *
     * <p>The skip decision is taken after the pair exists because that is what
     * {@code SKIPPED} is a state <em>of</em>: a suppressed creation leaves a
     * pair parked on a rule, which returns to {@code PENDING} by itself when
     * the rule stops matching (D12, D106).
     */
    private boolean create(
            LoadedRecord record, FlowConfigEnvelope envelope, DSLContext lockedContext) {

        EntityPair reserved = lifecycle.createPending(lockedContext, identityOf(record));
        return createOnto(record, envelope, reserved, false, lockedContext);
    }

    /**
     * @param onExistingReservation whether the reservation predates this
     *        delivery — a permitted pair met by the door or the pass (IL-8,
     *        IL-21). Such a pair is owed this record, so an outcome that wrote
     *        nothing keeps it and gives its permit back rather than releasing
     *        it, and an outcome nobody named is reported here rather than left
     *        for a page re-read that may never come.
     */
    private boolean createOnto(
            LoadedRecord record, FlowConfigEnvelope envelope, EntityPair reserved,
            boolean onExistingReservation, DSLContext lockedContext) {

        Direction direction = envelope.directionFrom(record.side());
        long configVersion = configs.versionOf(lockedContext, record.flowId()).orElse(0L);
        SelectionMapping mapping = SelectionMapping.of(envelope, record.selection());
        SkipDecision decision = mapping.skipRules()
                .decide(record.entity().nativePayload(), direction, noResolution());
        SkipGateOutcome gated = skipGate.act(lockedContext, reserved, direction, decision, configVersion);
        report(gated.incidents(), reserved, record, lockedContext);
        if (gated.suppressed()) {
            // Parked in SKIPPED with the permit still on it: no create was
            // issued, which is exactly what the permit says (PAIR-25).
            return false;
        }
        return issue(record, reserved, mapping, onExistingReservation, lockedContext);
    }

    /**
     * Takes the permit away and issues the {@code create} — in that order, the
     * first a commit of its own (PAIR-25, IL-8): an interruption before it
     * leaves the permit and the creation is safely issued again, one after it
     * leaves the uncertainty of IL-8.2. Never inside a unit of work with what
     * follows the call, whose rollback would hand the permit back to a pair
     * whose creation may have written.
     */
    private boolean issue(
            LoadedRecord record, EntityPair reserved, SelectionMapping mapping,
            boolean onExistingReservation, DSLContext lockedContext) {

        // Asked only of a reservation that predates this delivery: a fresh one
        // is born by this very call and cannot be a restore, and asking every
        // record of a backfill would be a read per record for nothing.
        Optional<FormerExternalId> restoring = onExistingReservation
                ? formerIds.latestOf(lockedContext, reserved.id(), record.side().other())
                : Optional.empty();
        lifecycle.consumeCreatePermit(lockedContext, reserved.id());
        Optional<CreatedCounterpart> attempted =
                createCounterpart(record, reserved, onExistingReservation, restoring, lockedContext);
        if (attempted.isEmpty()) {
            // Refused by name — the pair is in ERROR, permitted, with its
            // incident (IL-8.5) — or, on a kept reservation, an outcome nobody
            // named, already reported. Either way nothing is to be finished.
            return false;
        }
        CreatedCounterpart created = attempted.get();
        // Linkable from the moment the counterpart's id is on the pair, which
        // is before the rest of a deep history has been replayed onto it: what
        // a link needs is an entity to point at, not a finished replay.
        links.recordLoaded(lockedContext, record.flowId(), record.side(), record.entity().id());
        if (!created.complete()) {
            // A replay that yielded at its revision budget. The pair names its
            // counterpart and its progress row says where the history stopped;
            // the resume pass of a later batch finishes both (D84, D86). A write
            // did happen, and the count says so.
            return true;
        }
        finish(record, reserved, created, mapping, lockedContext);
        return true;
    }

    /**
     * Rules that could not be evaluated at all, as stored incidents (PAIR-6.3,
     * OPS-6.1).
     *
     * <p>The gate has carried these on its outcome since it shipped and every
     * caller dropped them, because there was nowhere to put them. The record
     * flows on either way — a rule nobody could evaluate must not filter out
     * the very records it was pointed at — so what is at stake here is only
     * whether anyone learns that the analyst's rule is not in force.
     */
    private void report(
            java.util.List<MappingOutcome.Incident> raised, EntityPair pair, LoadedRecord record,
            DSLContext lockedContext) {

        for (MappingOutcome.Incident incident : raised) {
            // Filed under the same default as every other raiser of a declared
            // code (the link phase's and the suppressed-pair sweep's), and no
            // longer under TRANSFORM_ERROR: one cause reaching two classifiers
            // splits it into two rows in `v_incidents_by_cause`, and
            // TRANSFORM_ERROR in particular is the one code OPS-5 requires to
            // have no raiser — a default onto it silently gave it one.
            incidents.raise(lockedContext, RaisedIncident.onPair(
                    record.flowId(), record.selection(), pair.id(), record.side(),
                    record.entity().id(), pair.identity().idOn(record.side().other()),
                    IncidentDetail.forDeclaredCode(
                            incident.code(),
                            IncidentClassifier.VALUE_NOT_MAPPED,
                            java.util.Map.of(
                                    "side", record.side().name(),
                                    "message", incident.detail()))));
        }
    }

    /**
     * The three writes that close a creation: the pair's first snapshot (D87),
     * its move to {@code SYNCED}, and the links the create left out for the
     * phase that attaches them (D29, D31).
     *
     * <p>One unit of work, because {@code FlowLock} hands a handler a plain
     * connection and three statements on it are three commits. The one that
     * must not come apart is the last: a {@code SYNCED} pair with no
     * {@code link_attachment} row is a pair the resume path reads as finished —
     * matching sees the pair and returns, the attachment phase has no row to
     * find, and completion reports the selection done — so the entity's links
     * are lost for good and nothing anywhere says so.
     *
     * <p><b>A record that named no target gets its links established here, and
     * empty</b> (CANON-10.2). There is no attachment phase run for such a
     * record — nothing to attach — so this is the only moment it can happen,
     * and left {@code NULL} its links would read as "never written": the first
     * link added to it later would have no baseline to differ from and would
     * never travel. A record that <em>did</em> name targets keeps no baseline
     * yet, because none of them has been written; the phase that writes them
     * establishes it out of what it applied.
     */
    private void finish(
            LoadedRecord record, EntityPair reserved, CreatedCounterpart created,
            SelectionMapping mapping, DSLContext lockedContext) {

        PendingLinks pending = new PendingLinks(
                reserved.id(), record.flowId(), record.selection(),
                record.side(), created.applied().links());
        EntityPairSnapshot snapshot = EntityPairSnapshot.of(reserved.id(), created.applied());
        if (pending.namesNoTarget()) {
            snapshot = snapshot.withLinks(SnapshotLinks.of(Map.of()));
        }
        EntityPairSnapshot first = snapshot;
        lockedContext.transaction(configuration -> {
            DSLContext unit = DSL.using(configuration);
            new EntityPairSnapshotRepository(unit).save(first);
            lifecycle.transition(unit, reserved.id(), PairState.SYNCED);
            links.recordPending(unit, pending);
            // In the same unit of work, and that is the requirement (IL-20.1):
            // committed separately, the pair is SYNCED while its attachments
            // are on nobody's books — the attachment job finds no row and
            // reports that there is nothing to carry.
            attachments.record(unit, record.flowId(), reserved.id(), record.side(),
                    created.applied().fields(), mapping);
        });
    }

    /**
     * Runs the creation, with the reserved pair as what the created id is
     * recorded on — the moment the target system returns it, and not after the
     * revisions replayed on top of it (D86).
     *
     * <p>A creation that never reached the target system releases the
     * reservation instead of leaving it. The pair is a record of an uncertainty
     * ("a counterpart may exist under an id nothing knows"), and that record is
     * only true once {@code create} was called: a rate limit, an open circuit
     * (D19) or an unreadable source leaves nothing behind, and a pair kept for
     * it would have the next batch report {@code CREATE_UNCONFIRMED} for an
     * entity that does not exist while the record itself is never loaded again.
     * Released, the failure travels to the batch's retry tiers (D35) and the
     * record is read again like any other.
     *
     * <p><b>Every outcome below is about the {@code create} call, and only
     * while the pair names no counterpart.</b> The creator also replays the
     * source's history onto what it created (D86), so a refusal can arrive
     * after the id is on the pair — a replayed {@code update} the receiving
     * system refused. That says nothing about the create: it travels as it
     * always did, and the resume pass picks the replay up (D84). Classified as
     * a refused creation, it would mark a pair that stands for something.
     */
    private Optional<CreatedCounterpart> createCounterpart(
            LoadedRecord record, EntityPair reserved, boolean onExistingReservation,
            Optional<FormerExternalId> restoring, DSLContext lockedContext) {
        AtomicBoolean recorded = new AtomicBoolean();
        CounterpartRecorder recorder = restoring.isPresent()
                ? id -> {
                    recordRestored(record, reserved, restoring.get(), id, lockedContext);
                    recorded.set(true);
                }
                : id -> {
                    lifecycle.recordCounterpart(lockedContext, reserved.id(), record.side().other(), id);
                    recorded.set(true);
                };
        try {
            // A restored record is created from its surviving side's current
            // state and never by replaying that side's history onto it: the
            // history is not restorable (D77), and replayed as edits on the new
            // record it would show a continuity that is not there (IL-23).
            return Optional.of(restoring.isPresent()
                    ? creator.createFromCurrentState(record, reserved.id(), recorder, lockedContext)
                    : creator.create(record, reserved.id(), recorder, lockedContext));
        } catch (RuntimeException e) {
            if (recorded.get()) {
                throw e;
            }
            return unrecorded(record, reserved, onExistingReservation, e, lockedContext);
        }
    }

    /**
     * The number of a re-created record, and then the incident that says it is
     * new (RST-9.1).
     *
     * <p><b>Here and not at the rebinding</b>: until {@code create} returns
     * there is no new number, and a refused re-creation already has its own
     * incident ({@code CREATE_REFUSED} or {@code CREATE_UNCONFIRMED}). Raised on
     * every restore rather than only on an automatic one, because this is the
     * only place that says the record has a new number and no history.
     *
     * <p><b>Two units of work, the number first.</b> The record already exists
     * in the target system, and nothing that can fail may stand between the
     * {@code create} and the row naming it ({@link LoadCounterpartCreator}) —
     * a raise reads the flow's document and renders its addresses, and a
     * failure there would roll the number back with it, leaving a pair under
     * {@code CREATE_UNCONFIRMED} with no permit, a record nothing names, and no
     * way out but an operator's word (IL-8.2). A report that could not be
     * stored costs the report and is said in the log; its own unit is a
     * savepoint, so a failed statement does not poison whatever encloses it.
     *
     * <p>The detail names the side and the reason and never the number: the
     * numbers are in the row's external-id columns and in the journal, and one
     * in the detail would give every pair a fingerprint of its own (OPS-4,
     * OPS-28).
     */
    private void recordRestored(
            LoadedRecord record, EntityPair reserved, FormerExternalId restoring, String createdId,
            DSLContext lockedContext) {

        SideLabel recreated = record.side().other();
        lifecycle.recordCounterpart(lockedContext, reserved.id(), recreated, createdId);
        try {
            lockedContext.transaction(configuration -> incidents.raise(DSL.using(configuration),
                    RaisedIncident.onPair(
                            record.flowId(), record.selection(), reserved.id(), recreated, createdId,
                            record.entity().id(),
                            IncidentDetail.of(IncidentClassifier.ENTITY_RESTORED, Map.of(
                                    "side", recreated.name(),
                                    "errorType", restoring.reason().errorType())))));
        } catch (RuntimeException e) {
            LOG.warn("Flow {} pair {}: the record was re-created on side {} and its new number recorded,"
                            + " but ENTITY_RESTORED could not be stored; nothing else reports this restore"
                            + " (RST-9)",
                    record.flowId(), reserved.id(), recreated, e);
        }
    }

    /** What a creation that put no counterpart on the pair ended in (IL-8, D149). */
    private Optional<CreatedCounterpart> unrecorded(
            LoadedRecord record, EntityPair reserved, boolean onExistingReservation, RuntimeException failure,
            DSLContext lockedContext) {
        try {
            throw failure;
        } catch (CounterpartNotAttemptedException e) {
            if (onExistingReservation) {
                // Nothing was written, and that is known: the permit taken
                // away before the call goes back, and the pair waits for the
                // pass that creates permitted pairs (PAIR-25.8, IL-21).
                lifecycle.restoreCreatePermit(lockedContext, reserved.id());
                throw e;
            }
            lifecycle.releaseReservation(lockedContext, reserved.id());
            LOG.warn("Nothing was created for '{}' of flow {}; the reservation is released and the "
                    + "record stays unloaded", record.entity().id(), record.flowId(), e);
            throw e;
        } catch (CredentialRefusedException e) {
            // About the account, not the record (IL-8.6): nothing was created,
            // so the reservation goes, and the job's boundary files the refusal
            // against the flow. Parked here instead, every record of the load
            // would get a pair in ERROR of its own, one at a time. A kept
            // reservation is owed this record: it keeps the row and gets its
            // permit back (PAIR-25.8).
            if (onExistingReservation) {
                lifecycle.restoreCreatePermit(lockedContext, reserved.id());
            } else {
                lifecycle.releaseReservation(lockedContext, reserved.id());
            }
            throw e;
        } catch (CreateRefusedException e) {
            refuse(record, reserved, IncidentClassifier.CREATE_REFUSED, Map.of(
                    "errorType", e.getClass().getSimpleName(),
                    "message", "the receiving system did not accept the creation of this record's"
                            + " counterpart and wrote nothing; fix the cause and retry it (IL-21)"),
                    e, lockedContext);
            return Optional.empty();
        } catch (FieldRefusedException e) {
            refuse(record, reserved, IncidentClassifier.FIELD_MISSING, Map.of(
                    "nativeField", e.nativeField(),
                    "errorType", e.getClass().getSimpleName(),
                    "message", "the receiving system refused the creation, naming a field it does not"
                            + " have; the platform reads no schema, so this is where it is found out"),
                    e, lockedContext);
            return Optional.empty();
        } catch (PermissionDeniedException e) {
            refuse(record, reserved, IncidentClassifier.PERMISSION_DENIED, Map.of(
                    "errorType", e.getClass().getSimpleName(),
                    "message", "the integration account may not create this record's counterpart;"
                            + " the right is granted outside the platform (D68)"),
                    e, lockedContext);
            return Optional.empty();
        } catch (RuntimeException e) {
            if (!onExistingReservation) {
                // The pair is left without its permit: the batch falls over
                // once, and the page re-read raises CREATE_UNCONFIRMED (IL-8.2).
                throw e;
            }
            // A create on a kept reservation that ended in an outcome nobody
            // named: it may have written, so the permit stays away and the
            // uncertainty is said out loud now — the pass will not select the
            // pair again, and no page re-read may ever come (PAIR-25.4, IL-21).
            reportUnconfirmed(record, pairs.find(lockedContext, reserved.id()).orElseThrow(), lockedContext);
            LOG.warn("Flow {} selection {}: creating the counterpart of '{}' onto its existing reservation"
                            + " ended in {}, which the connector did not name; it may exist, so it is not"
                            + " created again",
                    record.flowId(), record.selection(), record.entity().id(),
                    e.getClass().getSimpleName(), e);
            return Optional.empty();
        }
    }

    /**
     * A creation the receiving system refused by name (IL-8.5, D149): the pair
     * moves to {@code ERROR} carrying the permit to create again, and the
     * incident is filed against it — one unit of work, because apart they give
     * either a pair a retry returns to the uncertainty of IL-8.2, or a permit
     * on a pair nobody was told about.
     *
     * <p>Caught here rather than let past, for the reason APL-9 gives on the
     * applying path: thrown, the refusal retried the batch, the retry found the
     * pair reserved with no counterpart and raised {@code CREATE_UNCONFIRMED} —
     * the wrong cause — and in the poll tick it stopped detection for the whole
     * unit. The system's own words go to the log and never into the detail
     * (RR-7.4): they would make every record a cause of its own.
     */
    private void refuse(
            LoadedRecord record, EntityPair reserved, IncidentClassifier classifier,
            Map<String, String> fields, ConnectorException refusal, DSLContext lockedContext) {

        Map<String, String> detail = new java.util.LinkedHashMap<>(fields);
        detail.put("side", record.side().other().name());
        lockedContext.transaction(configuration -> {
            DSLContext unit = DSL.using(configuration);
            lifecycle.refuseCreation(unit, reserved.id());
            incidents.raise(unit, RaisedIncident.onPair(
                    record.flowId(), record.selection(), reserved.id(), record.side(),
                    record.entity().id(), null,
                    IncidentDetail.of(classifier, detail)));
        });
        LOG.warn("Flow {} selection {}: side {} refused to create the counterpart of '{}' ({}); the pair"
                        + " waits in ERROR for its cause to be fixed and retried",
                record.flowId(), record.selection(), record.side().other(), record.entity().id(),
                refusal.getClass().getSimpleName(), refusal);
    }

    /**
     * The pair as it is reserved: the source record's side named, the other
     * left null until {@code create} says what it created (IL-8.1).
     */
    private static EntityPairIdentity identityOf(LoadedRecord record) {
        String own = record.side() == SideLabel.A ? record.entity().id() : null;
        String external = record.side() == SideLabel.A ? null : record.entity().id();
        return new EntityPairIdentity(record.flowId(), record.selection(), own, external);
    }
}
