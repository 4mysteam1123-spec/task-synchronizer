package org.tasksyncronizer.core.changeapplication;

import com.fasterxml.jackson.databind.JsonNode;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tasksyncronizer.core.canon.EntityPairSnapshot;
import org.tasksyncronizer.core.canon.EntityPairSnapshotRepository;
import org.tasksyncronizer.core.canon.CanonCodec;
import org.tasksyncronizer.core.connector.CanonFieldChange;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.FieldRefusedException;
import org.tasksyncronizer.core.connector.TransientConnectorException;
import org.tasksyncronizer.core.connector.CredentialRefusedException;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.PermissionDeniedException;
import org.tasksyncronizer.core.connector.TargetMissingException;
import org.tasksyncronizer.core.enumdictionary.EnumDictionaries;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.flowconfig.StoredFlowConfig;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.initialload.LoadedRecord;
import org.tasksyncronizer.core.links.LinkAttachmentRepository;
import org.tasksyncronizer.core.links.LinkOrigin;
import org.tasksyncronizer.core.links.LinkResolver;
import org.tasksyncronizer.core.links.PendingLinks;
import org.tasksyncronizer.core.attachments.AttachmentIntake;
import org.tasksyncronizer.core.links.PendingOperations;
import org.tasksyncronizer.core.mapping.CanonComputation;
import org.tasksyncronizer.core.mapping.CrossFlowValueSource;
import org.tasksyncronizer.core.mapping.EnumDictionary;
import org.tasksyncronizer.core.mapping.FieldComputation;
import org.tasksyncronizer.core.mapping.MappedField;
import org.tasksyncronizer.core.mapping.MappingComputer;
import org.tasksyncronizer.core.mapping.MappingOutcome;
import org.tasksyncronizer.core.mapping.PatchComputation;
import org.tasksyncronizer.core.mapping.SelectionMapping;
import org.tasksyncronizer.core.mapping.SideMapping;
import org.tasksyncronizer.core.mapping.UserIdentityResolver;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.IncidentDetail;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairLifecycle;
import org.tasksyncronizer.core.pair.PairState;
import org.tasksyncronizer.core.pair.RestoreReason;
import org.tasksyncronizer.core.pair.SkipGate;
import org.tasksyncronizer.core.pair.SkipGateOutcome;
import org.tasksyncronizer.core.usermapping.UserIdentityResolvers;

