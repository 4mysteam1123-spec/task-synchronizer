package org.tasksyncronizer.core.comments;

import com.fasterxml.jackson.databind.JsonNode;
import org.jooq.DSLContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tasksyncronizer.core.canon.CanonCodec;
import org.tasksyncronizer.core.connector.CommentDraft;
import org.tasksyncronizer.core.connector.CommentTextFormat;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.CredentialRefusedException;
import org.tasksyncronizer.core.connector.ExternalApiGuard;
import org.tasksyncronizer.core.connector.ExternalComment;
import org.tasksyncronizer.core.connector.RateLimitedException;
import org.tasksyncronizer.core.connector.TargetMissingException;
import org.tasksyncronizer.core.connector.TransientConnectorException;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.flowconfig.StoredFlowConfig;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.mapping.SelectionMapping;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.IncidentDetail;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;
import org.tasksyncronizer.core.operatorconsole.IncidentThreshold;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
import org.tasksyncronizer.core.operatorconsole.SyncIncident;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;
import org.tasksyncronizer.core.orchestration.FlowJobHandler;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The comment job: carries a comment written on one side of a pair to the
 * other — once, without a duplicate on a repeated tick or after an
 * interruption, and never back again (CMT-1, CMT-8).
 *
 * <p><b>A job kind of its own, under the flow's lock for its whole duration</b>
 * (D34). Not a step of the poll tick: reading comments costs a call per record,
 * which would spend the poll's budget, and a permanent refusal here would land
 * in the same tick as the field changes and their incident bookkeeping. Not the
 * attachment job either: that one puts the lock down while bytes move (D145,
 * ORCH-3), an exception that exists because a hundred megabytes under the lock
 * contradicts D16 — and a comment's text is not that.
 *
 * <p><b>The unit of work is a pair-side, and the text never outlives the tick
 * that read it.</b> The carrier stores identities and origins, never content
 * (CMT-2); so a pair-side is read, what is new in it taken in, and what has not
 * travelled written — in that tick, from that read.
 *
 * <p><b>Its incident bookkeeping is its own</b> (CMT-10, the form LINK-33
 * takes). The general rule (OPS-9) closes incidents of every pair a job carried
 * through and reads that off the pair's state, which this job does not move.
 * So it closes the incident of <em>that pair, that side and that cause</em>
 * whose question has been answered, and nothing else: a read refusal by a read
 * that went through; an unconfirmed write by no reservation on that side
 * waiting for a verdict any more; a refused write by the refused write turning
 * out to have landed, or by the receiving side holding everything owed to it
 * with nothing written to it unsettled — which is also how a verdict closes
 * one whose original was deleted, the way out the incident's own message
 * offers.
 */
public final class CommentTransferCycle implements FlowJobHandler {

    private static final Logger LOG = LoggerFactory.getLogger(CommentTransferCycle.class);

    /**
     * The causes that hold a pair while they are open and <b>undecided</b>
     * (CMT-10) — which is also what «after the operator's decision» means for a
     * reservation (CMT-9): an applied verdict newer than the incident's last
     * firing releases the pair, and a repeat of the refusal holds it again.
     */
    private static final Set<IncidentClassifier> OWN_CAUSES = Set.of(
            IncidentClassifier.COMMENT_READ_REFUSED,
            IncidentClassifier.COMMENT_TRANSFER_REFUSED,
            IncidentClassifier.COMMENT_UNCONFIRMED);

    private final FlowConfigRepository configs;
    private final Connectors connectors;
    private final CommentRefRepository carrier;
    private final CommentScanRepository scans;
    private final SyncIncidentRepository incidentsOpen;
    private final IncidentIntake incidents;
    private final IncidentThreshold threshold;
    private final CommentTransferSettings settings;
    private final Clock clock;

    /**
     * The pair each flow's previous tick reached — where the next tick's work
     * starts (CommentScanRepository#due).
     *
     * <p>Process-local and approximate by design, as the poll cycle's rotation
     * is: what it has to do is vary, so that no pair-side is always first when
     * the budget runs out and none that keeps failing is first on every tick. A
     * node that restarts begins again at the first pair, which costs nothing —
     * what it passed over was passed over for want of budget, not of a cursor.
     */
    private final ConcurrentHashMap<UUID, UUID> reached = new ConcurrentHashMap<>();