import java.util.ArrayList;
import java.time.Clock;
import java.time.Instant;
import java.util.EnumMap;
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
 * Carries a detected change to the counterpart of a record that already has a
 * pair: field by field against the pair's snapshot, writing what nobody
 * disputes and stopping on what somebody does (APL-1 … APL-6).
 *
 * <p><b>It computes nothing of its own.</b> The canonical state of each side
 * and the patch that carries a change both come from {@link MappingComputer},
 * which is the one path a record takes through a flow's mapping (D135) — the
 * same one the creation path and the dry run take. What is here instead is
 * everything that <em>writes</em>: the external update, the pair's snapshot,
 * its state and the incident.
 *
 * <p><b>Both sides are read, and that is what makes this a three-way
 * comparison.</b> The detecting pass brings one side's record; the counterpart
 * is fetched by id from the other side's connector. Comparing the detected side
 * against the snapshot alone would answer "did this side move", which is the
 * question that cannot tell a one-sided change from a collision. The one thing
 * that answer <em>is</em> good for is deciding whether to make the call at all:
 * a record the detected side has not moved owes nothing in either direction, and
 * the overlap window re-delivers every record edited within Δ on every cycle
 * (F17 has the counterpart's own side polled in its own right).
 *
 * <p><b>What a side does not map is not what a side no longer has.</b> A
 * canonical field outside a side's declared reads is unknown there rather than
 * absent there (APL-1.4), and a field no direction of the flow can carry is
 * outside the comparison altogether, like a link field (APL-1.5). Both are
 * properties of the document rather than of the record, and folded into absence
 * the first one turns every stamp the external system writes on every edit into
 * two sides moving apart.
 *
 * <p><b>Where the snapshot lands, and the one case that has no good answer.</b>
 * A field the tick applied takes its new snapshot value from the receiving
 * system <em>after</em> the write (APL-6.1), because that is what the next
 * cycle will read there and what echo detection compares against (CD-8). Where
 * the receiving side declares no {@code read} for that field there is nothing
 * to read back, and the value that was applied is used instead — the form D87
 * gives the creation path. What neither answer fixes is a mapping that does not
 * round-trip: if the receiving system stores a value that canonizes to
 * something else, the source side stays divergent from the snapshot and this
 * record is written again on every cycle, for ever. It is reported once per
 * flow and field rather than silently, because it is a defect of the mapping
 * and not of the record.
 */
public final class DetectedChangeApplier implements ChangeApplication {

    private static final Logger LOG = LoggerFactory.getLogger(DetectedChangeApplier.class);

    private final Connectors connectors;
    private final EntityPairRepository pairs;
    private final PairLifecycle lifecycle;
    private final SkipGate skipGate;
    private final UserIdentityResolvers users;
    private final EnumDictionaries dictionaries;
    private final MappingComputer computer;
    private final IncidentIntake incidents;
    /**
     * Where a link change is put for the pass that writes it (LINK-24, LINK-25).
     * The applier decides and the pass carries, so that the links a pair is
     * owed have one carrier and one pass whatever put them there.
     */
    private final LinkAttachmentRepository carrier;
    private final LinkResolver links;
    /**
     * The waits a pair carries, for the one thing this half does to them:
     * withdrawing the ones a fresh reading of the record leaves without a
     * subject (LINK-26). Recording a wait stays the pass's — it is the pass
     * that finds out a target has no pair.
     */
    private final PendingOperations waits;
    /** What {@code deletions} answers about a deletion this class has found (DEL-7). */
    private final DeletionTransfer deletions;
    /** Where this tick's reading of a record puts its attachment references (LINK-32). */
    private final AttachmentIntake attachments;
    /**
     * The tie-break this half stops short of, and the journal it owes (CR-7,
     * CR-8). Whether a master is declared is read from the flow's document and
     * never from this being wired — otherwise "the platform resolves conflicts"
     * becomes a property of the build (CR-10).
     */
    private final MasterRule master;
    /**
     * The executor of a restore the master rule decides (CR-5, RST-2). Whether
     * the flow declares one is read from its document through this port, never
     * from this being wired (RST-1).
     */
    private final Restoration restoration;
    /**
     * The decisions an operator took about one pair, carried out here and by
     * the paths the rule's outcomes take (D153, DEC-1). Whether one exists is
     * read from its store per pair, never assumed from this being wired.
     */
    private final OperatorDecisions decisions;
    private final Clock clock;

    /**
     * Which (flow, canonical field) combinations have already been reported as
     * not surviving a round trip. Process-local and bounded by the fields the
     * flows this node serves declare, like the poll cycle's own warn-once sets.
     */
    private final Set<String> warnedAboutRoundTrips = ConcurrentHashMap.newKeySet();

    /**
     * The same, for link fields whose change no direction of this flow can
     * carry (APL-11.2) — bounded by the link fields the flows this node serves
     * declare.
     */
    private final Set<String> warnedAboutUncarriableLinks = ConcurrentHashMap.newKeySet();

    /**
     * Without the deletion transfer — for a deployment that does not carry
     * deletions, which is every one of them until {@code deletions} is wired.
     *
     * <p>An explicit {@link DeletionTransfer#none()} rather than a null, and
     * named at the call site: a record one side no longer serves then leaves
     * its fields outstanding exactly as it did before, which is APL-3.4's
     * behaviour and not an accident of a field nobody set.
     */
    public DetectedChangeApplier(
            Connectors connectors,
            EntityPairRepository pairs,
            PairLifecycle lifecycle,
            UserIdentityResolvers users,
            EnumDictionaries dictionaries,
            CrossFlowValueSource lookups,
            IncidentIntake incidents,
            LinkAttachmentRepository carrier,
            LinkResolver links,
            PendingOperations waits,
            Clock clock) {

        this(connectors, pairs, lifecycle, users, dictionaries, lookups, incidents, carrier, links,
                waits, DeletionTransfer.none(), clock);
    }

    /**
     * @param deletions what this capability cannot answer about a deletion:
     *                  whether this flow carries one at all, and D76's second
     *                  condition (DEL-7, DEL-13)
     */
    public DetectedChangeApplier(
            Connectors connectors,
            EntityPairRepository pairs,
            PairLifecycle lifecycle,
            UserIdentityResolvers users,
            EnumDictionaries dictionaries,
            CrossFlowValueSource lookups,
            IncidentIntake incidents,
            LinkAttachmentRepository carrier,
            LinkResolver links,
            PendingOperations waits,
            DeletionTransfer deletions,
            Clock clock) {

        this(connectors, pairs, lifecycle, users, dictionaries, lookups, incidents, carrier, links,
                waits, deletions, AttachmentIntake.none(), clock);
    }

    /**
     * @param attachments where the references the read side carries are
     *                    recorded (LINK-32). Called with the side this tick
     *                    actually read and before anything is concluded about
     *                    whether the record moved: an attachment added to a
     *                    record moves its change time and so brings it back on
     *                    the poll, but the reference itself takes no part in
     *                    the comparison (APL-12) — so a tick that finds nothing
     *                    else changed would otherwise return with the new
     *                    reference unrecorded, and the attachment would travel
     *                    only if somebody edited the record again
     */
    public DetectedChangeApplier(
            Connectors connectors,
            EntityPairRepository pairs,
            PairLifecycle lifecycle,
            UserIdentityResolvers users,
            EnumDictionaries dictionaries,
            CrossFlowValueSource lookups,
            IncidentIntake incidents,
            LinkAttachmentRepository carrier,
            LinkResolver links,
            PendingOperations waits,
            DeletionTransfer deletions,
            AttachmentIntake attachments,
            Clock clock) {

        this(connectors, pairs, lifecycle, users, dictionaries, lookups, incidents, carrier, links,
                waits, deletions, attachments, MasterRule.none(), clock);
    }

    /**
     * @param master which side this flow declares breaks a tie, and where the
     *               value the tie-break destroys is kept (CR-7, CR-8). A
     *               deployment that wires none gets {@link MasterRule#none()},
     *               under which a divergence of both sides is presented exactly
     *               as it was before {@code conflict-resolution} existed
     */
    public DetectedChangeApplier(
            Connectors connectors,
            EntityPairRepository pairs,
            PairLifecycle lifecycle,
            UserIdentityResolvers users,
            EnumDictionaries dictionaries,
            CrossFlowValueSource lookups,
            IncidentIntake incidents,
            LinkAttachmentRepository carrier,
            LinkResolver links,
            PendingOperations waits,
            DeletionTransfer deletions,
            AttachmentIntake attachments,
            MasterRule master,
            Clock clock) {

        this(connectors, pairs, lifecycle, users, dictionaries, lookups, incidents, carrier, links,
                waits, deletions, attachments, master, Restoration.none(), clock);
    }

    /**
     * @param restoration what re-creates a record the master rule decided to
     *                    restore (RST-2). A deployment that wires none gets
     *                    {@link Restoration#none()}, under which every such
     *                    decision is presented as not enabled
     */
    public DetectedChangeApplier(
            Connectors connectors,
            EntityPairRepository pairs,
            PairLifecycle lifecycle,
            UserIdentityResolvers users,
            EnumDictionaries dictionaries,
            CrossFlowValueSource lookups,
            IncidentIntake incidents,
            LinkAttachmentRepository carrier,
            LinkResolver links,
            PendingOperations waits,
            DeletionTransfer deletions,
            AttachmentIntake attachments,
            MasterRule master,
            Restoration restoration,
            Clock clock) {

        this(connectors, pairs, lifecycle, users, dictionaries, lookups, incidents, carrier, links,
                waits, deletions, attachments, master, restoration, OperatorDecisions.none(), clock);
    }

    /**
     * @param decisions the decisions an operator took about one pair (D153). A
     *                  deployment that wires none gets {@link OperatorDecisions#none()},
     *                  under which every pair behaves exactly as before
     */
    public DetectedChangeApplier(
            Connectors connectors,
            EntityPairRepository pairs,
            PairLifecycle lifecycle,
            UserIdentityResolvers users,
            EnumDictionaries dictionaries,
            CrossFlowValueSource lookups,
            IncidentIntake incidents,
            LinkAttachmentRepository carrier,
            LinkResolver links,
            PendingOperations waits,
            DeletionTransfer deletions,
            AttachmentIntake attachments,
            MasterRule master,
            Restoration restoration,
            OperatorDecisions decisions,
            Clock clock) {

        this.decisions = Objects.requireNonNull(decisions, "decisions");
        this.restoration = Objects.requireNonNull(restoration, "restoration");
        this.master = Objects.requireNonNull(master, "master");
        this.attachments = Objects.requireNonNull(attachments, "attachments");
        this.deletions = Objects.requireNonNull(deletions, "deletions");
        this.waits = Objects.requireNonNull(waits, "waits");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.carrier = Objects.requireNonNull(carrier, "carrier");
        this.links = Objects.requireNonNull(links, "links");
        this.connectors = Objects.requireNonNull(connectors, "connectors");
        this.pairs = Objects.requireNonNull(pairs, "pairs");
        this.lifecycle = Objects.requireNonNull(lifecycle, "lifecycle");
        this.skipGate = new SkipGate(lifecycle);
        this.users = Objects.requireNonNull(users, "users");
        this.dictionaries = Objects.requireNonNull(dictionaries, "dictionaries");
        this.computer = new MappingComputer(Objects.requireNonNull(lookups, "lookups"));
        this.incidents = Objects.requireNonNull(incidents, "incidents");
    }

    @Override
    public void apply(LoadedRecord record, ConfiguredSelection selection, DSLContext lockedContext) {
        Objects.requireNonNull(selection, "selection");
        // Which pairs are worked on at all, and what a comparison needs of one,
        // is the same question for every applier and is answered in one place
        // (CarriedPair) — including by the steady-state replay, which stands in
        // front of this one.
        Optional<CarriedPair> carried = CarriedPair.of(lockedContext, pairs, record);
        if (carried.isEmpty()) {
            resurrectIfATombstone(record, selection, lockedContext);
            return;
        }
        CarriedPair carriedPair = carried.get();
        Decided decided = new Decided(decisions.openFor(lockedContext, carriedPair.pair().id()));
        Subject subject = new Subject(record, carriedPair.pair(), carriedPair.snapshot(),
                selection.stored(), selection.envelope(),
                carriedPair.here(), carriedPair.there(), carriedPair.counterpartId(), decided);
        try {
            applyTo(subject, selection.mapping(), lockedContext);
            // A decision this pass did not meet was taken over a state that no
            // longer stands — the divergence it named is gone, or the deletion
            // was not met again — so it is settled as stale rather than left to
            // fire on some later tick over values nobody was shown (DEC-6).
            decided.settleTheRest(lockedContext, true, "ShownStateChanged");
        } catch (TransientConnectorException | CredentialRefusedException e) {
            // Nothing was concluded: the decision stays open, its pair's debt
            // stands, and the next tick meets it again.
            throw e;
        } catch (ConnectorException e) {
            // A permanent refusal about this record: the pair is stopped on it,
            // and a decision whose write was refused is not carried out. A
            // defect of the platform travels on untouched and settles nothing.
            decided.settleTheRest(lockedContext, false, "WriteRefused");
            rethrowOrStop(e, subject, lockedContext);
        }
    }

    /**
     * The permanent refusals this pass files against the pair (APL-9), and
     * everything else let out — the same dispatch {@link #apply} has always
     * made, behind the settling of the pair's decisions.
     */
    private void rethrowOrStop(ConnectorException refusal, Subject subject, DSLContext lockedContext) {
        try {
            throw refusal;
        } catch (FieldRefusedException e) {
            stopOnThisRecord(subject, IncidentClassifier.FIELD_MISSING, Map.of(
                    "nativeField", e.nativeField(),
                    "errorType", e.getClass().getSimpleName(),
                    "message", "the receiving system refused a write, naming a field it does not"
                            + " have; the platform reads no schema, so this is the only place it is"
                            + " found out, and it fails identically on every cycle (APL-9)"),
                    e, lockedContext);
        } catch (PermissionDeniedException e) {
            stopOnThisRecord(subject, IncidentClassifier.PERMISSION_DENIED, Map.of(
                    "errorType", e.getClass().getSimpleName(),
                    "message", "the integration account may not do what this flow asked of this"
                            + " record; the right is granted outside the platform (D68, APL-9)"),
                    e, lockedContext);
        } catch (TransientConnectorException | CredentialRefusedException e) {
            // A refusal that will pass, and one about the account rather than
            // this record: the retry tiers take the first (D41, APL-9.2), and
            // the job's flow-level boundary the second (OPS-3) — parked pair by
            // pair, a credential refused on every record alike would take the
            // whole flow into ERROR one record at a time.
            throw e;
        } catch (ConnectorException e) {
            stopOnThisRecord(subject, IncidentClassifier.WRITE_REFUSED, Map.of(
                    "errorType", e.getClass().getSimpleName(),
                    "message", "the receiving system refused a write to this record, and the"
                            + " connector could not name why; it will fail identically on every"
                            + " cycle, so the pair waits for an operator and the rest of the flow"
                            + " goes on — what the system said is in the log line that filed this"
                            + " (APL-9.3)"),
                    e, lockedContext);
        }
    }

    /**
     * A record served again whose pair is a tombstone (RST-3, PAIR-18) — met by
     * the poll tick delivering it and by reconciliation finding its number in an
     * enumeration, and decided here for both.
     *
     * <p><b>Silence was the outcome before this</b>, and a second pair after the
     * tombstone's cleanup (F13): {@link CarriedPair} lets no {@code DELETED} pair
     * through, the creation path sees that a pair exists, and the sweep keeps a
     * tombstone only while a side serves its record (DEL-2.3).
     *
     * <p>The other side is asked by one addressed read, and its answer is the
     * whole decision. Served too, the record is back on both sides and the pair
     * resumes against the snapshot the tombstone kept — handed straight back to
     * the ordinary comparison with the record already in hand. Gone, the other
     * side is re-created by a restore where the way into it is open and the flow
     * declares one; otherwise the pair <b>stays a tombstone</b> and says so. It
     * never moves to {@code NEEDS_ATTENTION}: there it would have a snapshot, a
     * retry would return it to {@code SYNCED} naming a record that is gone, and
     * reconciliation would carry that "deletion" over the record that came back
     * (DEL-7.1). A refusal of the read concludes nothing, as every confirming
     * read's third outcome (DEL-8.5).
     *
     * <p>No master takes part: a record with no counterpart is not a conflict.
     */
    private void resurrectIfATombstone(
            LoadedRecord record, ConfiguredSelection selection, DSLContext lockedContext) {

        if (record.entity().deleted()) {
            return;
        }
        Optional<EntityPair> found = pairs.findBySideId(lockedContext, record.flowId(),
                record.selection(), record.side(), record.entity().id());
        if (found.isEmpty() || found.get().state() != PairState.DELETED) {
            return;
        }
        EntityPair tombstone = found.get();
        SideLabel returned = record.side();
        SideLabel other = returned.other();
        String otherId = tombstone.identity().idOn(other);
        if (otherId == null) {
            return;
        }
        FlowConfigEnvelope envelope = selection.envelope();
        Optional<ExternalEntity> served;
        try {
            served = connectors.forSide(envelope, other).get(otherId);
        } catch (TransientConnectorException | CredentialRefusedException e) {
            throw e;
        } catch (RuntimeException refused) {
            LOG.warn("Flow {}: the record of tombstone {} is served again on side {}, and side {} refused"
                            + " the read that would say whether it is back there too; nothing is concluded",
                    record.flowId(), tombstone.id(), returned, other, refused);
            return;
        }
        if (served.filter(entity -> !entity.deleted()).isPresent()) {
            LOG.info("Flow {}: the record of tombstone {} is served again on both sides; the pair"
                    + " resumes (PAIR-18, RST-3.2)", record.flowId(), tombstone.id());
            lifecycle.transition(lockedContext, tombstone.id(), PairState.SYNCED);
            apply(record, selection, lockedContext);
            return;
        }
        ContestedBecause because = null;
        if (!selection.mapping().carriesFrom(returned)) {
            because = ContestedBecause.DIRECTION_SUPPRESSED;
        } else if (!restoration.enabledFor(selection.stored().document())) {
            because = ContestedBecause.RECORD_RETURNED;
        }
        // An operator's word on this tombstone (DEC-4): asked only here, once a
        // tombstone has been found, so a record no pair names costs nothing.
        Decided decided = new Decided(decisions.openFor(lockedContext, tombstone.id()));
        Optional<OperatorDecision> restore = decided.of(OperatorDecision.Form.RESTORE_RECORD);
        if (restore.isPresent()) {
            if (because == ContestedBecause.DIRECTION_SUPPRESSED) {
                decided.notApplied(lockedContext, restore.get(), false, "DirectionSuppressed");
            } else if (!restoration.deployed()) {
                decided.notApplied(lockedContext, restore.get(), false, "RestoreNotDeployed");
            } else {
                LOG.info("Flow {}: on an operator's decision the record of tombstone {} that came back on"
                        + " side {} is re-created on side {} (DEC-4)", record.flowId(), tombstone.id(),
                        returned, other);
                decided.applied(lockedContext, restore.get());
                restoration.restore(lockedContext, tombstone, other, RestoreReason.OPERATOR_RESTORE, record);
                return;
            }
        }
        if (because != null) {
            // Every later finding while it stands only moves the counter
            // (OPS-4): the detail names the reason and nothing per record.
            LOG.warn("Flow {}: the record of tombstone {} came back on side {} and side {} is not"
                            + " re-created ({}); the pair stays a tombstone (RST-3)",
                    record.flowId(), tombstone.id(), returned, other, because.errorType());
            incidents.raise(lockedContext, RaisedIncident.onPair(
                    record.flowId(), record.selection(), tombstone.id(), returned,
                    record.entity().id(), otherId,
                    IncidentDetail.of(IncidentClassifier.DELETE_CONTESTED, Map.of(
                            "errorType", because.errorType()))));
            return;
        }
        LOG.info("Flow {}: the record of tombstone {} came back on side {}; side {} is re-created under"
                + " a new number (RST-3.1)", record.flowId(), tombstone.id(), returned, other);
        restoration.restore(lockedContext, tombstone, other, RestoreReason.RECORD_RETURNED, record);
    }

    /**
     * A connector's "there is no target" (CONN-23) with the side it was refused
     * by, carried the two frames from the write to the handler that reconciles
     * it.
     *
     * <p><b>The side is knowledge the write has and nothing downstream can get
     * back.</b> A plan may write to both sides in one cycle
     * ({@code plan.toWrite()} is a map keyed by side), and the refusal itself
     * carries only an identifier — recovered by matching that identifier against
     * the pair's two sides, the answer is wrong whenever the two systems happen
     * to number a record alike, which AGENTS.md already calls the ordinary case
     * rather than a corner. The consequence of getting it wrong is not a wrong
     * log line: the addressed read then questions the system that still holds
     * the record, concludes nothing, and a real deletion leaves as an
     * unclassified permanent refusal that stops the flow at its threshold.
     *
     * <p>Not added to {@link TargetMissingException} itself: a connector knows
     * nothing of a flow's side labels (D79), and a field only the core could
     * fill is a field every connector author would have to be told to leave
     * alone.
     */
    private static final class RefusedForWantOfATarget extends RuntimeException {

        private final transient SideLabel side;
        private final transient TargetMissingException signal;

        private RefusedForWantOfATarget(SideLabel side, TargetMissingException signal) {
            super(signal);
            this.side = side;
            this.signal = signal;
        }

        SideLabel side() {
            return side;
        }

        TargetMissingException signal() {
            return signal;
        }
    }

    /**
     * A permanent refusal about <em>this record</em>, filed against its pair and
     * not allowed past (APL-9).
     *
     * <p><b>The cycle must go on.</b> A throw from here unwinds the whole poll
     * of that {@code (selection, side)} short of {@code watermarks.advance},
     * which for a transient failure is exactly right (D41) and for a permanent
     * one is a poison pill: the next cycle re-reads the same window, reaches the
     * same record and falls over again, so nothing behind that record is ever
     * detected. {@code LinkResolver} avoids the same class of failure by
     * returning faults instead of raising.
     *
     * <p><b>Every permanent refusal about this record is caught here, and each
     * under a cause.</b> A refusal filed under no cause at all would be strictly
     * worse than the poison pill — silently skipped, counted by nothing, closed
     * by nothing — which is why one the connector could not name is filed under
     * {@code WRITE_REFUSED} rather than let go (APL-9.3). Letting it go was
     * never the flow-level incident it was taken for: that boundary
     * ({@code IncidentReportingJob}) catches only the refusals it can name, so
     * an unnamed one raised nothing, failed the tick every interval and held
     * the whole flow still (#90). A transient failure still travels to the
     * retry tiers, and a refused credential to the flow-level boundary.
     *
     * <p>This is the attribution AGENTS.md books against {@code
     * connector-contract}: the refusal is about one record, and this is the
     * first place that knows which pair the call was made for.
     */
    private void stopOnThisRecord(
            Subject subject,
            IncidentClassifier classifier,
            Map<String, String> detail,
            RuntimeException refusal,
            DSLContext lockedContext) {

        LOG.warn("Flow {}: pair {} is stopped on a refusal that is about this record alone;"
                        + " the cycle goes on and the pair waits for an operator",
                subject.record().flowId(), subject.pair().id(), refusal);
        lockedContext.transaction(configuration -> {
            DSLContext unit = DSL.using(configuration);
            lifecycle.transition(unit, subject.pair().id(), PairState.ERROR);
            incidents.raise(unit, RaisedIncident.onPair(
                    subject.record().flowId(), subject.record().selection(), subject.pair().id(),
                    subject.here(), subject.record().entity().id(), subject.counterpartId(),
                    IncidentDetail.of(classifier, detail)));
        });
    }

    /**
     * Everything one call of this resolved once, so that no step re-derives it.
     *
     * <p>The document in particular. It is the one the <em>tick</em> read, handed
     * down through {@link ConfiguredSelection} rather than fetched here: a second
     * read of {@code flow_config} could return a newer version than the tick is
     * stamping its decisions with, since the save path holds no flow lock (D127).
     */
    private record Subject(
            LoadedRecord record,
            EntityPair pair,
            EntityPairSnapshot snapshot,
            StoredFlowConfig stored,
            FlowConfigEnvelope envelope,
            SideLabel here,
            SideLabel there,
            String counterpartId,
            Decided decided) {

        String idOn(SideLabel side) {
            return side == here ? record.entity().id() : counterpartId;
        }
    }

    /**
     * The operator's open decisions about one pair, and what this pass made of
     * each (DEC-7). One instance per delivered record.
     *
     * <p>Settled where the pass meets each one — carried out, stale, refused —
     * and the rest settled stale once the pass is over, except those it
     * deliberately left waiting: a side taken whose set names a record with no
     * pair yet waits for it, as master's would (LINK-14.3).
     */
    private final class Decided {

        private final List<OperatorDecision> open;
        private final Set<java.util.UUID> settled = new java.util.HashSet<>();
        private final Set<java.util.UUID> waiting = new java.util.HashSet<>();

        private Decided(List<OperatorDecision> open) {
            this.open = List.copyOf(open);
        }

        boolean any() {
            return !open.isEmpty();
        }

        Optional<OperatorDecision> of(OperatorDecision.Form form) {
            return open.stream()
                    .filter(decision -> decision.form() == form && !settled.contains(decision.id()))
                    .findFirst();
        }

        Optional<OperatorDecision> takingASideOn(String field) {
            return open.stream()
                    .filter(decision -> decision.form() == OperatorDecision.Form.TAKE_SIDE)
                    .filter(decision -> field.equals(decision.canonField()))
                    .filter(decision -> !settled.contains(decision.id()))
                    .findFirst();
        }

        void applied(DSLContext dsl, OperatorDecision decision) {
            if (settled.add(decision.id())) {
                decisions.applied(dsl, decision.id());
                LOG.info("Pair's decision {} ({}) was carried out", decision.id(), decision.form());
            }
        }

        void notApplied(DSLContext dsl, OperatorDecision decision, boolean stale, String reason) {
            if (settled.add(decision.id())) {
                decisions.notApplied(dsl, decision.id(), stale, reason);
                LOG.info("Decision {} ({}) was not carried out: {} ({})", decision.id(), decision.form(),
                        stale ? "STALE" : "REFUSED", reason);
            }
        }

        void waits(OperatorDecision decision) {
            waiting.add(decision.id());
        }

        void settleTheRest(DSLContext dsl, boolean stale, String reason) {
            for (OperatorDecision decision : open) {
                if (!waiting.contains(decision.id())) {
                    notApplied(dsl, decision, stale, reason);
                }
            }
        }
    }

    private void applyTo(Subject subject, SelectionMapping mapping, DSLContext lockedContext) {

        FlowConfigEnvelope envelope = subject.envelope();
        Registries registries = new Registries(envelope, lockedContext);
        Set<String> excluded = ComparedFields.outsideTheComparison(mapping);
        Set<String> linkFields = ComparedFields.linkFieldsInTheComparison(mapping);
        // What the mark is set over is D76's set and not the comparison's: an
        // edit to a field only a direction closed by the polling flag carries
        // is not compared, but it is somebody's work, outstanding until the flag
        // comes back, and a deletion must not be carried over it (DEL-7).
        Set<String> unwatched = ComparedFields.outsideTheDeletionCheck(mapping);

        // The detected side first, and the counterpart only if this one has
        // anything to say. The overlap window re-delivers every record edited
        // within Δ on every cycle, so an unconditional read of the counterpart
        // is one external call per such record per cycle, under the flow's
        // advisory lock, to be told in most of them that nothing moved. A change
        // made on the counterpart is ordinarily found when the counterpart's own
        // side is polled — the cycle reads both sides (F17), which makes that
        // read the second answer to a question already answered. Not on a side
        // declared unpolled (FC-10): there this read is the only way an edit is
        // seen at all, on the ticks the delivered side happens to move, and the
        // direction out of it is closed (APL-13) — what it finds is compared,
        // marked (CD-22.4) and left outstanding, never carried.
        Reading readingHere = readSide(subject.here(), Optional.of(subject.record().entity()),
                mapping, registries, subject, linkFields, lockedContext);
        SideState here = readingHere.state();
        // Before anything is concluded about whether the record moved. An
        // attachment reference takes no part in the comparison (APL-12), so a
        // record whose only change is a new attachment reads as unmoved and
        // returns below — with the reference unrecorded, and the attachment
        // travelling only if somebody happens to edit the record again
        // (LINK-32).
        attachments.record(lockedContext, subject.record().flowId(), subject.pair().id(),
                subject.here(), here.values(), mapping);
        markIfObservedChanged(subject, here, unwatched, lockedContext);
        boolean thisSideIsGone = !here.present() && deletions.enabledFor(subject.stored().document());
        if (!thisSideIsGone && !subject.decided().any()
                && !movedFromSnapshot(subject.snapshot(), here, readingHere.links(), excluded, linkFields)) {
            // APL-2.1 for the half of it this side can settle alone: the record
            // the tick was handed stands exactly as the pair last agreed. This
            // is also the ordinary shape of the platform's own write coming back
            // on the next poll (CD-8).
            //
            // Absence is asked about *before* that, and never read off the
            // values: a side that is gone answers "nothing moved" whenever the
            // comparison has nothing of it to compare. A side whose mapping
            // declares only writes reads no field at all, so every field of the
            // snapshot is unknown there rather than absent (APL-1.4) — and that
            // is exactly the side DEL-12.5 has the pass enumerate, because the
            // poll never reads it. Left behind this return, its deletion is
            // confirmed by an addressed read on every pass and settled on none.
            return;
        }

        Optional<ExternalEntity> counterpart =
                connectors.forSide(envelope, subject.there()).get(subject.counterpartId());
        Reading readingThere = readSide(subject.there(), counterpart,
                mapping, registries, subject, linkFields, lockedContext);
        SideState there = readingThere.state();
        markIfObservedChanged(subject, there, unwatched, lockedContext);

        if ((!here.present() || !there.present())
                && deletions.enabledFor(subject.stored().document())) {
            // One side no longer serves this record, or neither does, and this
            // flow carries deletions (DEL-13). A counterpart read that comes
            // back empty is the addressed form of reconciliation (DEL-1), so
            // this is where a deletion is met — and the field-by-field plan
            // below has nothing useful to say about it: read off the values
            // alone, a record that is gone is every field changed at once.
            //
            // A flow that declares no transfer falls through to the plan
            // instead, and every outcome it had before this capability is
            // exactly as it was: the fields stay outstanding (APL-3.4), and a
            // deletion meeting an edit on the other side is still presented as
            // the two-sided divergence it is (APL-5.2). Without the transfer
            // the platform has not *confirmed* a deletion at all — it has seen
            // a side that does not serve the record, which is a weaker thing.
            settleDeletion(subject, here, there, counterpart, mapping, lockedContext);
            return;
        }
        if (!here.present() || !there.present()) {
            // DEC-7.1: a deletion an operator decided to carry, on a flow whose
            // document has since stopped declaring the transfer. Irreversible
            // (D23), so the document of the tick decides, never the one the
            // decision was accepted under.
            subject.decided().of(OperatorDecision.Form.CARRY_DELETION).ifPresent(decision ->
                    subject.decided().notApplied(lockedContext, decision, false, "DeletionsNotDeclared"));
        }
        if (!there.present() && here.present()) {
            // An operator's word to re-create the record where it went (DEC-4):
            // the one rebinding and the one creation door, flag or no flag.
            Optional<OperatorDecision> restore = subject.decided().of(OperatorDecision.Form.RESTORE_RECORD);
            if (restore.isPresent() && restoreByDecision(subject, subject.there(),
                    subject.record().entity(), mapping, restore.get(), lockedContext)) {
                return;
            }
            // The counterpart read came back empty on a flow that carries no
            // deletions. Where master is the side this tick read and it moved,
            // that is §6.1's "master edited, the slave's record went", and the
            // question is the record's existence — one decision for the record,
            // never a residue per field it would otherwise raise (CR-5.3,
            // RST-2.2). An empty addressed read is the confirmation
            // reconciliation would ask for anyway (DEL-8), so nothing is read
            // again. Anything else falls through to the plan as it always did.
            Optional<SideLabel> declared = master.declaredBy(subject.stored().document());
            if (declared.isPresent() && declared.get() == subject.here()) {
                restoreOrContest(subject, subject.there(), subject.record().entity(),
                        mapping, lockedContext);
                return;
            }
        }

        SideState onA = subject.here() == SideLabel.A ? here : there;
        SideState onB = subject.here() == SideLabel.A ? there : here;
        Reading readingA = subject.here() == SideLabel.A ? readingHere : readingThere;
        Reading readingB = subject.here() == SideLabel.A ? readingThere : readingHere;
        Map<String, ThreeWayOutcome> moved =
                SnapshotComparison.of(subject.snapshot(), onA, onB, excluded);
        LinkChangeVerdict linkVerdict = LinkComparison.of(subject.snapshot(),
                readingA.links(), readingB.links(),
                Map.of(SideLabel.A, onA.present(), SideLabel.B, onB.present()),
                Map.of(SideLabel.A, readingA.rawLinks(), SideLabel.B, readingB.rawLinks()),
                linkFields,
                ComparedFields.linkFieldsMergedElementwise(mapping),
                mapping::carriesFrom,
                (side, field) -> mapping.side(side).writes(field));
        // Before the early exit and not inside the commit: a field no direction
        // can carry moves nothing at all now that the baseline stays where it is
        // (APL-11), so a tick whose only finding is one of those returns here —
        // and the one thing the flow's author has to be told would never be said.
        reportWhatNoDirectionCanCarry(subject, linkVerdict);
        if (moved.isEmpty() && linkVerdict.carriesNothing()
                && !linkVerdict.movesTheBaseline() && linkVerdict.diverged().isEmpty()) {
            // Nothing is written, nothing is raised, the snapshot stays, and
            // this record is indistinguishable in the tick's journal from one
            // that was never read.
            return;
        }
        TickVerdict.Plan plan = TickVerdict.planOf(moved, onA, onB);
        TickVerdict.Directions suppressed = suppressDirectionsARuleForbids(
                plan, linkVerdict, subject, mapping, counterpart, lockedContext);
        // The one point master is asked, and it is asked over exactly the
        // fields both sides moved (CR-9). Asked after the suppressions, because
        // one of the four residual reasons is that the way master's value would
        // travel is closed on this record (CR-7.2); asked before the write,
        // because what it resolves joins the ordinary patch and what it
        // discards has to be on the books before anything is sent (CR-8.2).
        Resolution resolution = resolveByMaster(
                plan, linkVerdict, subject, readingA, readingB, suppressed, mapping, lockedContext);
        Map<SideLabel, Map<String, JsonNode>> applied;
        try {
            applied = write(plan, subject, mapping, registries, envelope, lockedContext);
        } catch (RefusedForWantOfATarget refused) {
            // The receiving system says there is no such record — a signal, not
            // a verdict (DEL-8). It is the one thing that can put a deletion on
            // the write path at all: the counterpart was read a moment ago and
            // was there, so what happened in between is the race no contract can
            // close. Nothing of this plan is committed: a patch that reached a
            // receiving system that has since lost the record advances no
            // snapshot, and the verdict is reached from a fresh read.
            confirmSignalledDeletion(subject, refused.side(), refused.signal(),
                    here, there, counterpart, mapping, lockedContext);
            return;
        }

        Map<String, JsonNode> advanced = snapshotAfter(
                plan, applied, subject, mapping, registries, envelope);
        commit(subject, plan, suppressed, applied, advanced, resolution.links(), resolution, lockedContext);
    }

    /**
     * The deletion signal, turned into a verdict by one addressed read (DEL-8).
     *
     * <p><b>The refusal is never the verdict.</b> Both systems this repository
     * connects answer "there is no such record", "you may not see it" and "its
     * container is gone" under one status (TFS-21), and CONN-21 forbids reading
     * a refusal by credentials as an absence in any case. So a connector's
     * named refusal says only that there is a reason to reconcile this pair, and
     * the verdict comes from asking that system about that one record.
     *
     * <p><b>In the same tick, and that is the whole point of the signal.</b> A
     * pair put on the next mass pass would wait out a reconciliation interval —
     * a day, by default — which is exactly the delay D76 introduced the signal
     * to avoid. Confirming one pair costs one read; confirming the whole
     * selection would cost an enumeration.
     *
     * <p><b>Three outcomes, as everywhere else this platform confirms a
     * deletion.</b> An answer with the record means the signal was not
     * confirmed: no deletion happened, so no incident about one is raised
     * (DEL-8.3) — and the write's own failure is not thereby mended, so it
     * travels on as every permanent refusal this class cannot classify does
     * (APL-9). A refusal on the confirming read concludes nothing either, and
     * takes the same route for the same reason (DEL-8.5). Only an empty answer
     * is a deletion, and what happens to it then is DEL-7's, reached through the
     * one place that decides it.
     *
     * @param receiving the side the refused write was made to, carried here from
     *                  the write site rather than recovered from the refusal's
     *                  identifier — see {@link RefusedForWantOfATarget}
     */
    private void confirmSignalledDeletion(
            Subject subject,
            SideLabel receiving,
            TargetMissingException signal,
            SideState here,
            SideState there,
            Optional<ExternalEntity> counterpart,
            SelectionMapping mapping,
            DSLContext lockedContext) {

        if (!deletions.enabledFor(subject.stored().document())) {
            // DEL-13.1: a flow that declares no transfer of deletions reconciles
            // nothing, and an addressed read is reconciliation (DEL-1). The
            // refusal is filed as every permanent one on this path is, under
            // WRITE_REFUSED against the pair (APL-9.3).
            throw signal;
        }
        LOG.info("Flow {}: a write to side {} of pair {} was refused for want of a target;"
                        + " reconciling that one record now rather than at the next pass (DEL-8)",
                subject.record().flowId(), receiving, subject.pair().id());

        Optional<ExternalEntity> served;
        try {
            served = connectors.forSide(subject.envelope(), receiving).get(subject.idOn(receiving));
        } catch (RuntimeException refused) {
            // DEL-8.5: the confirming read is the third outcome all over again —
            // a work item whose team project is gone refuses a read instead of
            // answering empty (TFS-21), and a refusal by credentials arrives
            // under the same status (CONN-21). Nothing about a deletion is
            // concluded, no incident about one is raised, and the write's own
            // failure is filed as it would have been anyway (APL-9.3). The signal
            // cancels the verdict about a deletion, never the failure of the
            // transfer.
            LOG.warn("Flow {}: side {} of pair {} refused a write for want of a target and refused"
                            + " the read that would have confirmed it; nothing is concluded",
                    subject.record().flowId(), receiving, subject.pair().id(), refused);
            signal.addSuppressed(refused);
            throw signal;
        }
        if (served.filter(entity -> !entity.deleted()).isPresent()) {
            // DEL-8.3: the record is alive, so no deletion happened and an
            // incident about one would name an operator neither a cause nor an
            // action. The write's failure is untouched by that and is filed as
            // any other (APL-9.3).
            LOG.warn("Flow {}: side {} of pair {} refused a write for want of a target and serves"
                            + " the record all the same; nothing is concluded about a deletion",
                    subject.record().flowId(), receiving, subject.pair().id());
            throw signal;
        }
        SideState absent = SideState.deleted(
                receiving, SideState.readableFieldsOf(mapping.side(receiving)));
        SideState surviving = receiving == subject.here() ? there : here;
        settleDeletion(subject,
                receiving == subject.here() ? absent : surviving,
                receiving == subject.here() ? surviving : absent,
                counterpart, mapping, lockedContext);
    }

    /**
     * What becomes of a pair one side no longer serves (DEL-7, DEL-11,
     * APL-3.3 as amended).
     *
     * <p><b>Both sides gone is a tombstone and not a conflict.</b> §6.1's
     * truth table marks that row "no conflict", and there is nothing left to
     * dispute whatever either side was last observed doing — so the pair moves
     * to {@code DELETED} by the edge D12 gained for it, from whichever resting
     * state it was in (PAIR-16).
     *
     * <p><b>One side gone is carried only when the other disputes nothing</b>,
     * and "disputes nothing" is two conditions at once, blind in different ways
     * (D76). The surviving side must still stand where the snapshot left it —
     * which catches a divergence no poll tick ever saw — <em>and</em> no tick
     * must have observed it changed since that side was last reconciled through
     * — which catches an edit that was undone again. Both halves look at every
     * field some declared direction would carry, including one only a direction
     * closed by the polling flag would ({@link ComparedFields#outsideTheDeletionCheck}):
     * an edit there is outstanding and not absent, and the flag does not license
     * deleting it. Either one failing is the
     * outcome APL-5 gives every two-sided divergence: nothing is written and the
     * pair is presented, under a cause of its own ({@code DELETE_CONTESTED}),
     * because "the two sides disagree about status" and "one side vanished" are
     * two different investigations and {@code v_incidents_by_cause} groups by
     * cause.
     *
     * <p><b>And it is carried only where the direction is open</b> — the flow
     * writes to the surviving side and polls the side the deletion was found
     * on (DEL-11.4, D139). A side this flow
     * has never written a value to does not acquire the right to have its
     * records erased, with {@code delete} as the first and immediately
     * destructive write it ever received (DEL-11.2); a system whose connector
     * declares it serves no deletion is consulted <em>before</em> the attempt
     * rather than telling us so by refusing it (DEL-11.3). In both of those the
     * record on the surviving side is alive, so the pair stays {@code SYNCED}:
     * a tombstone means the record is gone from both.
     *
     * <p>A flow that declares no transfer never reaches this method: its caller
     * falls through to the ordinary plan instead, where the fields stay
     * outstanding (APL-3.4) and a deletion meeting an edit is still presented as
     * the two-sided divergence it is (APL-5.2).
     */
    private void settleDeletion(
            Subject subject,
            SideState here,
            SideState there,
            Optional<ExternalEntity> counterpart,
            SelectionMapping mapping,
            DSLContext lockedContext) {

        if (!here.present() && !there.present()) {
            LOG.info("Flow {}: pair {} is a tombstone — neither side serves the record any more"
                    + " (PAIR-16, DEL-2)", subject.record().flowId(), subject.pair().id());
            lifecycle.markDeleted(lockedContext, subject.pair().id());
            return;
        }
        SideState surviving = here.present() ? here : there;
        SideLabel receiving = surviving.side();
        String receivingId = subject.idOn(receiving);

        ContestedBecause disputed = null;
        if (SnapshotComparison.movedInValues(
                subject.snapshot(), surviving, ComparedFields.outsideTheDeletionCheck(mapping))) {
            // The surviving side has moved away from the snapshot since the pair
            // last agreed, so the deletion is racing an edit nobody has looked at.
            disputed = ContestedBecause.SURVIVOR_MOVED;
        } else if (deletions.observedChangedSinceLastReconciliation(lockedContext,
                subject.record().flowId(), subject.record().selection(), receiving,
                subject.pair().id())) {
            // A poll tick observed the surviving side changed since this side
            // was last reconciled through; the net effect is back at the
            // snapshot, but somebody was working in the record (D76).
            disputed = ContestedBecause.SURVIVOR_OBSERVED_CHANGED;
        }
        if (disputed == null) {
            carryUndisputed(subject, receiving, receivingId, counterpart, mapping, lockedContext);
            return;
        }
        // An operator's word on this one pair stands in for the condition D76
        // left unmet, and for nothing else: the transfer, its declarations and
        // its order are the ones above (DEC-3, D153). Or the word is to restore
        // the record instead (DEC-4). Either declined falls through to the
        // ordinary outcome, which presents the pair again.
        Optional<OperatorDecision> carry = subject.decided().of(OperatorDecision.Form.CARRY_DELETION);
        if (carry.isPresent() && carryByDecision(
                subject, surviving, receiving, receivingId, mapping, carry.get(), lockedContext)) {
            return;
        }
        Optional<OperatorDecision> restore = subject.decided().of(OperatorDecision.Form.RESTORE_RECORD);
        if (restore.isPresent()) {
            ExternalEntity survivor = receiving == subject.here()
                    ? subject.record().entity()
                    : counterpart.orElse(null);
            if (survivor != null && restoreByDecision(
                    subject, receiving.other(), survivor, mapping, restore.get(), lockedContext)) {
                return;
            }
        }
        // The deletion met somebody's work, which is §6.1's conflicting row
        // about the record's existence — and the one thing that decides such a
        // row is a declared master (CR-5, CR-6). A flow with none stops here
        // exactly as it did before this capability existed (DEL-7.2).
        Optional<SideLabel> declared = master.declaredBy(subject.stored().document());
        if (declared.isPresent() && declared.get() != receiving) {
            // Master is the side the record went from, so its deletion wins by
            // the same rule any other change of master's would — there is no
            // separate "deletion wins" strategy and §6.1 withdrew the idea of
            // one (D15, CR-6). Carried by the existing path and under its
            // existing conditions (DEL-13, DEL-11): a second flag beside them
            // would be a second answer to "does this flow carry deletions".
            carryDiscardingTheSurvivingRecord(
                    subject, surviving, receiving, receivingId, mapping, lockedContext);
            return;
        }
        if (declared.isEmpty()) {
            // No master: the reason is what the surviving side did, and there
            // is nothing that says whose side wins (DEL-7.2).
            contestDeletion(subject, receiving, receivingId, disputed, lockedContext);
            return;
        }
        // Master edited and the slave's record went: the decision is to restore
        // it with master's value (CR-5), carried out by the one executor the
        // poll tick's comparison reaches as well (RST-2).
        ExternalEntity survivor = receiving == subject.here()
                ? subject.record().entity()
                : counterpart.orElseThrow(() -> new IllegalStateException(
                        "side " + receiving + " of pair " + subject.pair().id() + " was read as present"
                                + " and nothing was read"));
        restoreOrContest(subject, receiving.other(), survivor, mapping, lockedContext);
    }

    /**
     * D76's deletion, where nothing disputes it — and what that makes of a
     * decision an operator took while something still did (DEC-7).
     *
     * <p>The dispute can lapse between submission and the tick: the survivor
     * walked back to the snapshot, or a reconciliation stamp moved past the
     * observed-change mark. Then a restore decided stands — it destroys nothing,
     * and carrying an irreversible deletion over an operator's word to keep the
     * record is the one outcome nobody chose (D23). A deletion decided is
     * carried out by the rule's own transfer, and says so: settled stale by the
     * end of the pass, the decision would read «не исполнено» about a record
     * that is gone. Nothing is journalled for it — the survivor stood at the
     * snapshot, so nothing outstanding was destroyed (DEC-8).
     */
    private void carryUndisputed(
            Subject subject,
            SideLabel receiving,
            String receivingId,
            Optional<ExternalEntity> counterpart,
            SelectionMapping mapping,
            DSLContext lockedContext) {

        Optional<OperatorDecision> restore = subject.decided().of(OperatorDecision.Form.RESTORE_RECORD);
        if (restore.isPresent()) {
            ExternalEntity survivor = receiving == subject.here()
                    ? subject.record().entity()
                    : counterpart.orElse(null);
            if (survivor != null && restoreByDecision(
                    subject, receiving.other(), survivor, mapping, restore.get(), lockedContext)) {
                return;
            }
        }
        boolean carried = carryDeletionTo(subject, receiving, receivingId, mapping, lockedContext);
        subject.decided().of(OperatorDecision.Form.CARRY_DELETION).ifPresent(decision -> {
            if (carried) {
                subject.decided().applied(lockedContext, decision);
            } else {
                subject.decided().notApplied(lockedContext, decision, false, "DeletionNotCarried");
            }
        });
    }

    /**
     * An operator's decision to carry this contested deletion (DEC-3, DEC-6,
     * DEC-8, D153).
     *
     * <p><b>Only over the surviving record the operator was shown.</b> Its state
     * is hashed the way the comparison block hashed it, and a record edited
     * again since is not destroyed: the decision goes stale and the pair is
     * presented again. Then the deletion path's own conditions, asked again
     * because the document or the connector may have changed since submission
     * (DEC-7). Then the journal, written before the {@code delete} and confirmed
     * after it, under a kind of its own that the count of master resolutions
     * does not read (DEC-8).
     *
     * @return whether the deletion was carried; {@code false} lets the caller
     *         present the pair as it would have without the decision
     */
    private boolean carryByDecision(
            Subject subject,
            SideState surviving,
            SideLabel receiving,
            String receivingId,
            SelectionMapping mapping,
            OperatorDecision decision,
            DSLContext lockedContext) {

        String standing = SnapshotComparison.stateHash(surviving, ComparedFields.outsideTheDeletionCheck(mapping));
        if (decision.side() != receiving || !standing.equals(decision.survivorHash())) {
            subject.decided().notApplied(lockedContext, decision, true, "ShownStateChanged");
            return false;
        }
        if (!mapping.carriesFrom(receiving.other())) {
            subject.decided().notApplied(lockedContext, decision, false, "DirectionSuppressed");
            return false;
        }
        if (!connectors.forSide(subject.envelope(), receiving).capabilities().supportsDeletion()) {
            subject.decided().notApplied(lockedContext, decision, false, "DeletionNotSupported");
            return false;
        }
        Instant at = clock.instant();
        List<DiscardedValue> journalled = new ArrayList<>();
        for (String field : new TreeSet<>(surviving.values().keySet())) {
            JsonNode value = surviving.values().get(field);
            if (value == null) {
                continue;
            }
            DiscardedValue row = DiscardedValue.discardedByAnOperatorsDeletion(
                    subject.record().flowId(), subject.record().selection(), subject.pair().id(),
                    field, value, at);
            decisions.recordDiscarded(lockedContext, row);
            journalled.add(row);
        }
        LOG.info("Flow {}: on an operator's decision the deletion of pair {} is carried over an edit on"
                        + " side {}; {} field(s) of what that side held are in the journal of discarded"
                        + " values", subject.record().flowId(), subject.pair().id(), receiving,
                journalled.size());
        if (carryDeletionTo(subject, receiving, receivingId, mapping, lockedContext)) {
            decisions.confirmDiscarded(lockedContext, journalled);
            subject.decided().applied(lockedContext, decision);
            return true;
        }
        subject.decided().notApplied(lockedContext, decision, false, "DeletionNotCarried");
        return false;
    }

    /**
     * An operator's decision to re-create the record on {@code lost} (DEC-4,
     * D152): the one rebinding and the one creation door, from the survivor's
     * current state — on a flow that need not declare {@code restore} at all.
     * Nothing is destroyed, so nothing shown is checked and nothing journalled.
     *
     * @return whether the pair was rebound; {@code false} lets the caller present
     *         it as it would have without the decision
     */
    private boolean restoreByDecision(
            Subject subject, SideLabel lost, ExternalEntity survivor, SelectionMapping mapping,
            OperatorDecision decision, DSLContext lockedContext) {

        SideLabel surviving = lost.other();
        if (!mapping.carriesFrom(surviving)) {
            subject.decided().notApplied(lockedContext, decision, false, "DirectionSuppressed");
            return false;
        }
        if (!restoration.deployed()) {
            subject.decided().notApplied(lockedContext, decision, false, "RestoreNotDeployed");
            return false;
        }
        LOG.info("Flow {}: on an operator's decision the record of pair {} is re-created on side {} under"
                + " a new number (DEC-4)", subject.record().flowId(), subject.pair().id(), lost);
        // Settled before the rebinding, which hands the record to the creation
        // door: a creation that fails there is the permitted-pairs pass's to
        // finish (RST-5.2), and the decision has been carried out by then.
        subject.decided().applied(lockedContext, decision);
        restoration.restore(lockedContext, subject.pair(), lost, RestoreReason.OPERATOR_RESTORE,
                new LoadedRecord(subject.record().flowId(), subject.record().selection(), surviving, survivor));
        return true;
    }

    /**
     * The one executor of the master rule's restore, wherever the platform meets
     * it — reconciliation's comparison or the poll tick's (RST-2, CR-5).
     *
     * <p><b>One decision for the record.</b> A restore is about whether the
     * record exists, not about the value of a field, and one outcome per pair is
     * the only shape under which turning the flag on turns {@code N} incidents
     * into one rebinding rather than into {@code N} attempts (RST-2.2).
     *
     * <p><b>The direction first, the flag second</b> (RST-2.5): a pair rebound
     * with nowhere to be created would wait for its permit for ever, so a
     * closed way into the lost side is presented whatever the flag says. Neither
     * is ever approximated — creating the counterpart again by the ordinary path
     * would give one record two pairs (F13), and accepting the slave's deletion
     * would settle the row for the slave (CR-5.2).
     *
     * @param lost     the side whose record is confirmed gone
     * @param survivor the record as the surviving side serves it, read by this
     *                 tick
     */
    private void restoreOrContest(
            Subject subject, SideLabel lost, ExternalEntity survivor, SelectionMapping mapping,
            DSLContext lockedContext) {

        SideLabel surviving = lost.other();
        String survivingId = subject.idOn(surviving);
        if (!mapping.carriesFrom(surviving)) {
            contestDeletion(subject, surviving, survivingId, ContestedBecause.DIRECTION_SUPPRESSED,
                    lockedContext);
            return;
        }
        if (!restoration.enabledFor(subject.stored().document())) {
            contestDeletion(subject, surviving, survivingId, ContestedBecause.RESTORE_NOT_ENABLED,
                    lockedContext);
            return;
        }
        // Something is about to be written to an external system, so INFO
        // (AGENTS.md, "Logging"): the flow, the pair and the sides, never a value.
        LOG.info("Flow {}: side {} is master and edited pair {} while side {}'s record went; the record"
                        + " is re-created there under a new number (CR-5, RST-2)",
                subject.record().flowId(), surviving, subject.pair().id(), lost);
        restoration.restore(lockedContext, subject.pair(), lost, RestoreReason.MASTER_RESTORE,
                new LoadedRecord(subject.record().flowId(), subject.record().selection(), surviving, survivor));
    }

    /**
     * Master's side no longer serves the record, so its deletion is carried and
     * what the surviving side held goes to the journal (CR-6, CR-8, D52).
     *
     * <p><b>The journal first, and it is not optional on this row.</b> This is
     * the one outcome of the master rule that nothing undoes (D23): a retry
     * re-applies nothing, a watermark rewind re-reads records that are gone, and
     * a record somebody restores by hand gets a second pair. So the rows are the
     * last account of a record that is about to stop existing, and they are
     * written before the {@code delete} rather than after it.
     *
     * <p>A row per field even here, where a whole record is discarded: a row of
     * its own carrying the whole canonical record would be a second format for
     * one question, and the display that answers "why does this field hold this
     * value" would take it apart again anyway (CR-8).
     *
     * <p><b>Nothing is journalled until the deletion is known to be
     * executable.</b> The transfer declines on two conditions it knows before
     * any write — the direction into the surviving side is closed, or that side
     * serves no deletion (DEL-11) — and on both of them the pair stays
     * {@code SYNCED}, so the very next tick inside the overlap window, and every
     * reconciliation pass after it, reaches this branch again. Written first,
     * the rows would be a fresh unconfirmed set of them per tick per field, and
     * {@code onConflictDoNothing} would collapse none of it, the moment being
     * part of the address. The journal's having no retention rests on its volume
     * being bounded by the number of real conflicts (V35), and that argument
     * holds only while a row means a decision that was actually carried out.
     *
     * <p><b>One moment for the whole record, and a kind of its own.</b> The rows
     * of one destruction share their {@code at}, so the event they make up is
     * {@code (pair_id, at)} rather than a row — which is what lets the count D73
     * asks for read a carried deletion as one thing while the journal still
     * keeps the record whole, field by field (CR-8, CR-14).
     */
    private void carryDiscardingTheSurvivingRecord(
            Subject subject,
            SideState surviving,
            SideLabel receiving,
            String receivingId,
            SelectionMapping mapping,
            DSLContext lockedContext) {

        if (!deletionIsExecutable(subject, receiving, receivingId, mapping, lockedContext)) {
            // Reported by the predicate, on the same two branches and in the
            // same words as an ordinary carried deletion — nothing is written to
            // either system, so nothing was destroyed and there is nothing to
            // keep an account of.
            return;
        }
        Instant at = clock.instant();
        List<DiscardedValue> journalled = new ArrayList<>();
        for (String field : new TreeSet<>(surviving.values().keySet())) {
            JsonNode value = surviving.values().get(field);
            if (value == null) {
                continue;
            }
            DiscardedValue row = DiscardedValue.discardedByMasterDeletion(
                    subject.record().flowId(), subject.record().selection(), subject.pair().id(),
                    field, value, at);
            master.recordDiscarded(lockedContext, row);
            journalled.add(row);
        }
        LOG.info("Flow {}: side {} is master and no longer serves pair {}, so its deletion is"
                        + " carried over an edit on side {}; {} field(s) of what that side held"
                        + " are in the journal of discarded values",
                subject.record().flowId(), receiving.other(), subject.pair().id(), receiving,
                journalled.size());
        // Confirmed on the transfer's own answer, and only then: a row left
        // unconfirmed is evidence of a decision taken rather than of one carried
        // out (CR-8.2). Read off the pair's state instead, the confirmation
        // would key on `DELETED` rather than on a write having happened — a
        // second route to that state, or a caller whose pair was already a
        // tombstone, would confirm rows with no external write behind them,
        // which is exactly the distinction the unconfirmed row exists to draw.
        if (carryDeletionTo(subject, receiving, receivingId, mapping, lockedContext)) {
            master.confirmDiscarded(lockedContext, journalled);
        }
    }

    /**
     * DEL-7.2 and DEL-7.3: presented, never resolved, and never half-carried.
     *
     * <p><b>A deferred pair is presented and not moved</b>, which is APL-10.3
     * met from the other direction. {@link CarriedPair} lets exactly {@code
     * SYNCED} and {@code DEFERRED} through, so those are the only two states
     * this can be reached in — and the way out of {@code DEFERRED} is closed to
     * a plain transition, because the state carries {@code deferred_from} and
     * the operation rows behind it. Written as a transition anyway, it does not
     * park the pair: it raises out of {@link PairLifecycle#transition} and
     * unwinds the whole reconciliation tick, taking every candidate behind this
     * one with it, on every pass until the pair happens to resume.
     */
    private void contestDeletion(
            Subject subject, SideLabel receiving, String receivingId,
            ContestedBecause because, DSLContext lockedContext) {

        LOG.warn("Flow {}: the deletion of pair {} is not carried to side {} ({}, DEL-7)",
                subject.record().flowId(), subject.pair().id(), receiving, because.errorType());
        lockedContext.transaction(configuration -> {
            DSLContext unit = DSL.using(configuration);
            if (subject.pair().state() == PairState.DEFERRED) {
                LOG.info("Pair {} of flow {} has a contested deletion while it waits on a"
                                + " dependency; the incident is raised and the pair stays DEFERRED"
                                + " (APL-10.3)", subject.pair().id(), subject.record().flowId());
            } else {
                lifecycle.transition(unit, subject.pair().id(), PairState.NEEDS_ATTENTION);
            }
            incidents.raise(unit, incidentOnTheSurvivingSide(subject, receiving, receivingId,
                    // The reason alone: the record is named by the row's
                    // external-id columns, and a number or a sentence here would
                    // give every pair a fingerprint of its own (DEL-7, OPS-4).
                    IncidentDetail.of(IncidentClassifier.DELETE_CONTESTED, Map.of(
                            "errorType", because.errorType()))));
        });
    }

    /**
     * An incident about the side that <em>survived</em>, with the two external
     * identifiers laid out from that side and not from the detected one.
     *
     * <p>{@link RaisedIncident#onPair} fills {@code external_id_a} /
     * {@code external_id_b} by the {@code side} it is given: the {@code
     * externalId} argument is the record <em>on that side</em>. Every other
     * raiser here passes {@code subject.here()} beside
     * {@code subject.record().entity().id()}, which agree by construction —
     * these two do not, because the side a deletion is about is the surviving
     * one while the record the tick was handed is the vanished one. Handed over
     * unchanged, the columns swap: {@code pair-inspection}'s search by a
     * record's identifier (V24) then misses the incident, and the console shows
     * an operator the address of the other system.
     */
    private static RaisedIncident incidentOnTheSurvivingSide(
            Subject subject, SideLabel receiving, String receivingId, IncidentDetail detail) {

        return RaisedIncident.onPair(
                subject.record().flowId(), subject.record().selection(), subject.pair().id(),
                receiving, receivingId, subject.idOn(receiving.other()), detail);
    }

    /**
     * DEL-11: the deletion travels, or the reason it does not is filed.
     *
     * @return whether the record was actually deleted on the receiving side —
     *         the one fact a caller with something to settle afterwards needs,
     *         and an answer given by the call rather than inferred from the
     *         pair's state, which reaches {@code DELETED} by more than one road
     *         (CR-8.2)
     */
    private boolean carryDeletionTo(
            Subject subject, SideLabel receiving, String receivingId, SelectionMapping mapping,
            DSLContext lockedContext) {

        if (!deletionIsExecutable(subject, receiving, receivingId, mapping, lockedContext)) {
            return false;
        }
        // The external call first and the pair second, which is the ordering
        // every write here follows: a tombstone written before the record is
        // gone is a pair that stops being carried anything while the record
        // lives on, and nothing afterwards can tell.
        connectors.forSide(subject.envelope(), receiving).delete(receivingId);
        lifecycle.markDeleted(lockedContext, subject.pair().id());
        LOG.info("Flow {}: the deletion of pair {} was carried to side {} and the pair is now a"
                + " tombstone", subject.record().flowId(), subject.pair().id(), receiving);
        return true;
    }

    /**
     * Whether a deletion can be attempted on this side at all, reporting the
     * reason where it cannot (DEL-11.2, DEL-11.3, DEL-11.4).
     *
     * <p><b>One statement of the two conditions, asked by everything that has
     * to know them.</b> The transfer asks it before writing; the master rule's
     * carried deletion asks it before putting anything in the journal, because
     * a row written for a deletion that then declines is an unconfirmed row
     * rewritten on every tick that reaches the same branch (CR-8.2). Written
     * twice, the second copy would drift the first time one of the conditions
     * gains a third.
     *
     * @return {@code true} where the delete may be attempted; {@code false}
     *         after the reason has been logged, and filed where it is a
     *         limitation of the receiving system rather than of the document
     */
    private boolean deletionIsExecutable(
            Subject subject, SideLabel receiving, String receivingId, SelectionMapping mapping,
            DSLContext lockedContext) {

        if (!mapping.carriesFrom(receiving.other())) {
            // The direction into the surviving side is closed: the flow writes
            // nothing there (DEL-11.2), or the side the deletion was found on is
            // not polled (DEL-11.4, D139) — the platform's one predicate, never a
            // rule of this method's. A deletion is the most destructive write
            // there is, and carried out of a side the flow reads nothing from it
            // would erase records over an edit whose every other consequence
            // the flow deliberately does not carry.
            //
            // Nothing is written here, and nothing is filed: the pair stays
            // SYNCED because the surviving record is alive, so every later pass
            // finds this identifier missing again and spends one addressed read
            // confirming it again — and the first pass after the direction
            // opens carries it. That is what the requirement asks for, and the
            // only thing this line may not do is claim to have recorded
            // something — an incident per such record would be one per deletion
            // for the whole life of a one-directional flow, and at a declared
            // threshold (OPS-11) it would stop the flow over the shape the flow
            // was configured to have.
            LOG.info("Flow {}: the deletion of pair {} is not carried and is recorded nowhere: the"
                            + " direction into side {} is closed — this flow writes nothing there, or"
                            + " does not poll the side the deletion was found on (DEL-11.2, DEL-11.4)."
                            + " The pair stays SYNCED, and every later reconciliation pass confirms"
                            + " this deletion afresh",
                    subject.record().flowId(), subject.pair().id(), receiving);
            return false;
        }
        var connector = connectors.forSide(subject.envelope(), receiving);
        if (!connector.capabilities().supportsDeletion()) {
            LOG.warn("Flow {}: the deletion of pair {} cannot be carried — the connector of side {}"
                            + " declares that its system serves no deletion (DEL-11.3)",
                    subject.record().flowId(), subject.pair().id(), receiving);
            incidents.raise(lockedContext, incidentOnTheSurvivingSide(subject, receiving, receivingId,
                    IncidentDetail.of(IncidentClassifier.DELETE_NOT_SUPPORTED, Map.of(
                            "message", "the receiving system offers no way to perform a deletion,"
                                    + " and the declaration is read before the attempt rather than"
                                    + " the limitation being learnt from a refusal"))));
            return false;
        }
        return true;
    }

    /**
     * Marks the pair when this tick has just read a side standing apart from
     * the snapshot in its <em>values</em> (CD-22, D76).
     *
     * <p><b>Written here and not in a pass of its own</b>, because only what
     * reads a side can answer the question, and this is the body of the poll
     * tick (CD-6, APL-8). A capability wanting the answer for itself would have
     * to read the side a second time, per record, under the flow's advisory
     * lock.
     *
     * <p><b>Values and not links.</b> The mark says "the canonical hash differed
     * from the snapshot", which is what echo detection compares (CD-8) and
     * therefore what an echo of the platform's own write cannot produce; a
     * pair whose links were simply never written is apart from the snapshot in
     * a way nobody edited (LINK-20.4), and counting that as somebody's activity
     * would block that pair's deletion for ever.
     *
     * <p><b>An absent side is never marked.</b> Read off the values alone, a
     * record the system no longer serves differs from every snapshot that ever
     * held anything — so a side that is <em>gone</em> would be recorded as a
     * side somebody had been working in, and the deletion the reconciliation
     * pass is about to confirm would be disputed by its own subject.
     *
     * @param unwatched the deletion check's exclusions and not the comparison's
     *                  ({@link ComparedFields#outsideTheDeletionCheck}): the
     *                  mark's one reader is D76
     */
    private void markIfObservedChanged(
            Subject subject, SideState side, Set<String> unwatched, DSLContext lockedContext) {

        if (!side.present() || !SnapshotComparison.movedInValues(subject.snapshot(), side, unwatched)) {
            return;
        }
        pairs.recordObservedChange(lockedContext, subject.pair().id(), side.side(), clock.instant());
    }

    /**
     * Whether the side the tick was handed stands anywhere apart from the
     * snapshot — in its values or in its links.
     *
     * <p><b>A pair whose links were never written always has something to
     * say</b> (LINK-20.4, APL-1). There is no baseline to be equal to, and the
     * early exit here is what decides whether the counterpart is read at all —
     * so a pair created before the links part existed would never be aligned,
     * and a change that touched only its links would never be found.
     */
    private static boolean movedFromSnapshot(
            EntityPairSnapshot snapshot,
            SideState side,
            SideLinks links,
            Set<String> excluded,
            Set<String> linkFields) {

        if (SnapshotComparison.movedInValues(snapshot, side, excluded)) {
            return true;
        }
        if (!snapshot.links().written() && !linkFields.isEmpty()) {
            return true;
        }
        for (String field : linkFields) {
            ComparedValue current = links.cornerOf(field, side.present());
            if (current.known() && !current.equals(SideLinks.asCompared(snapshot.links().targetsOf(field)))) {
                return true;
            }
        }
        return false;
    }

    /**
     * One side as the comparison sees it, read once: its canonical values, its
     * links as pairs, and the same links as that side names them.
     *
     * <p>The third is what the carrier stores (LINK-24) and is deliberately not
     * derived from the second: a target with no pair has no pair identifier,
     * and a desired set expressed in pairs could not name it at all — which is
     * exactly the target the transfer has to wait for.
     */
    private record Reading(
            SideState state, SideLinks links, Map<String, List<String>> rawLinks) {
    }

    /**
     * One side as the comparison sees it: its canonical values and links, or
     * absence.
     *
     * <p><b>A record the system says is deleted is absence, not an empty
     * record.</b> A connector that keeps tombstones answers {@code get} with the
     * entity and its {@code deleted} flag set, and canonizing that would compare
     * whatever fields the tombstone still carries against the snapshot — reading
     * a deletion as a handful of ordinary edits and, where the other side had
     * moved, as a divergence about the wrong thing entirely (D14, D15).
     */
    private Reading readSide(
            SideLabel side,
            Optional<ExternalEntity> entity,
            SelectionMapping mapping,
            Registries registries,
            Subject subject,
            Set<String> linkFields,
            DSLContext lockedContext) {

        Set<String> reads = SideState.readableFieldsOf(mapping.side(side));
        Set<String> linkReads = new LinkedHashSet<>(reads);
        linkReads.retainAll(linkFields);
        Optional<ExternalEntity> served = entity.filter(read -> !read.deleted());
        if (served.isEmpty()) {
            return new Reading(SideState.deleted(side, reads),
                    SideLinks.noneOf(side, linkReads), Map.of());
        }
        CanonComputation canon = canonOf(
                mapping.side(side), served.get(), registries, side, subject, lockedContext);
        Map<String, List<String>> raw = new LinkedHashMap<>();
        canon.links().forEach((field, targets) -> {
            if (linkFields.contains(field)) {
                raw.put(field, targets);
            }
        });
        return new Reading(SideState.of(side, reads, canon.values()),
                asPairs(side, raw, linkReads, subject, lockedContext), raw);
    }

    /**
     * One side's link targets turned into the pairs they name (D140, D141).
     *
     * <p>A target that resolves to no pair of this flow is not in the answer,
     * and that is the decision the comparison rests on: a record has links
     * inside the flow and links outside it, and the second kind read as part of
     * the set would show up, on every comparison and every such record, as an
     * element the other side had removed.
     *
     * <p>An identifier that names more than one pair is not resolved either,
     * and is a different fact: nothing about that field can be read from this
     * side at all, so the field is left exactly as it stands and an operator is
     * told (LINK-20, D-U3). Choosing one of the pairs would point the link at an
     * arbitrary record, which nothing afterwards could detect.
     */
    private SideLinks asPairs(
            SideLabel side,
            Map<String, List<String>> raw,
            Set<String> linkReads,
            Subject subject,
            DSLContext lockedContext) {

        List<LinkResolver.ResolvedTarget> classified =
                links.classify(lockedContext, subject.record().flowId(), side, raw);
        for (LinkResolver.ResolvedTarget resolved : classified) {
            if (resolved.verdict() == LinkResolver.TargetVerdict.AMBIGUOUS) {
                reportAmbiguousTarget(subject, side, resolved, lockedContext);
            }
        }
        // What the targets come to is the one statement the conflict console
        // reads too (D135); what is here is only the report.
        return SideLinks.fromClassified(side, classified, linkReads);
    }

    /**
     * An identifier that names more than one pair of this flow, said out loud
     * on the tick that met it.
     *
     * <p>Nothing is written and the pair stays where it is: both pairs already
     * exist, so no amount of waiting makes the identifier name one record, and
     * the field is simply not read this tick. Its baseline therefore does not
     * move either, so the day the overlap is resolved the change is found again.
     */
    private void reportAmbiguousTarget(
            Subject subject,
            SideLabel side,
            LinkResolver.ResolvedTarget resolved,
            DSLContext lockedContext) {

        incidents.raise(lockedContext, RaisedIncident.onPair(
                subject.record().flowId(), subject.record().selection(), subject.pair().id(),
                subject.here(), subject.record().entity().id(), subject.counterpartId(),
                IncidentDetail.of(IncidentClassifier.MATCH_AMBIGUOUS, Map.of(
                        "canonField", resolved.canonField(),
                        "identifier", resolved.externalId(),
                        "message", "link field '" + resolved.canonField() + "' names '"
                                + resolved.externalId() + "', which " + resolved.selections().size()
                                + " pairs of this flow claim — of selections " + resolved.selections()
                                + ". Nothing is written and this field is left as it stands: a link"
                                + " target is found by the flow, the side and the identifier alone"
                                + " (D121), so choosing one of them would point the link at an"
                                + " arbitrary record"))));
    }

    /**
     * What the master rule made of this record's contested fields: the ones it
     * did not settle, each with the reason, the ones it did and where their
     * value was headed, and the journal rows the write is about to need (CR-7,
     * CR-13, CR-8).
     *
     * @param residual  one reason per field left standing — a link field, a
     *                  decision with no executor, a win expressed as an
     *                  absence, or a closed way out of master
     * @param settled   the fields the rule decided, each against the side
     *                  master's value was put in the plan for. Kept because
     *                  "decided" is not "carried": the plan is a plan, and a
     *                  field that never reaches the receiving side has to go
     *                  back to being contested (see
     *                  {@link #settledButNotCarried})
     * @param journalled the rows already written, waiting for the write to
     *                   confirm them (CR-8.2)
     * @param byDecision the fields an operator's decision rather than master
     *                   settled, with the decision — what the commit marks
     *                   carried out or refused (DEC-7)
     */
    private record Resolution(
            Map<String, UnresolvedBecause> residual,
            Map<String, SideLabel> settled,
            List<DiscardedValue> journalled,
            LinkChangeVerdict links,
            MasterWait masterWait,
            Map<String, OperatorDecision> byDecision) {

        static Resolution nothingResolved(
                Set<String> contested, LinkChangeVerdict links, UnresolvedBecause because) {

            Map<String, UnresolvedBecause> residual = new LinkedHashMap<>();
            contested.forEach(field -> residual.put(field, because));
            links.contested().forEach(field -> residual.put(field, because));
            // A pair with no baseline has nothing to compare against, master or
            // not: what one side removed cannot be told from what the other
            // added (LINK-20.6).
            links.unbaselined().forEach(field -> residual.put(field, UnresolvedBecause.NO_LINK_BASELINE));
            return new Resolution(residual, Map.of(), List.of(), links, MasterWait.NONE, Map.of());
        }

        /**
         * The fields master decided whose value the patch did not in fact carry
         * (CR-7.2, CR-10.3, APL-6.4).
         *
         * <p><b>Because "the receiving side writes this field" is structural and
         * the patch is not.</b> {@code SideMapping.writes} answers off the
         * document — an entry guarded by a condition is a declaration, and
         * nothing there asks whether the condition could ever hold on a record —
         * while {@code MappingComputer.patchOf} drops a field whose condition
         * did not fire on <em>this</em> record, or whose value it could not
         * resolve, and still returns a patch. Left out of the divergence on the
         * strength of the plan alone, such a field would be settled by nothing:
         * no write, no advance of the snapshot, no {@code BOTH_SIDES_DIVERGED},
         * no {@code NEEDS_ATTENTION} — and one unconfirmed journal row per tick,
         * for ever. A flow declaring no master presents exactly that record as a
         * divergence, so declaring the section would have made the divergence
         * <em>less</em> visible, which is the one thing CR-10.3 says it must not
         * do.
         */
        Set<String> settledButNotCarried(Map<SideLabel, Map<String, JsonNode>> applied) {
            Set<String> left = new LinkedHashSet<>();
            settled.forEach((field, target) -> {
                if (!applied.getOrDefault(target, Map.of()).containsKey(field)) {
                    left.add(field);
                }
            });
            return left;
        }
    }

    /**
     * Breaks the tie on every field both sides moved, in favour of the side the
     * flow declares master (§6.1, CR-7, D15, D53).
     *
     * <p><b>Only the fields that actually conflict.</b> A field exactly one side
     * moved is carried by {@code TickVerdict.planOf} whether or not the same record has a
     * contested one, and declaring a master does not change that — otherwise
     * master stops being a tie-break and becomes a direction of
     * synchronization, silently discarding uncontested work of the other side
     * (D53, CR-9).
     *
     * <p><b>No timestamps take part, here or anywhere.</b> Master is constant
     * for the flow (D65), so the engine never has to ask which edit is newer or
     * whose clock to trust — a question a pull transport cannot answer anyway
     * (D1). That removes the whole class of clock-skew and last-write-wins
     * defects a timestamp strategy would have to deal with (D66, CR-12).
     *
     * <p><b>The rule produces a decision; the write belongs to whoever owns
     * it.</b> Three of the truth table's conflicting rows end in a value that
     * this half already knows how to write, and it writes them by the one path
     * every change takes — through the flow's mapping, read back, with the
     * snapshot following what the receiving system kept (APL-6). The fourth,
     * and the corners of the others where the winning value is an absence, end
     * in a decision nothing here can carry out: those stay exactly where they
     * stood, with the reason named (CR-13).
     */
    private Resolution resolveByMaster(
            TickVerdict.Plan plan,
            LinkChangeVerdict linkVerdict,
            Subject subject,
            Reading readingA,
            Reading readingB,
            TickVerdict.Directions suppressed,
            SelectionMapping mapping,
            DSLContext lockedContext) {

        Optional<SideLabel> declared = master.declaredBy(subject.stored().document());
        // An operator's side taken on a field is a one-off master of that one
        // event (D153): asked here, where master is, over the values the
        // operator was shown and nothing else (DEC-6).
        Map<String, OperatorDecision> taken =
                sidesTaken(plan, linkVerdict, subject, readingA, readingB, lockedContext);
        if (declared.isEmpty() && taken.isEmpty()) {
            // CR-10.3: nothing to ask, and the pair behaves exactly as it did
            // before this capability existed (APL-5).
            return Resolution.nothingResolved(
                    plan.contested(), linkVerdict, UnresolvedBecause.NO_MASTER_DECLARED);
        }

        Map<String, UnresolvedBecause> residual = new LinkedHashMap<>();
        Map<String, OperatorDecision> byDecision = new LinkedHashMap<>();
        LinkChangeVerdict verdict = linkVerdict;
        if (!verdict.unbaselined().isEmpty()) {
            verdict = alignOnTheOperatorsWord(verdict, taken, subject, readingA, readingB, suppressed,
                    mapping, byDecision, lockedContext);
        }
        // A pair with no baseline has nothing for master to compare against:
        // what one side removed cannot be told from what the other added
        // (LINK-20.6) — unless an operator took a side on every such field.
        verdict.unbaselined().forEach(field -> residual.put(field, UnresolvedBecause.NO_LINK_BASELINE));
        LinkDecision links = resolveLinksByMaster(verdict, subject, readingA, readingB, declared, taken,
                suppressed, mapping, residual, byDecision, lockedContext);

        List<DiscardedValue> journalled = new ArrayList<>();
        Map<String, SideLabel> settled = new LinkedHashMap<>();
        for (String field : new TreeSet<>(plan.contested())) {
            OperatorDecision decision = taken.get(field);
            Optional<SideLabel> winner = decision != null ? Optional.of(decision.side()) : declared;
            if (winner.isEmpty()) {
                residual.put(field, UnresolvedBecause.NO_MASTER_DECLARED);
                continue;
            }
            SideLabel winning = winner.get();
            SideLabel losing = winning.other();
            SideState onWinner = (winning == SideLabel.A ? readingA : readingB).state();
            SideState onLoser = (losing == SideLabel.A ? readingA : readingB).state();
            UnresolvedBecause because = TickVerdict.whyMasterCannotSettle(
                    field, onWinner, suppressed.forbids(losing), losing, mapping);
            if (because != null) {
                residual.put(field, because);
                if (decision != null) {
                    subject.decided().notApplied(lockedContext, decision, false, because.errorType());
                }
                continue;
            }
            // The row goes in first and in a unit of work of its own, because
            // it is the only copy of the work this write is about to destroy and
            // the write itself enters no transaction (CR-8.2).
            DiscardedValue discarded = decision != null
                    ? DiscardedValue.chosenByAnOperator(subject.record().flowId(), subject.record().selection(),
                            subject.pair().id(), field, onLoser.values().get(field), clock.instant())
                    : DiscardedValue.resolvedByMaster(subject.record().flowId(), subject.record().selection(),
                            subject.pair().id(), field, onLoser.values().get(field), clock.instant());
            if (decision != null) {
                decisions.recordDiscarded(lockedContext, discarded);
                byDecision.put(field, decision);
            } else {
                master.recordDiscarded(lockedContext, discarded);
            }
            journalled.add(discarded);
            plan.toWrite().computeIfAbsent(losing, side -> new LinkedHashMap<>())
                    .put(field, onWinner.values().get(field));
            settled.put(field, losing);
        }
        // Out of the divergence for now, and put back by `commit` for any field
        // the patch turns out not to have carried: what the plan says is what
        // is meant to travel, and only the computed patch says what did
        // (APL-6.4, and Resolution.settledButNotCarried).
        plan.contested().removeAll(settled.keySet());
        if (!links.settled().isEmpty()) {
            LOG.info("Flow {}: the tie on link field(s) {} of pair {} was broken by master or by an"
                            + " operator's decision; what the other side held is in the journal of"
                            + " discarded values, and the pass writes the winning set",
                    subject.record().flowId(), links.settled(), subject.pair().id());
        }
        if (!settled.isEmpty()) {
            // The one INFO line this capability owes. It names the flow, the
            // pair and the fields, and never a value: a canonical value is
            // business data, and D91's boundary is not re-argued per log line.
            // INFO rather than WARN, because a resolution is not a defect — it
            // is what the master was declared for, and the signal that it
            // happens too often is the count (D73), never the log level.
            Set<String> byOperator = new TreeSet<>(byDecision.keySet());
            byOperator.retainAll(settled.keySet());
            Set<String> byMaster = new TreeSet<>(settled.keySet());
            byMaster.removeAll(byOperator);
            if (!byMaster.isEmpty()) {
                LOG.info("Flow {}: side {} is master and broke the tie on {} for pair {}; what the"
                                + " other side held is in the journal of discarded values",
                        subject.record().flowId(), declared.orElse(null), byMaster, subject.pair().id());
            }
            if (!byOperator.isEmpty()) {
                LOG.info("Flow {}: an operator's decision broke the tie on {} for pair {}; what the"
                                + " other side held is in the journal of discarded values (DEC-2)",
                        subject.record().flowId(), byOperator, subject.pair().id());
            }
        }
        return new Resolution(residual, settled, journalled, links.verdict(), links.masterWait(), byDecision);
    }

    /**
     * The operator's sides taken on this pair's diverged fields whose values
     * are still the ones they were shown (DEC-6).
     *
     * <p>A decision over a field the sides have since moved on is settled stale
     * here and takes no part: executed over what stands now, it would destroy
     * an edit nobody was shown. The corners are computed by the one function
     * the comparison block shows them through (TickVerdict.Corners).
     */
    private Map<String, OperatorDecision> sidesTaken(
            TickVerdict.Plan plan,
            LinkChangeVerdict linkVerdict,
            Subject subject,
            Reading readingA,
            Reading readingB,
            DSLContext lockedContext) {

        if (!subject.decided().any()) {
            return Map.of();
        }
        Map<String, OperatorDecision> taken = new LinkedHashMap<>();
        Set<String> links = new LinkedHashSet<>(linkVerdict.contested());
        links.addAll(linkVerdict.unbaselined());
        Set<String> fields = new TreeSet<>(plan.contested());
        fields.addAll(links);
        for (String field : fields) {
            Optional<OperatorDecision> decision = subject.decided().takingASideOn(field);
            if (decision.isEmpty()) {
                continue;
            }
            TickVerdict.Corners corners = links.contains(field)
                    ? TickVerdict.cornersOfLink(subject.snapshot(), field,
                            readingA.state(), readingB.state(), readingA.links(), readingB.links())
                    : TickVerdict.cornersOfValue(subject.snapshot(), field, readingA.state(), readingB.state());
            OperatorDecision taking = decision.get();
            if (corners.areTheOnesShown(taking.snapshotHash(), taking.hashA(), taking.hashB())) {
                taken.put(field, taking);
            } else {
                subject.decided().notApplied(lockedContext, taking, true, "ShownStateChanged");
            }
        }
        return taken;
    }

    /**
     * A pair with no links baseline, aligned where an operator took a side on
     * every link field its sides disagree on (DEC-2, LINK-20.6).
     *
     * <p>All of the fields or none of them (LinkComparison.alignTakingSides):
     * while one such field is undecided, the decisions on the others wait for
     * it rather than being refused — the operator decides them one incident at a
     * time, and refusing each until the last would make the order of the clicks
     * matter. A side whose set names a record with no pair yet decides nothing
     * and waits, as master's would (LINK-14.3).
     */
    private LinkChangeVerdict alignOnTheOperatorsWord(
            LinkChangeVerdict verdict,
            Map<String, OperatorDecision> taken,
            Subject subject,
            Reading readingA,
            Reading readingB,
            TickVerdict.Directions suppressed,
            SelectionMapping mapping,
            Map<String, OperatorDecision> byDecision,
            DSLContext lockedContext) {

        Map<String, SideLabel> sides = new LinkedHashMap<>();
        List<OperatorDecision> onTheseFields = new ArrayList<>();
        boolean everyFieldDecided = true;
        for (String field : new TreeSet<>(verdict.unbaselined())) {
            OperatorDecision decision = taken.get(field);
            if (decision == null) {
                everyFieldDecided = false;
                continue;
            }
            SideLabel winner = decision.side();
            if (suppressed.forbids(winner.other()) || !mapping.side(winner.other()).writes(field)) {
                subject.decided().notApplied(lockedContext, decision, false,
                        UnresolvedBecause.DIRECTION_SUPPRESSED.errorType());
                everyFieldDecided = false;
                continue;
            }
            onTheseFields.add(decision);
            if (!(winner == SideLabel.A ? readingA : readingB).links().awaitingOf(field).isEmpty()) {
                everyFieldDecided = false;
                continue;
            }
            sides.put(field, winner);
        }
        LinkChangeVerdict aligned = everyFieldDecided
                ? LinkComparison.alignTakingSides(readingA.links(), readingB.links(),
                        Map.of(SideLabel.A, readingA.rawLinks(), SideLabel.B, readingB.rawLinks()),
                        ComparedFields.linkFieldsInTheComparison(mapping), sides)
                : LinkChangeVerdict.nothing();
        if (aligned.establish().isEmpty()) {
            onTheseFields.forEach(subject.decided()::waits);
            LOG.debug("Pair {} of flow {}: a side was taken on a link field of a pair with no links"
                    + " baseline, and another such field is undecided or waits for a target; the"
                    + " decision waits (DEC-2)", subject.pair().id(), subject.record().flowId());
            return verdict;
        }
        Set<SideLabel> carriedLater = new LinkedHashSet<>();
        sides.forEach((field, winner) -> {
            SideLabel losing = winner.other();
            DiscardedValue discarded = DiscardedValue.chosenByAnOperator(
                    subject.record().flowId(), subject.record().selection(), subject.pair().id(), field,
                    SideLinks.asValue((losing == SideLabel.A ? readingA : readingB).links().targetsOf(field)),
                    clock.instant());
            decisions.recordDiscarded(lockedContext, discarded);
            if (aligned.source() == null || aligned.source() == winner) {
                byDecision.put(field, taken.get(field));
            } else {
                // One carrier row has one source, so a set taken for the other
                // side does not travel on this pass: its baseline is the losing
                // set, and the pass that finds the winning side moved away from
                // it carries the set and settles the decision (commit). Marked
                // applied here it would say «carried out» about a set nobody
                // sent (DEC-7) — and with this delivery spending the pair's
                // debt, nothing would ever deliver the record again.
                subject.decided().waits(taken.get(field));
                carriedLater.add(winner);
            }
        });
        // Owed afresh, as master's wait is (LINK-14.3): the record is behind the
        // watermark, and the debt this delivery is about to settle has to stand
        // after it. The side is the winning one, because only its delivery
        // reads as moved from the baseline just set — and it is polled, or
        // taking it would have been refused as a closed direction (DEC-2).
        carriedLater.forEach(side -> lifecycle.oweRereadAfresh(lockedContext, subject.pair().id(), side));
        return aligned;
    }

    /**
     * What master made of the link fields both sides moved as one value, and
     * what it could not decide yet (LINK-14, CR-17).
     *
     * @param settled the fields decided on this tick, whose journal rows are
     *                written and wait for the pass to confirm them
     */
    private record LinkDecision(LinkChangeVerdict verdict, Set<String> settled, MasterWait masterWait) {
    }

    /**
     * A decision master cannot take yet, because its set names a record with no
     * pair anywhere (LINK-14.3).
     *
     * @param side    the master side, whose record names the targets and is
     *                owed a re-read
     * @param targets those targets, as master's side names them
     */
    private record MasterWait(SideLabel side, Set<String> targets) {

        static final MasterWait NONE = new MasterWait(null, Set.of());

        boolean waits() {
            return !targets.isEmpty();
        }
    }

    /**
     * Breaks the tie on the link fields compared as one value — {@code
     * cardinality: one}, and {@code many} declared {@code strict} — the way it
     * is broken on a scalar (LINK-14, LINK-17, CR-17).
     *
     * <p><b>A cleared link is a value.</b> Master's win over the slave's new
     * parent by an emptied parent is a removal written on the slave, which is an
     * ordinary link write (LINK-22, D117) — so CR-16's refusal to win by an
     * absence, whose reason is that clearing a field has no executor, does not
     * reach a link (LINK-14.2).
     *
     * <p><b>Decided only where master's every target has a pair.</b> Decided
     * earlier, the write would wait arbitrarily long in the carrier while the
     * journal row stood unconfirmed, and every tick reading the record in the
     * meantime would decide again under a fresh row. So nothing is decided and
     * nothing is journalled; the pair waits for the target like any link does
     * (LINK-21, F11, D28), and the tick that reads the record once the wait is
     * over compares the field afresh (LINK-14.3). A target another flow pairs is
     * not a wait (LINK-23, D141): it is not in master's set, and master decides
     * on the set without it.
     */
    private LinkDecision resolveLinksByMaster(
            LinkChangeVerdict verdict,
            Subject subject,
            Reading readingA,
            Reading readingB,
            Optional<SideLabel> declared,
            Map<String, OperatorDecision> taken,
            TickVerdict.Directions suppressed,
            SelectionMapping mapping,
            Map<String, UnresolvedBecause> residual,
            Map<String, OperatorDecision> byDecision,
            DSLContext lockedContext) {

        Set<String> settled = new LinkedHashSet<>();
        Set<String> later = new LinkedHashSet<>();
        Set<String> awaited = new LinkedHashSet<>();
        SideLabel waitingSide = null;
        LinkChangeVerdict decided = verdict;
        for (String field : new TreeSet<>(verdict.contested())) {
            OperatorDecision decision = taken.get(field);
            SideLabel masterSide = decision != null ? decision.side() : declared.orElse(null);
            if (masterSide == null) {
                residual.put(field, UnresolvedBecause.NO_MASTER_DECLARED);
                continue;
            }
            SideLabel slave = masterSide.other();
            Reading onMaster = masterSide == SideLabel.A ? readingA : readingB;
            Reading onSlave = slave == SideLabel.A ? readingA : readingB;
            TickVerdict.LinkMasterStep step = TickVerdict.linkMasterStep(
                    field, slave, suppressed, mapping, onMaster.links(), decided.source());
            if (step == TickVerdict.LinkMasterStep.SUPPRESSED) {
                // CR-7.2, exactly as for a value: the other side's set is not
                // carried instead because its direction happens to be open.
                residual.put(field, UnresolvedBecause.DIRECTION_SUPPRESSED);
                if (decision != null) {
                    subject.decided().notApplied(lockedContext, decision, false,
                            UnresolvedBecause.DIRECTION_SUPPRESSED.errorType());
                }
                continue;
            }
            if (step == TickVerdict.LinkMasterStep.WAIT_FOR_TARGETS) {
                if (waitingSide == null || waitingSide == masterSide) {
                    waitingSide = masterSide;
                    awaited.addAll(onMaster.links().awaitingOf(field));
                }
                later.add(field);
                if (decision != null) {
                    subject.decided().waits(decision);
                }
                continue;
            }
            if (step == TickVerdict.LinkMasterStep.NEXT_TICK) {
                // The carrier row of this record is already the other side's
                // reading — another of its link fields travels from there on
                // this tick (LINK-24). Decided now, the winning set would have
                // nowhere to travel, and its journal row would stand
                // unconfirmed; it is decided on the next tick instead.
                LOG.debug("Pair {} of flow {}: the decision on '{}' waits a tick for the carrier row"
                                + " side {} holds", subject.pair().id(), subject.record().flowId(), field, slave);
                later.add(field);
                if (decision != null) {
                    subject.decided().waits(decision);
                }
                continue;
            }
            Set<java.util.UUID> slaves = onSlave.links().targetsOf(field);
            DiscardedValue discarded = decision != null
                    ? DiscardedValue.chosenByAnOperator(subject.record().flowId(), subject.record().selection(),
                            subject.pair().id(), field, SideLinks.asValue(slaves), clock.instant())
                    : DiscardedValue.resolvedByMaster(subject.record().flowId(), subject.record().selection(),
                            subject.pair().id(), field, SideLinks.asValue(slaves), clock.instant());
            // Before the carrier row exists, and in a unit of work of its own —
            // the order CR-8.2 has every such row written in. The pass that
            // writes the winning set confirms it (LinkWriteConfirmations).
            if (decision != null) {
                decisions.recordDiscarded(lockedContext, discarded);
                byDecision.put(field, decision);
            } else {
                master.recordDiscarded(lockedContext, discarded);
            }
            decided = decided.settledByMaster(field, masterSide,
                    onMaster.rawLinks().getOrDefault(field, List.of()), slaves);
            settled.add(field);
        }
        decided = decided.withoutContested(later);
        MasterWait wait = awaited.isEmpty() ? MasterWait.NONE : new MasterWait(waitingSide, awaited);
        return new LinkDecision(decided, settled, wait);
    }

    /**
     * Drops the directions a skip rule suppresses (D106, CD-7).
     *
     * <p>Dropped whole rather than written and then not recorded: what the rule
     * suppresses is the operation, so nothing is sent and — because the fields
     * leave the plan — nothing about them advances in the snapshot either. The
     * change stays outstanding and travels on the first tick the rule stops
     * matching, which is the half of D106 that {@code SKIPPED -> PENDING} does
     * not reach, there being no {@code SYNCED -> SKIPPED} transition.
     *
     * <p><b>Both directions are decided when something is contested</b>, not
     * only the ones with fields to write. A divergence produces no write, so
     * read off {@code toWrite} alone the rules would not be consulted at all for
     * exactly the record whose fate they most affect.
     *
     * <p><b>And the links are part of what is decided</b>, which is why the
     * verdict is handed in here rather than acted on afterwards. A link change
     * is an operation on the receiving side like any other, and a divergence
     * over a link is the same question a divergence over a value is. Read off
     * the plan alone — which holds values and nothing else — a record whose only
     * change is a link would have no direction evaluated at all: the rules would
     * not be consulted, {@code everyDirectionForbidden} would answer false for
     * want of anything evaluated, and the pair would go to
     * {@code NEEDS_ATTENTION} over a divergence every direction of it is
     * suppressed for. The flows in this repository suppress {@code toExternal}
     * wholesale, so this is the ordinary path and not a corner of it.
     */
    private TickVerdict.Directions suppressDirectionsARuleForbids(
            TickVerdict.Plan plan,
            LinkChangeVerdict linkVerdict,
            Subject subject,
            SelectionMapping mapping,
            Optional<ExternalEntity> counterpart,
            DSLContext lockedContext) {

        long configVersion = subject.stored().version();
        // Which directions are closed is the verdict's (D135): the conflict
        // console shows the same answer. What is here is only what acting on
        // it takes — the skip gate's own bookkeeping, and the plan losing the
        // fields a closed direction would have carried.
        TickVerdict.Directions directions = TickVerdict.directions(
                TickVerdict.toDecide(plan, linkVerdict), mapping, subject.envelope(),
                // The rule decides on the record as its own system holds it: its
                // condition is written against native values, and a resolved
                // record would have it match a translation instead (D104, D106).
                from -> from == subject.here()
                        ? subject.record().entity().nativePayload()
                        : counterpart.map(ExternalEntity::nativePayload).orElse(null));
        directions.decisions().forEach((target, decided) -> {
            SkipGateOutcome gated = skipGate.act(
                    lockedContext, subject.pair(), decided.direction(), decided.decision(),
                    configVersion);
            reportRulesNobodyCouldEvaluate(gated, subject, target.other(), lockedContext);
        });
        directions.closed().forEach((target, why) -> {
            if (why == FieldVerdict.Closure.DIRECTION_CLOSED) {
                // Closed by the document — its source declared unpolled (FC-10,
                // D139) — and closed exactly as a rule closes it (APL-13): the
                // operation is dropped whole, values and link rows alike,
                // nothing about it advances in the snapshot, and it travels on
                // the first tick the direction opens again. Counted as
                // suppressed wherever a suppressed direction counts, so a
                // divergence is still presented while the other direction is
                // open (APL-5.4, CR-10) and held when it is not. Said to nobody
                // above DEBUG, unlike APL-11: that one is a direction the
                // document left open with nothing to carry in it, this one a
                // direction the document closed.
                LOG.debug("The direction into side {} is closed for pair {} — its source is not"
                        + " polled; its fields stay outstanding (APL-13)", target, subject.pair().id());
            } else {
                LOG.debug("A rule suppresses {} for pair {}; its fields stay outstanding (CD-7)",
                        directions.decisions().get(target).direction(), subject.pair().id());
            }
            plan.toWrite().remove(target);
        });
        return directions;
    }

    /**
     * Sends each direction's fields as one patch, computed by the flow's own
     * mapping for that direction (D106, APL-3).
     *
     * <p><b>What comes back is read out of the patch, never out of the plan.</b>
     * {@code patchOf} drops a field silently and for good reasons — the
     * receiving side declares no {@code write} for it, or the mapping could not
     * resolve a value and filed an incident instead — and a patch carrying one
     * field of three makes {@code patch().isPresent()} true all the same. Taken
     * as "the plan was carried out", the two the receiver never saw would be
     * written into the snapshot as agreed (APL-6.1), and every later comparison
     * would read the pair as settled on them: the change is then lost for good
     * and never offered again.
     *
     * @return what actually reached each side, which is what the snapshot may
     *         advance by (APL-6)
     */
    private Map<SideLabel, Map<String, JsonNode>> write(
            TickVerdict.Plan plan,
            Subject subject,
            SelectionMapping mapping,
            Registries registries,
            FlowConfigEnvelope envelope,
            DSLContext lockedContext) {

        Map<SideLabel, Map<String, JsonNode>> applied = new EnumMap<>(SideLabel.class);
        plan.toWrite().forEach((target, fields) -> {
            // The state the receiving side is being moved to: what the pair last
            // agreed on, with this direction's uncontested changes over it.
            // Never the source side's whole canonical record — that differs from
            // the snapshot in the contested fields and in the fields the *other*
            // side moved, and a patch built from it would overwrite both.
            Map<String, JsonNode> after = new LinkedHashMap<>(subject.snapshot().fields());
            after.putAll(fields);

            PatchComputation computed = computer.patchOf(mapping.side(target),
                    subject.snapshot().fields(), after,
                    registries.users(target), registries.enums(target));
            reportAll(computed.computations(), subject, target, lockedContext);
            computed.patch().ifPresent(patch -> {
                try {
                    connectors.forSide(envelope, target).update(subject.idOn(target), patch);
                } catch (TargetMissingException signal) {
                    // The side is known here and nowhere afterwards. Recovered
                    // by comparing the refusal's identifier against both sides
                    // of the pair, it is wrong whenever the two systems happen
                    // to number a record alike — two numeric identifier spaces
                    // meeting on "1234" is the ordinary case — and the addressed
                    // read that follows would then question the wrong system,
                    // find the record alive, and let a real deletion travel on
                    // as an unclassified permanent refusal that stops the flow.
                    throw new RefusedForWantOfATarget(target, signal);
                }
                Map<String, JsonNode> carried = new LinkedHashMap<>();
                patch.changes().stream()
                        .map(CanonFieldChange::canonField)
                        .filter(fields::containsKey)
                        .forEach(field -> carried.put(field, fields.get(field)));
                if (!carried.isEmpty()) {
                    applied.put(target, carried);
                    // The platform's whole purpose, and until this line the one
                    // event it never wrote down: a change crossing from one
                    // business system to the other. What was *not* carried was
                    // reported (just below), what was contested was reported,
                    // what was refused was reported — and a change that simply
                    // went through left no trace, so "did the platform write
                    // this, or did a person" was unanswerable from the log.
                    //
                    // INFO, and it is affordable there because a pair in
                    // agreement produces no patch at all: in a steady flow this
                    // is written once per record that actually moved, not once
                    // per record polled. The field *names* and never their
                    // values — a canonical value is business data, and D91's
                    // boundary is not re-argued per log line.
                    LOG.info("Flow {}: carried {} to side {} of pair {}",
                            subject.record().flowId(), carried.keySet(), target, subject.pair().id());
                }
                reportWhatThePatchLeftBehind(subject, target, fields, carried);
            });
        });
        return applied;
    }

    /**
     * Fields the plan meant for a side that the computed patch did not carry.
     *
     * <p>Said once per record rather than filed: the incident that explains
     * <em>why</em> a field was dropped has already been raised by
     * {@link #reportAll} where the mapping could not resolve it, and where the
     * side simply declares no {@code write} there is nothing wrong with the
     * record at all — it is a property of the document. What must not happen is
     * that the field advances in the snapshot, and it does not.
     */
    private static void reportWhatThePatchLeftBehind(
            Subject subject,
            SideLabel target,
            Map<String, JsonNode> planned,
            Map<String, JsonNode> carried) {

        if (carried.size() == planned.size()) {
            return;
        }
        Set<String> left = new LinkedHashSet<>(planned.keySet());
        left.removeAll(carried.keySet());
        LOG.info("Flow {}: the patch to side {} for pair {} did not carry {}; those fields stay"
                        + " outstanding in the snapshot and are offered again next cycle",
                subject.record().flowId(), target, subject.pair().id(), left);
    }

    /**
     * The snapshot this tick leaves behind: what was agreed before, moved on by
     * exactly what happened (APL-6).
     *
     * <p>A field the tick did not write does not move here — contested,
     * suppressed by a rule, or a deletion nothing carries — so an untransferred
     * change stays untransferred and is found again on the first tick something
     * can be done about it.
     */
    private Map<String, JsonNode> snapshotAfter(
            TickVerdict.Plan plan,
            Map<SideLabel, Map<String, JsonNode>> applied,
            Subject subject,
            SelectionMapping mapping,
            Registries registries,
            FlowConfigEnvelope envelope) {

        Map<String, JsonNode> advanced = new LinkedHashMap<>(subject.snapshot().fields());
        // No branch for a null value: `planOf` sends a converged field whose
        // agreed value is gone to `deletions` and returns, so nothing here ever
        // removes a field from the snapshot. That is the point — removing one
        // would erase what the pair last held on behalf of `deletions`, which
        // owns what a tombstone is (APL-3.3, D14) — and a branch for it would
        // read as the supported way a field leaves the snapshot.
        advanced.putAll(plan.converged());
        applied.forEach((target, fields) -> {
            Optional<Map<String, JsonNode>> stands =
                    asStoredBy(target, subject, mapping, registries, envelope);
            if (stands.isEmpty()) {
                // The receiving side answered `get` with nothing for a record it
                // has just accepted a write to. That is a replica or index still
                // catching up, or a refusal misread as an absence (CONN-21) —
                // never an authority on what the record now holds. Advancing on
                // it would file every applied field as agreed without one of
                // them having been read, which is APL-6.1 skipped for the whole
                // record and indistinguishable afterwards from the lawful "no
                // read declared" case below.
                LOG.warn("Flow {}: side {} served nothing for '{}' straight after accepting a write"
                                + " to it, so the snapshot of pair {} is not advanced by {} — the"
                                + " fields stay outstanding and are compared again next cycle",
                        subject.record().flowId(), target, subject.idOn(target),
                        subject.pair().id(), fields.keySet());
                return;
            }
            Map<String, JsonNode> stored = stands.get();
            fields.forEach((field, sent) -> {
                JsonNode kept = stored.get(field);
                if (kept == null) {
                    // The receiving side declares no read for this field, so
                    // there is nothing to read back and what was applied is the
                    // best account of it there is — the form D87 gives a
                    // creation.
                    advanced.put(field, sent);
                    return;
                }
                warnOnceIfItDidNotSurviveTheRoundTrip(subject, target, field, sent, kept);
                advanced.put(field, kept);
            });
        });
        return advanced;
    }

    /**
     * The receiving side as it stands after the write, in canonical terms.
     *
     * <p>One extra read per side actually written, and it is what makes APL-6.1
     * true: a system that stores a value in a shape of its own reports that
     * shape on the next poll, and a snapshot carrying what was <em>sent</em>
     * would read that report as somebody else's change and rewrite the record
     * every cycle.
     *
     * <p>The incidents of this canonization are deliberately not raised. It is
     * the same record the next cycle will read and report on if anything is
     * wrong with it; raised here as well, every unresolvable value on the
     * receiving side would be filed twice per tick.
     *
     * @return empty when the side served no record at all — which is not the
     *         same answer as a record with none of these fields in it, and the
     *         caller must not treat the two alike
     */
    private Optional<Map<String, JsonNode>> asStoredBy(
            SideLabel target,
            Subject subject,
            SelectionMapping mapping,
            Registries registries,
            FlowConfigEnvelope envelope) {

        return connectors.forSide(envelope, target).get(subject.idOn(target))
                .map(entity -> computer.canonOf(mapping.side(target), entity,
                        registries.users(target), registries.enums(target)).values());
    }

    /**
     * Writes the pair's new snapshot, its state, and the incident a divergence
     * owes — as one unit of work.
     *
     * <p>{@code FlowLock} hands a handler a plain connection, so these would
     * otherwise be three commits: a pair moved to {@code NEEDS_ATTENTION} with
     * no incident behind it is a pair an operator can see and cannot act on,
     * and an incident with the pair still {@code SYNCED} is a flow that goes on
     * writing the record the incident is about.
     *
     * <p>One transition, not two. A pair with something contested ends in
     * {@code NEEDS_ATTENTION} even if this same tick carried its uncontested
     * fields (APL-4): the self-transition to {@code SYNCED} stamps
     * {@code state_entered_at}, which the incident-closing session reads as
     * "this job carried the pair through" (OPS-9.4), and a pair still holding a
     * divergence was not carried through.
     */
    private void commit(
            Subject subject,
            TickVerdict.Plan plan,
            TickVerdict.Directions suppressed,
            Map<SideLabel, Map<String, JsonNode>> applied,
            Map<String, JsonNode> advanced,
            LinkChangeVerdict linkVerdict,
            Resolution resolution,
            DSLContext lockedContext) {

        boolean snapshotMoved = !advanced.equals(subject.snapshot().fields())
                || linkVerdict.movesTheBaseline();
        Set<String> contested = new LinkedHashSet<>(plan.contested());
        contested.addAll(linkVerdict.diverged());
        // What master decided and the patch did not carry is contested again,
        // and carries the reason the way out was closed. Read off the plan
        // alone, such a field would be settled by nothing at all and the
        // declaration would have made a divergence quieter than its absence
        // (CR-10.3).
        Map<String, UnresolvedBecause> residual = new LinkedHashMap<>(resolution.residual());
        for (String field : resolution.settledButNotCarried(applied)) {
            contested.add(field);
            residual.put(field, UnresolvedBecause.DIRECTION_SUPPRESSED);
        }
        boolean escalates = escalates(subject, contested, suppressed);
        List<DiscardedValue> confirmable = whatTheWriteConfirms(resolution, applied);
        // What an operator's decision made of each field it settled (DEC-7): a
        // link field is decided once its winning set is in the carrier, which
        // the pass writes; a value is carried out only where the patch carried
        // it, and refused where the way out closed on this very record.
        Set<String> notCarried = resolution.settledButNotCarried(applied);
        Map<OperatorDecision, Boolean> decidedOutcomes = new LinkedHashMap<>();
        resolution.byDecision().forEach((field, decision) ->
                decidedOutcomes.merge(decision, !notCarried.contains(field), Boolean::logicalAnd));
        if (!snapshotMoved && !escalates && linkVerdict.carriesNothing() && confirmable.isEmpty()
                && !resolution.masterWait().waits()) {
            settle(subject, decidedOutcomes, lockedContext);
            reportWhatNothingCarries(subject, plan);
            return;
        }
        lockedContext.transaction(configuration -> {
            // Built from the transaction's own context and never from the
            // caller's: EntityPairSnapshotRepository binds its DSLContext at
            // construction, so one built outside would write over the pool
            // rather than over the connection holding the flow's lock (D34).
            DSLContext unit = DSL.using(configuration);
            if (snapshotMoved) {
                new EntityPairSnapshotRepository(unit).save(linkVerdict.over(new EntityPairSnapshot(
                        subject.pair().id(), advanced, CanonCodec.fieldHashes(advanced),
                        subject.snapshot().links(), subject.snapshot().canonVersion())));
            }
            // The row the pass reads, written in the same unit of work as the
            // rest: a carrier row whose snapshot was rolled back would carry a
            // change against a baseline that never moved, and a snapshot
            // without the row would leave the change owed to nobody (LINK-24).
            boolean linksCarried = carry(subject, linkVerdict, suppressed, unit);
            // In the same unit of work as the snapshot the write advanced: "the
            // field is settled" and "the value it replaced is on the books"
            // cannot be allowed to come apart, and the count of master
            // resolutions is over confirmed rows alone (CR-8.2, CR-14).
            master.confirmDiscarded(unit, confirmable.stream()
                    .filter(row -> !row.kind().byAnOperator()).toList());
            decisions.confirmDiscarded(unit, confirmable.stream()
                    .filter(row -> row.kind().byAnOperator()).toList());
            settle(subject, decidedOutcomes, unit);
            if (linksCarried) {
                // A side taken on a pair with no links baseline whose set could
                // not travel on the pass that aligned the pair, because that
                // pass's row came from the other side (alignOnTheOperatorsWord):
                // it is carried out now, by the row that sends it.
                linkVerdict.carry().keySet().forEach(field -> subject.decided().takingASideOn(field)
                        .filter(decision -> decision.side() == linkVerdict.source())
                        .ifPresent(decision -> subject.decided().applied(unit, decision)));
            }
            waitForMastersTargets(subject, resolution.masterWait(), unit);
            // Read after the wait, never off `subject`: a pair master's targets
            // hold left SYNCED a line above, in this unit of work, and the
            // state the record was delivered in no longer says where it is.
            // Both branches below turn on it, and the one that forgets it asks
            // PairLifecycle for a way out of DEFERRED it refuses — a throw that
            // rolls the tick back on every delivery the owed re-read makes.
            boolean deferred = subject.pair().state() == PairState.DEFERRED
                    || resolution.masterWait().waits();
            if (escalates) {
                // A deferred pair is presented and not moved (APL-10.3). The way
                // out of DEFERRED is closed to a plain transition — the state
                // carries `deferred_from` and the operation rows behind it — and
                // extending D12 with DEFERRED -> NEEDS_ATTENTION would leave
                // those rows open where the expiry sweep, which walks DEFERRED,
                // no longer looks, and where PAIR-10 forbids recording any
                // further wait: rows nobody would ever execute. The transition
                // happens on the first comparison after the pair resumes.
                if (deferred) {
                    LOG.info("Pair {} of flow {} diverged on {} while it waits on a dependency;"
                                    + " the incident is raised and the pair stays DEFERRED (APL-10.3)",
                            subject.pair().id(), subject.record().flowId(), contested);
                } else {
                    lifecycle.transition(unit, subject.pair().id(), PairState.NEEDS_ATTENTION);
                }
                raiseDivergence(subject, contested, residual, unit);
            } else if ((!applied.isEmpty() || snapshotMoved) && !deferred) {
                // Not for a deferred pair, this tick's deferral on master's
                // targets included: the way out of DEFERRED is resumption,
                // never a plain transition.
                // A pass that wrote, or that moved the snapshot without writing
                // — both sides reached one value and the snapshot caught up
                // (§6.1 row 6) — is the pair going through, and the transition
                // is what incident closing reads as that (APL-14, OPS-9).
                // Marked on a write alone, a cause fixed so that nothing was
                // left to write — the value set by hand on the receiving side —
                // held its incident open for ever: the snapshot caught up, and
                // the next delivery is no move at all.
                lifecycle.transition(unit, subject.pair().id(), PairState.SYNCED);
            }
        });
        reportWhatNothingCarries(subject, plan);
    }

    /**
     * Records what became of the operator's decisions this pass carried out or
     * found the way out closed for (DEC-7), on the unit of work that advanced
     * the snapshot — "the field is settled" and "the decision was carried out"
     * cannot come apart.
     */
    private static void settle(Subject subject, Map<OperatorDecision, Boolean> outcomes, DSLContext unit) {
        outcomes.forEach((decision, carried) -> {
            if (carried) {
                subject.decided().applied(unit, decision);
            } else {
                subject.decided().notApplied(unit, decision, false,
                        UnresolvedBecause.DIRECTION_SUPPRESSED.errorType());
            }
        });
    }

    /**
     * Holds the pair on the targets master's set names and nobody pairs yet, and
     * owes master's side a re-read so the decision is taken on the tick that can
     * carry it out (LINK-14.3, LINK-21).
     *
     * <p>A wait already recorded is not recorded again: a pair waiting on a
     * master's target is read on every tick until the target arrives, and a
     * fresh row per read would be one more per tick for the whole of the wait.
     * The re-read is owed afresh every time, because the record is behind the
     * watermark and nothing else will ever deliver it again — the target
     * arriving does not edit the record that names it.
     */
    private void waitForMastersTargets(Subject subject, MasterWait wait, DSLContext unit) {
        if (!wait.waits()) {
            return;
        }
        Set<String> recorded = new LinkedHashSet<>();
        waits.unresolvedFor(unit, subject.pair().id())
                .forEach(operation -> recorded.add(operation.dependency()));
        for (String target : wait.targets()) {
            String key = org.tasksyncronizer.core.links.LinkDependency.on(wait.side(), target).key();
            if (!recorded.contains(key)) {
                lifecycle.defer(unit, subject.pair().id(), key);
            }
        }
        lifecycle.oweRereadAfresh(unit, subject.pair().id(), wait.side());
        LOG.info("Pair {} of flow {}: master's set names {} record(s) with no pair yet, so nothing is"
                        + " decided and nothing is journalled; the pair waits for them and master's"
                        + " side is read again (LINK-14.3)",
                subject.pair().id(), subject.record().flowId(), wait.targets().size());
    }

    /**
     * A link change no direction of this flow can carry, said out loud once per
     * flow and field (APL-11.2).
     *
     * <p>Once, because it is a property of the <b>document</b> and not of the
     * record: the absence of a {@code write} section is the same on every
     * record that carries the field, and a line per record per tick would say
     * the same thing a hundred times over. Not an incident, for the reason the
     * mapping that does not round-trip is not one: an incident is raised about
     * a record, and the threshold (OPS-11) would stop the flow over a defect of
     * configuration that costs edits rather than correctness.
     */
    private void reportWhatNoDirectionCanCarry(Subject subject, LinkChangeVerdict verdict) {
        for (String field : verdict.uncarriable()) {
            if (!warnedAboutUncarriableLinks.add(subject.record().flowId() + "|" + field)) {
                continue;
            }
            LOG.warn("Flow {}: a change to the link field '{}' arose on a side whose counterpart"
                            + " declares no write for it, so this flow cannot carry it in that"
                            + " direction. Nothing is written and the pair's links are left where"
                            + " they are — the field stays outstanding and is compared again every"
                            + " tick that reads the record, which is what a scalar in the same"
                            + " position does (APL-6.4, APL-11)",
                    subject.record().flowId(), field);
        }
    }

    /**
     * Puts what the receiving side is owed where the pass will find it
     * (LINK-24, LINK-25).
     *
     * <p>Replaced and never added to: the row is this tick's reading of the
     * record, and an older one left standing would have the pass write a target
     * the source has since dropped — or go on waiting for one it no longer
     * names, to the TTL and to {@code ERROR} (LINK-26).
     */
    /** @return whether the carrier row was written */
    private boolean carry(
            Subject subject, LinkChangeVerdict verdict, TickVerdict.Directions suppressed, DSLContext unit) {

        if (verdict.carriesNothing()) {
            return false;
        }
        if (suppressed.forbids(verdict.source().other())) {
            // The row is the operation, so a rule that suppresses the direction
            // suppresses the row — dropped whole rather than written and then
            // not executed, exactly as a direction's fields leave the plan
            // (D106, CD-7). Nothing advances in the baseline either, so the
            // change is still outstanding on the first tick the rule stops
            // matching. Left standing, the pass would write it: the pass reads
            // carrier rows, not skip rules.
            LOG.debug("A rule suppresses the direction pair {} owes {} in; the carrier row is not"
                            + " written and the change stays outstanding (D106, CD-7)",
                    subject.pair().id(), verdict.carriedFields());
            return false;
        }
        carrier.replace(unit, new PendingLinks(
                subject.pair().id(), subject.record().flowId(), subject.record().selection(),
                verdict.source(), verdict.carry()), LinkOrigin.APPLICATION);
        // And the waits are rebuilt under the new set (LINK-26). Left as they
        // were, the pair would go on waiting for a target the source no longer
        // names — to the deferred-work TTL and into ERROR, over a link nobody
        // asks to write any more. Withdrawn rather than resolved: nothing
        // appeared, and the two facts have separate columns for that reason.
        //
        // What is still wanted is read back off the pair's open rows and not off
        // this verdict, because a wait names a side and an identifier and
        // nothing else (D-U4): a wait the backfill's own row recorded for
        // another field is indistinguishable from one this row recorded, and
        // taken off this verdict alone it would be withdrawn by any link change
        // to any other field — resuming the pair, having it record the same wait
        // afresh, and resetting the TTL clock that was counting on it.
        Set<String> wanted =
                carrier.openTargetsOf(unit, subject.pair().id(), verdict.source());
        int withdrawn = waits.withdrawLinkWaitsExcept(
                unit, subject.pair().id(), verdict.source(), wanted, clock.instant());
        LOG.debug("Pair {} of flow {} owes {} on side {}; the pass writes it, and {} wait(s) it no"
                        + " longer has a subject for were withdrawn",
                subject.pair().id(), subject.record().flowId(),
                verdict.carriedFields(), verdict.source().other(), withdrawn);
        return true;
    }

    /**
     * Whether a divergence is presented to an operator, or held (APL-5, CD-7).
     *
     * <p>Held in exactly one case: every direction of this record is suppressed
     * by a skip rule. What an operator would then be shown is a choice between
     * two values neither of which this flow may write anywhere — and the pair
     * would leave {@code SYNCED} for good, so the day the rule stops matching
     * nothing would carry the change either. The fields stay outstanding
     * instead, and the divergence is found again by the tick that first runs
     * with the rule no longer matching.
     *
     * <p>With one direction still open the divergence is presented, and this is
     * the line the fix must not cross: the flows in this repository suppress
     * {@code toExternal} wholesale, and carrying the open direction's value over
     * the other side's edit because the other direction is closed would be a
     * master rule — declared outside the section master is declared in, without
     * immutability and without a counter, and erasing the receiving side's edit
     * silently (CR-10, APL-5).
     */
    private static boolean escalates(
            Subject subject, Set<String> contested, TickVerdict.Directions suppressed) {

        if (contested.isEmpty()) {
            return false;
        }
        if (!suppressed.everyDirectionForbidden()) {
            return true;
        }
        LOG.info("Pair {} of flow {} diverged on {}, and a rule suppresses every direction of it;"
                        + " the fields stay outstanding rather than the pair leaving SYNCED (CD-7)",
                subject.pair().id(), subject.record().flowId(), contested);
        return false;
    }

    /**
     * One incident per diverged <em>field</em> of the pair (APL-5.3 as amended).
     *
     * <p><b>The cause detail is hashed into the fingerprint the threshold groups
     * by</b> (OPS-4), and the threshold counts distinct pairs within one
     * fingerprint (OPS-11). A row naming the whole set therefore gives a pair
     * that diverged on {@code {title}} a different cause from one that diverged
     * on {@code {title, status}}: every pair becomes a cause of its own holding
     * exactly one pair, no threshold is ever reached, and
     * {@code v_incidents_by_cause} shows no spike however many records are
     * stuck. Nothing about a single pair may go into a detail, and a set of
     * fields is exactly that.
     *
     * <p>So the shape is {@code DeferredTtlExpiryHandler}'s: a wait on several
     * things is one incident per thing. A pair diverged on three fields raises
     * three rows, and the threshold still counts it once against each of the
     * three causes — {@code countDistinct(pair_id)} makes a row per field and a
     * row per pair the same number within one cause, which is the arithmetic the
     * earlier reading of APL-5.3 had the wrong way round.
     */
    private void raiseDivergence(
            Subject subject,
            Set<String> contested,
            Map<String, UnresolvedBecause> residual,
            DSLContext unit) {

        for (String field : new TreeSet<>(contested)) {
            UnresolvedBecause because =
                    residual.getOrDefault(field, UnresolvedBecause.NO_MASTER_DECLARED);
            incidents.raise(unit, RaisedIncident.onPair(
                    subject.record().flowId(), subject.record().selection(), subject.pair().id(),
                    subject.here(), subject.record().entity().id(), subject.counterpartId(),
                    IncidentDetail.of(IncidentClassifier.BOTH_SIDES_DIVERGED, Map.of(
                            "canonField", field,
                            "errorType", because.errorType(),
                            "message", "both sides moved away from the pair's snapshot on this"
                                    + " field, and it was not settled. Why is in errorType, not"
                                    + " here: the text of a detail is hashed into the fingerprint"
                                    + " the threshold groups by (OPS-4), so an explanation that is"
                                    + " reworded splits one cause into two"))));
        }
    }

    /**
     * The journal rows this tick's write earned the right to confirm (CR-8.2).
     *
     * <p><b>Read out of what actually reached the receiving side, never out of
     * the plan.</b> {@code patchOf} drops a field silently where the side
     * declares no {@code write} for it or the mapping could not resolve a value,
     * and a row confirmed on the strength of a patch the receiver never saw
     * would count a master resolution that did not happen (CR-14) — while the
     * value it says was overwritten is still standing in that system.
     */
    private static List<DiscardedValue> whatTheWriteConfirms(
            Resolution resolution, Map<SideLabel, Map<String, JsonNode>> applied) {

        Set<String> carried = new LinkedHashSet<>();
        applied.values().forEach(fields -> carried.addAll(fields.keySet()));
        return resolution.journalled().stream()
                .filter(row -> carried.contains(row.canonField()))
                .toList();
    }

    /**
     * A deletion this capability found and does not carry (APL-3.3, D14) —
     * whether it is one field a side stopped carrying, or the whole record one
     * side no longer serves.
     */
    private static void reportWhatNothingCarries(Subject subject, TickVerdict.Plan plan) {
        if (plan.deletions().isEmpty()) {
            return;
        }
        LOG.info("Pair {} of flow {} has {} field(s) that nothing can carry, because a side no"
                        + " longer holds them or no longer holds the record; transferring a"
                        + " deletion belongs to `deletions` and the snapshot keeps them outstanding",
                subject.pair().id(), subject.record().flowId(), plan.deletions().size());
    }

    /**
     * A value that did not survive the round trip, said out loud once per flow
     * and field.
     *
     * <p>Once, because the alternative is one line per record per tick — and
     * this is a property of the <em>mapping</em>, not of the record: every
     * record carrying that field is affected in the same way, and every one of
     * them will be written again on every cycle for as long as the mapping
     * stands. Not an incident: an incident is about a record, and the threshold
     * would stop a flow over a configuration defect that costs writes rather
     * than correctness.
     *
     * <p><b>The side is the one written to, and it is part of the key.</b> Both
     * directions pass through here — a change from the counterpart is applied to
     * the detected side — so naming {@code there()} would send an operator to
     * the system the value came <em>from</em> for half of them, which is the
     * miss {@code reportAll} derives its own side to avoid. And a field that
     * fails to round-trip on both sides is two mapping defects: keyed without
     * the side, the second is never named.
     */
    private void warnOnceIfItDidNotSurviveTheRoundTrip(
            Subject subject, SideLabel target, String field, JsonNode sent, JsonNode kept) {

        if (kept.equals(sent)
                || !warnedAboutRoundTrips.add(
                        subject.record().flowId() + "|" + target + "|" + field)) {
            return;
        }
        LOG.warn("Flow {}: '{}' canonizes differently on side {} after being written to it, so this"
                        + " flow will write that field again on every cycle. The mapping does not"
                        + " round-trip; the snapshot follows what the receiving system holds (APL-6.1)",
                subject.record().flowId(), field, target);
    }

    /**
     * One side's canonical state, with what the mapping could not resolve filed
     * as incidents about that side.
     */
    private CanonComputation canonOf(
            SideMapping side,
            ExternalEntity state,
            Registries registries,
            SideLabel label,
            Subject subject,
            DSLContext lockedContext) {

        CanonComputation computed = computer.canonOf(
                side, state, registries.users(label), registries.enums(label));
        reportAll(computed.computations(), subject, label, lockedContext);
        return computed;
    }

    /**
     * Turns what the mapping computed into what the platform does about it —
     * the same split {@code LoadCounterpartCreator} makes, and for the same
     * reason: the component returns outcomes and the caller decides what they
     * are (D135).
     *
     * @param side the side the cause is <em>about</em>: a read that failed is
     *             about the side the value came from, a write that failed about
     *             the side being written. Derived one way for both, half the
     *             incidents would send an operator to the wrong system
     */
    private void reportAll(
            List<FieldComputation> computations,
            Subject subject,
            SideLabel side,
            DSLContext lockedContext) {

        for (FieldComputation computation : computations) {
            if (!(computation instanceof FieldComputation.Evaluated evaluated)) {
                continue;
            }
            if (evaluated.outcome() instanceof MappingOutcome.Incident incident) {
                report(computation.field(), incident, subject, side, lockedContext);
            }
        }
    }

    private void report(
            MappedField field,
            MappingOutcome.Incident incident,
            Subject subject,
            SideLabel side,
            DSLContext lockedContext) {

        incidents.raise(lockedContext, RaisedIncident.onPair(
                subject.record().flowId(), subject.record().selection(), subject.pair().id(),
                subject.here(), subject.record().entity().id(), subject.counterpartId(),
                IncidentDetail.forMappedField(field, side, incident)));
    }

    /** Rules that could not be evaluated at all, as stored incidents (OPS-6.1). */
    private void reportRulesNobodyCouldEvaluate(
            SkipGateOutcome gated, Subject subject, SideLabel side, DSLContext lockedContext) {

        for (MappingOutcome.Incident incident : gated.incidents()) {
            incidents.raise(lockedContext, RaisedIncident.onPair(
                    subject.record().flowId(), subject.record().selection(), subject.pair().id(),
                    subject.here(), subject.record().entity().id(), subject.counterpartId(),
                    IncidentDetail.forDeclaredCode(
                            incident.code(), IncidentClassifier.VALUE_NOT_MAPPED, Map.of(
                                    "side", side.name(),
                                    "message", incident.detail()))));
        }
    }

    /**
     * The two registries each side resolves against, bound once per record.
     *
     * <p>Per tick and never held: an identity registry belongs to a system and
     * an enum dictionary to a pair of systems (D136), so neither belongs to the
     * mapping and neither may outlive the tick that read it (ENM-9) — which is
     * what lets a value added to a running flow's dictionary reach it on the
     * next cycle.
     */
    private final class Registries {

        private final Map<SideLabel, UserIdentityResolver> resolvers = new EnumMap<>(SideLabel.class);
        private final Map<SideLabel, EnumDictionary> enums = new EnumMap<>(SideLabel.class);

        Registries(FlowConfigEnvelope envelope, DSLContext lockedContext) {
            for (SideLabel side : SideLabel.values()) {
                resolvers.put(side, users.forSide(lockedContext, envelope, side));
                enums.put(side, dictionaries.forSide(lockedContext, envelope, side));
            }
        }

        UserIdentityResolver users(SideLabel side) {
            return resolvers.get(side);
        }

        EnumDictionary enums(SideLabel side) {
            return enums.get(side);
        }
    }
}