    public CommentTransferCycle(
            FlowConfigRepository configs,
            Connectors connectors,
            CommentRefRepository carrier,
            CommentScanRepository scans,
            SyncIncidentRepository incidentsOpen,
            IncidentIntake incidents,
            IncidentThreshold threshold,
            CommentTransferSettings settings,
            Clock clock) {

        this.configs = Objects.requireNonNull(configs, "configs");
        this.connectors = Objects.requireNonNull(connectors, "connectors");
        this.carrier = Objects.requireNonNull(carrier, "carrier");
        this.scans = Objects.requireNonNull(scans, "scans");
        this.incidentsOpen = Objects.requireNonNull(incidentsOpen, "incidentsOpen");
        this.incidents = Objects.requireNonNull(incidents, "incidents");
        this.threshold = Objects.requireNonNull(threshold, "threshold");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public void run(UUID flowId, DSLContext lockedContext) {
        Optional<StoredFlowConfig> stored = configs.find(lockedContext, flowId);
        if (stored.isEmpty()) {
            return;
        }
        JsonNode document = stored.get().document();
        CommentSettings declared = CommentSettings.from(document);
        if (!declared.transferComments()) {
            // Scheduled for a flow that has since dropped the declaration. The
            // schedule is the surface's to change; this tick does nothing,
            // which is what a flow that declared nothing gets (CMT-4.1).
            return;
        }
        FlowConfigEnvelope envelope = FlowConfigEnvelope.of(document);

        Tally tally = new Tally();
        boolean failed = false;
        try {
            // Once per execution, with the membership decided in memory: a
            // query per pair is what OPS-9 already forbids of a job that closes
            // incidents.
            TickIncidents own = new TickIncidents(lockedContext, flowId);
            Spend spend = new Spend(settings.writes());
            Set<String> absent = new HashSet<>();
            // Per side, the selections whose direction out of it is open — the
            // platform's one predicate (CMT-8, FC-10, D139), asked once per tick.
            Map<SideLabel, Set<String>> carrying = SelectionMapping.selectionsCarryingFrom(envelope);
            List<CommentWork> work = scans.due(lockedContext, flowId,
                    new CommentScanRepository.Filter(own.heldPairs(), own.unreadable(), carrying),
                    settings.pairSides(), reached.get(flowId));
            for (CommentWork unit : work) {
                if (!spend.mayWriteAnother()) {
                    // Between pair-sides and never inside a write; what is left
                    // selects itself again through its untransferred originals
                    // (CMT-8.2).
                    break;
                }
                // Before the look and not after it: a pair-side whose look
                // throws is exactly the one the next tick must not start with.
                reached.put(flowId, unit.pairId());
                look(flowId, envelope, carrying, declared, unit, own, spend, absent, tally, lockedContext);
            }
        } catch (RuntimeException failure) {
            failed = true;
            throw failure;
        } finally {
            // On every outcome, including a refusal, and never in place of it
            // (CMT-10, OPS-11).
            finish(flowId, document, tally, failed, lockedContext);
        }
    }

    /** One pair-side: read it, settle its reservations, take in, close, carry. */
    private void look(
            UUID flowId,
            FlowConfigEnvelope envelope,
            Map<SideLabel, Set<String>> carrying,
            CommentSettings declared,
            CommentWork unit,
            TickIncidents own,
            Spend spend,
            Set<String> absent,
            Tally tally,
            DSLContext lockedContext) {

        UUID pairId = unit.pairId();
        SideLabel here = unit.side();
        SideLabel there = here.other();

        // A selection the flow no longer declares is in no set, so nothing is
        // carried for its pairs — which is what the rest of the platform does
        // with such a pair too.
        boolean mayCarryFromHere = carrying.getOrDefault(here, Set.of()).contains(unit.selection());
        List<StoredComment> reservationsHere = carrier.reservationsOn(lockedContext, pairId, here);
        if (!mayCarryFromHere && reservationsHere.isEmpty()) {
            // Nothing read here could go anywhere, and nothing written here is
            // waiting to be recognized: no call, and no look recorded either
            // (CMT-8.5). The work query does not offer such a side any more;
            // this stays so that reaching it by some other road reads nothing
            // and leaves its mark to outlive the closed direction.
            return;
        }

        List<ExternalComment> read;
        try {
            read = connectors.forSide(envelope, here).listComments(unit.idOnSide());
        } catch (TargetMissingException e) {
            // A signal, never a verdict (CONN-23, CMT-8.6): no incident, no
            // conclusion about a deletion, and no asking again until a poll
            // delivers the record.
            scans.targetMissing(lockedContext, flowId, pairId, here, clock.instant());
            absent.add(absentKey(pairId, here));
            tally.targetMissing();
            return;
        } catch (TransientConnectorException | CredentialRefusedException e) {
            // A transient failure goes to the retry tiers (D19, D35); a refused
            // credential is the flow's access to a system and not a verdict
            // about this pair, so it becomes one flow-level incident at the
            // job's boundary rather than one per pair here (CONN-21).
            throw e;
        } catch (ConnectorException e) {
            tally.failed();
            raise(flowId, unit, here, IncidentClassifier.COMMENT_READ_REFUSED, e,
                    "the system refused, permanently, to say what comments this record has; the right"
                            + " is granted outside the platform, and a system whose API carries no"
                            + " comment resource with an identifier lands here too", own, lockedContext);
            // Not recorded as a look. While nobody has decided, the incident
            // itself takes this side out of work on every arm
            // (CommentScanRepository.Filter#unreadable) — a refusal about the
            // read would otherwise be repeated on every tick. Once somebody has,
            // whatever brought the side here — a mark, or never having been
            // looked at — brings it back, with no second record to keep in step.
            return;
        }
        own.close(pairId, here, IncidentClassifier.COMMENT_READ_REFUSED);

        Map<String, ExternalComment> byId = new LinkedHashMap<>();
        read.forEach(comment -> byId.put(comment.id(), comment));
        Map<String, ExternalComment> unknown = unknownOf(lockedContext, pairId, here, byId);

        boolean settled = settleReservations(flowId, unit, reservationsHere, unknown, own, tally, lockedContext);
        if (!settled) {
            // One of the unknown comments here may be the platform's own copy,
            // and it cannot tell which: taken in, it would be an original, and
            // an original travels back as somebody else's comment (CMT-9.2).
            //
            // The look is still recorded. Nothing a read could find settles a
            // reservation an incident is waiting on, so an unrecorded look is an
            // external call on every tick for as long as nobody decides — and
            // what brings the side back once somebody does is the reservation
            // itself, which selects its side the moment its pair is not held
            // (CommentScanRepository#due).
            scans.scanned(lockedContext, flowId, pairId, here, clock.instant());
            return;
        }
        takeIn(flowId, pairId, here, unknown, tally, lockedContext);
        List<StoredComment> owed = stillOwed(pairId, here, byId, tally, lockedContext);

        Carried outcome = Carried.EVERYTHING;
        if (mayCarryFromHere && !own.holds(pairId)
                && !unit.counterpartKnownAbsent() && !absent.contains(absentKey(pairId, there))) {
            outcome = carry(flowId, envelope, declared, unit, owed, byId, spend, own, absent, tally,
                    lockedContext);
            if (outcome != Carried.STOPPED_BY_A_REFUSAL && own.anyOpen(pairId)
                    && carrier.reservationsOn(lockedContext, pairId, there).isEmpty()) {
                // The receiving side holds everything this side owed it, and
                // nothing written to it waits to be recognized: a refusal it gave
                // earlier is answered — by a write that went through, or by the
                // original it was about having gone, which is the way out the
                // incident's own message offers (CMT-10). Not on each write, and
                // not while a refused write's reservation still stands: that
                // write's fate is not known yet, and a repeat of the refusal
                // belongs on the same row rather than on a fresh one (OPS-9).
                own.close(pairId, there, IncidentClassifier.COMMENT_TRANSFER_REFUSED);
            }
        }
        if (outcome != Carried.CUT_OFF_BY_THE_BUDGET) {
            // Taken down only when every original here is carried or is held
            // by something that has to be settled first — an incident, or a
            // receiving record that is not there (CMT-8). A pair-side the budget
            // cut off keeps its mark and comes back; one a refusal stopped does
            // not, because it would be read on every tick for as long as the
            // refusal stands, answering nothing.
            scans.scanned(lockedContext, flowId, pairId, here, clock.instant());
        }
    }

    /** How far the writing of one pair-side's originals got. */
    private enum Carried {
        /** Every original is written, or there was none. */
        EVERYTHING,
        /** The tick's write budget ran out part way (CMT-8.2). */
        CUT_OFF_BY_THE_BUDGET,
        /** A refusal raised an incident, or the receiving record is not there. */
        STOPPED_BY_A_REFUSAL
    }

    /** The comments just read that no carrier row of this side names yet. */
    private Map<String, ExternalComment> unknownOf(
            DSLContext lockedContext, UUID pairId, SideLabel side, Map<String, ExternalComment> read) {

        Set<String> known = carrier.externalIdsOn(lockedContext, pairId, side);
        Map<String, ExternalComment> unknown = new LinkedHashMap<>();
        read.forEach((id, comment) -> {
            if (!known.contains(id)) {
                unknown.put(id, comment);
            }
        });
        return unknown;
    }

    /**
     * Settles every reservation standing on this side against what was just
     * read — before anything is carried <b>from</b> it (CMT-9).
     *
     * <p>Among the comments no row names, exactly one whose text matches what
     * was sent confirms the reservation. Zero or more than one raises
     * {@code COMMENT_UNCONFIRMED}: writing again after a timeout is the
     * duplicate CMT-1.1 forbids, and choosing between two identical texts is
     * choosing whose comment to adopt. After an operator's decision the check
     * runs again, and zero then is their statement that the copy is not there.
     *
     * <p>The text comparison is bounded by one reservation and one window, and
     * may not become a deduplication.
     *
     * @return whether every reservation here is settled — and so whether the
     *         unknown comments of this side may be taken in
     */
    private boolean settleReservations(
            UUID flowId,
            CommentWork unit,
            List<StoredComment> reservations,
            Map<String, ExternalComment> unknown,
            TickIncidents own,
            Tally tally,
            DSLContext lockedContext) {

        UUID pairId = unit.pairId();
        SideLabel here = unit.side();
        boolean allSettled = true;
        // «Raised over» is a reservation an incident was raised about —
        // unconfirmed by the check, or left by a refused write (see
        // markUnconfirmed below and in `carry`).
        boolean raisedOverStillStands = false;
        boolean raisedOverSettled = false;
        boolean raisedOverFoundWritten = false;
        for (StoredComment reservation : reservations) {
            boolean raisedOver = reservation.unconfirmedAt() != null;
            List<ExternalComment> matches = new ArrayList<>();
            for (ExternalComment candidate : unknown.values()) {
                if (Objects.equals(reservation.sentDigest(),
                        digestOf(CommentText.comparable(candidate.text(), candidate.textFormat())))) {
                    matches.add(candidate);
                }
            }
            if (matches.size() == 1) {
                ExternalComment found = matches.get(0);
                carrier.confirm(lockedContext, reservation.id(), found.id());
                unknown.remove(found.id());
                raisedOverSettled |= raisedOver;
                raisedOverFoundWritten |= raisedOver;
                tally.confirmedByTheCheck();
                LOG.info("Flow {} pair {}: a comment written to side {} whose answer never came was"
                        + " found by its text and recorded", flowId, pairId, here);
                continue;
            }
            boolean decided = raisedOver && !own.holds(pairId);
            if (decided && matches.isEmpty()) {
                // The operator's repeat, and still nothing there: the copy is
                // not on this side, so the reservation goes and the original is
                // work again (CMT-9.3).
                carrier.dropReservation(lockedContext, reservation.id());
                raisedOverSettled = true;
                tally.reservationDropped();
                continue;
            }
            if (raisedOver && !decided) {
                // Raised already and still waiting for a verdict: nothing new to
                // say, and nothing here may be taken in meanwhile.
                raisedOverStillStands = true;
                allSettled = false;
                continue;
            }
            carrier.markUnconfirmed(lockedContext, reservation.id(), clock.instant());
            tally.unconfirmed();
            raise(flowId, unit, here, IncidentClassifier.COMMENT_UNCONFIRMED, null,
                    matches.isEmpty()
                            ? "a comment was sent to this record and its answer never came, and no"
                                    + " comment here matches the text that was sent; the platform"
                                    + " cannot tell «not written» from «written and reads back"
                                    + " differently», so a retry is the statement that it is not there"
                                    + " and writes it again"
                            : "a comment was sent to this record and its answer never came, and more"
                                    + " than one comment here matches the text that was sent; the"
                                    + " platform does not choose whose comment to adopt",
                    own, lockedContext);
            raisedOverStillStands = true;
            allSettled = false;
        }
        if (raisedOverSettled && !raisedOverStillStands) {
            // Nothing written to this side waits for a verdict any more, so the
            // question an unconfirmed write asked is answered. A refused write
            // is answered only if one of them turned out to have landed: one
            // that was dropped is owed again, and whether the receiving side
            // takes it this time is for the next write to say — on the row that
            // is still open, if it refuses again (CMT-10, OPS-9).
            own.close(pairId, here, IncidentClassifier.COMMENT_UNCONFIRMED);
            if (raisedOverFoundWritten) {
                own.close(pairId, here, IncidentClassifier.COMMENT_TRANSFER_REFUSED);
            }
        }
        return allSettled;
    }

    /** Takes in the comments of this side that no row names — insertion and only insertion. */
    private void takeIn(
            UUID flowId, UUID pairId, SideLabel side, Map<String, ExternalComment> unknown,
            Tally tally, DSLContext lockedContext) {

        List<ExternalComment> inOrder = new ArrayList<>(unknown.values());
        inOrder.sort(byCreation());
        Instant at = clock.instant();
        for (ExternalComment comment : inOrder) {
            carrier.record(lockedContext, flowId, pairId, side, comment.id(), at);
            tally.takenIn();
        }
    }

    /**
     * This side's originals that have not travelled and are still there to
     * travel — closing, on the way, the ones that are not in the read any more
     * (CMT-8.3). A travelled one is never closed — its row is what keeps the
     * copy recognized.
     *
     * <p>One read of the carrier for both answers, where closing and carrying
     * each asked for it.
     */
    private List<StoredComment> stillOwed(
            UUID pairId, SideLabel side, Map<String, ExternalComment> read, Tally tally,
            DSLContext lockedContext) {

        List<StoredComment> owed = new ArrayList<>();
        for (StoredComment original : carrier.untransferred(lockedContext, pairId, side)) {
            if (read.containsKey(original.externalId())) {
                owed.add(original);
                continue;
            }
            carrier.close(lockedContext, original.id(), CommentClosure.GONE_BEFORE_TRANSFER, clock.instant());
            tally.closedAsGone();
        }
        return owed;
    }

    /**
     * Writes this side's untransferred originals to the other side, oldest
     * first (CMT-8, CMT-9).
     *
     * @return how far it got, which decides whether the look is recorded
     */
    private Carried carry(
            UUID flowId,
            FlowConfigEnvelope envelope,
            CommentSettings declared,
            CommentWork unit,
            List<StoredComment> owed,
            Map<String, ExternalComment> read,
            Spend spend,
            TickIncidents own,
            Set<String> absent,
            Tally tally,
            DSLContext lockedContext) {

        UUID pairId = unit.pairId();
        SideLabel here = unit.side();
        SideLabel there = here.other();
        Connector receiving = connectors.forSide(envelope, there);
        CommentTextFormat format = receiving.capabilities().commentTextFormat();
        String sourceConnector = envelope.connectorOf(here);

        List<StoredComment> originals = new ArrayList<>(owed);
        originals.sort(Comparator.comparing(
                (StoredComment row) -> read.get(row.externalId()), byCreationNullsLast()));
        for (StoredComment original : originals) {
            ExternalComment comment = read.get(original.externalId());
            if (!spend.mayWriteAnother()) {
                return Carried.CUT_OFF_BY_THE_BUDGET;
            }
            // Everything that can fail on this node happens before the
            // reservation exists: a translation or a rendering that throws
            // leaves nothing to settle (CMT-9's «before sending»).
            String text = CommentText.translate(comment.text(), comment.textFormat(), format);
            if (declared.attribution() == CommentAttribution.HEADER) {
                text = AttributionHeader.prepend(text, format, comment, sourceConnector, settings.timeZone());
            }
            String digest = digestOf(CommentText.comparable(text, format));
            UUID reservation = carrier.reserve(
                    lockedContext, flowId, pairId, there, original.id(), digest, clock.instant());

            ExternalComment written;
            try {
                written = receiving.addComment(unit.idOnOther(), new CommentDraft(text, format));
            } catch (TargetMissingException e) {
                // The record written to is not there, so there is nothing the
                // reservation could ever be settled against (CMT-8.6).
                carrier.dropReservation(lockedContext, reservation);
                scans.targetMissing(lockedContext, flowId, pairId, there, clock.instant());
                absent.add(absentKey(pairId, there));
                tally.targetMissing();
                return Carried.STOPPED_BY_A_REFUSAL;
            } catch (RuntimeException e) {
                if (nothingWasWritten(e)) {
                    // CMT-9's closed list: nothing reached the system, or the
                    // system said it did not take the request at all — so
                    // nothing is waiting to be recognized, and the original is
                    // simply work again.
                    carrier.dropReservation(lockedContext, reservation);
                    throw e;
                }
                if (e instanceof TransientConnectorException) {
                    // Sent, outcome unknown: the reservation stays and the next
                    // tick settles it by the text (CMT-9, CONN-25.4).
                    throw e;
                }
                if (e instanceof ConnectorException refusal) {
                    // A permanent refusal. Sent, so the reservation stays — the
                    // closed list says so and a system could have written and
                    // answered badly — and it is marked as raised over, so that
                    // one verdict on this incident is what settles it: a repeat
                    // that finds nothing drops it and writes again, rather than
                    // costing a second errand under a second cause (CMT-9,
                    // CMT-10).
                    carrier.markUnconfirmed(lockedContext, reservation, clock.instant());
                    tally.failed();
                    raise(flowId, unit, there, IncidentClassifier.COMMENT_TRANSFER_REFUSED, refusal,
                            "the receiving system refused, permanently, to take a comment on this"
                                    + " record; the right is granted outside the platform, and a system"
                                    + " with no comment channel lands here too. Correct or delete the"
                                    + " original and retry: a corrected one travels as it now reads, a"
                                    + " deleted one stops being owed", own, lockedContext);
                    return Carried.STOPPED_BY_A_REFUSAL;
                }
                throw e;
            }
            carrier.confirm(lockedContext, reservation, written.id());
            spend.wrote();
            tally.carried();
        }
        return Carried.EVERYTHING;
    }

    /**
     * Whether a failed {@code addComment} is one after which the receiving
     * system certainly holds nothing — CMT-9's closed list, and the only
     * failures that drop a reservation.
     *
     * <p>Two kinds. The request never left this process — this guard's open
     * breaker or throttle, a connection never established
     * ({@link ExternalApiGuard#neverLeftThisProcess}). Or the system answered
     * that it did not take the request at all, in the two answers the contract
     * names: its call budget is spent ({@link RateLimitedException}, a
     * {@code 429}) and the request was not accepted as authenticated
     * ({@link CredentialRefusedException}, a {@code 401} — «has not been
     * applied», RFC 9110 §15.5.2). Counted as sent, either one left a
     * reservation no read could ever settle, and every tick of a rate limit
     * became a {@code COMMENT_UNCONFIRMED} for an operator to settle by hand.
     *
     * <p>What a connector does not name stays sent: a throttle it reports as a
     * plain transient failure — TFS reports its own that way — is
     * indistinguishable here from a response that never came.
     */
    static boolean nothingWasWritten(RuntimeException failure) {
        return ExternalApiGuard.neverLeftThisProcess(failure)
                || failure instanceof RateLimitedException
                || failure instanceof CredentialRefusedException;
    }

    /**
     * Raises one of this job's causes against one pair and side.
     *
     * <p>The detail carries the side and the refusal's <b>type</b> and nothing
     * else — never a comment's identifier, its text, or what the system said,
     * all of which differ per pair and are hashed into the fingerprint the
     * threshold groups by (OPS-4, RR-7.4). The identifiers go to the log line.
     */
    private void raise(
            UUID flowId,
            CommentWork unit,
            SideLabel side,
            IncidentClassifier cause,
            RuntimeException refusal,
            String message,
            TickIncidents own,
            DSLContext lockedContext) {

        incidents.raise(lockedContext, RaisedIncident.onPair(
                flowId, unit.selection(), unit.pairId(), side,
                idOn(unit, side), idOn(unit, side.other()),
                IncidentDetail.of(cause, Map.of(
                        "side", side.name(),
                        "errorType", refusal == null ? "Unconfirmed" : refusal.getClass().getSimpleName(),
                        "message", message))));
        own.raised(unit.pairId());
        LOG.warn("Flow {} pair {}: {} on side {}{}", flowId, unit.pairId(), cause, side,
                refusal == null ? "" : " (" + refusal.getClass().getSimpleName() + ")");
    }

    private static String idOn(CommentWork unit, SideLabel side) {
        return side == unit.side() ? unit.idOnSide() : unit.idOnOther();
    }

    private static String absentKey(UUID pairId, SideLabel side) {
        return pairId + "/" + side;
    }

    /**
     * This job's own open incidents, read once per execution and closed in
     * memory (CMT-10, the form the attachment job's once-per-pair closing
     * takes).
     *
     * <p>A query per closing is a query per comment carried, under the flow's
     * lock, to learn in all but the first that nothing is open. Healthy pairs
     * cost nothing here at all: they are in neither set.
     *
     * <p><b>A raise invalidates what was read about its pair</b>, and holds it
     * for the rest of the tick. A refused write on one side and the look at the
     * other side of the same pair happen in one tick, and the second has to see
     * the first: read as undecided because the tick began before it, the fresh
     * refusal's reservation would be settled as if an operator had decided on it.
     */
    private final class TickIncidents {

        private final DSLContext lockedContext;
        private final Set<UUID> held = new HashSet<>();
        private final Map<SideLabel, Set<UUID>> unreadable = new EnumMap<>(SideLabel.class);
        private final Map<UUID, List<SyncIncident>> open = new HashMap<>();
        private final Set<UUID> raisedThisTick = new HashSet<>();

        private TickIncidents(DSLContext lockedContext, UUID flowId) {
            this.lockedContext = lockedContext;
            for (SyncIncident incident : incidentsOpen.undecided(lockedContext, flowId, OWN_CAUSES)) {
                held.add(incident.pairId());
                if (incident.classifier() == IncidentClassifier.COMMENT_READ_REFUSED && incident.side() != null) {
                    unreadable.computeIfAbsent(incident.side(), side -> new HashSet<>()).add(incident.pairId());
                }
            }
            for (SyncIncident incident : incidentsOpen.openOf(lockedContext, flowId, OWN_CAUSES)) {
                open.computeIfAbsent(incident.pairId(), pair -> new ArrayList<>()).add(incident);
            }
        }

        Set<UUID> heldPairs() {
            return held;
        }

        Map<SideLabel, Set<UUID>> unreadable() {
            return unreadable;
        }

        /** Whether an undecided incident of this job holds the pair — as of now, not as of the tick's start. */
        boolean holds(UUID pairId) {
            return held.contains(pairId);
        }

        /** Whether the pair may have an open incident of this job at all; false costs nothing to act on. */
        boolean anyOpen(UUID pairId) {
            return open.containsKey(pairId) || raisedThisTick.contains(pairId);
        }

        void raised(UUID pairId) {
            held.add(pairId);
            raisedThisTick.add(pairId);
        }

        /** Closes this job's own cause for one pair and side — and no other capability's. */
        void close(UUID pairId, SideLabel side, IncidentClassifier cause) {
            if (raisedThisTick.remove(pairId)) {
                List<SyncIncident> ownOnly = new ArrayList<>();
                for (SyncIncident incident : incidentsOpen.openForPair(lockedContext, pairId)) {
                    if (OWN_CAUSES.contains(incident.classifier())) {
                        ownOnly.add(incident);
                    }
                }
                open.put(pairId, ownOnly);
            }
            List<SyncIncident> ofPair = open.get(pairId);
            if (ofPair == null) {
                return;
            }
            for (Iterator<SyncIncident> each = ofPair.iterator(); each.hasNext(); ) {
                SyncIncident incident = each.next();
                if (incident.classifier() == cause && incident.side() == side) {
                    incidentsOpen.closeById(lockedContext, incident.id(), clock.instant());
                    each.remove();
                }
            }
            if (ofPair.isEmpty()) {
                open.remove(pairId);
            }
        }
    }

    private void finish(
            UUID flowId, JsonNode document, Tally tally, boolean failed, DSLContext lockedContext) {

        try {
            threshold.enforce(flowId, document, lockedContext);
            if (tally.eventful()) {
                LOG.info("Flow {} comment tick: {}", flowId, tally);
            } else {
                LOG.debug("Flow {} comment tick: {}", flowId, tally);
            }
        } catch (RuntimeException bookkeeping) {
            if (failed) {
                // The connector's refusal is the one worth having; this would
                // reach the scheduler in its place (OPS-9, OPS-11).
                LOG.warn("Comment tick bookkeeping failed for flow {} while a failure was already"
                        + " travelling: {}", flowId, bookkeeping.getClass().getSimpleName());
                return;
            }
            throw bookkeeping;
        }
    }

    /**
     * SHA-256 of a comparable form (CMT-9) — what a reservation keeps instead
     * of the text it sent, in the one hex form the platform hashes to.
     */
    static String digestOf(String comparable) {
        return CanonCodec.hash(comparable.getBytes(StandardCharsets.UTF_8));
    }

    private static Comparator<ExternalComment> byCreation() {
        return Comparator.comparing(ExternalComment::createdAt, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(ExternalComment::id);
    }

    private static Comparator<ExternalComment> byCreationNullsLast() {
        return Comparator.nullsLast(byCreation());
    }

    /**
     * What one tick may still write. Never shared: one tick, one thread.
     *
     * <p>Writes only: how many pair-sides a tick looks at is bounded by the work
     * query's own limit, and a second count of the same thing here would be a
     * second number to keep in step with it.
     */
    private static final class Spend {

        private final int writes;
        private int written;

        private Spend(int writes) {
            this.writes = writes;
        }

        boolean mayWriteAnother() {
            return written < writes;
        }

        void wrote() {
            written++;
        }
    }

    /** What one tick did, for one line at the end of it — numbers, never texts. */
    private static final class Tally {

        private int carried;
        private int takenIn;
        private int closedAsGone;
        private int confirmedByTheCheck;
        private int reservationsDropped;
        private int unconfirmed;
        private int targetMissing;
        private int failed;

        void carried() {
            carried++;
        }

        void takenIn() {
            takenIn++;
        }

        void closedAsGone() {
            closedAsGone++;
        }

        void confirmedByTheCheck() {
            confirmedByTheCheck++;
        }

        void reservationDropped() {
            reservationsDropped++;
        }

        void unconfirmed() {
            unconfirmed++;
        }

        void targetMissing() {
            targetMissing++;
        }

        void failed() {
            failed++;
        }

        /** Whether anything changed an external system or needs a person — which is what INFO is for. */
        boolean eventful() {
            return carried > 0 || confirmedByTheCheck > 0 || unconfirmed > 0 || failed > 0;
        }

        @Override
        public String toString() {
            return carried + " carried, " + takenIn + " taken in, " + closedAsGone
                    + " closed as gone before travelling, " + confirmedByTheCheck
                    + " recognized by the reservation check, " + reservationsDropped
                    + " reservation(s) dropped, " + unconfirmed + " unconfirmed, " + targetMissing
                    + " record(s) not there, " + failed + " refused";
        }
    }
}
