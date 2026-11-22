package org.tasksyncronizer.core.attachments;

import com.fasterxml.jackson.databind.JsonNode;
import org.jooq.DSLContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tasksyncronizer.core.connector.AttachmentRef;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.CredentialRefusedException;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.PermissionDeniedException;
import org.tasksyncronizer.core.connector.TargetMissingException;
import org.tasksyncronizer.core.connector.TransientConnectorException;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.flowconfig.StoredFlowConfig;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.mapping.CanonFieldDeclaration;
import org.tasksyncronizer.core.mapping.MappingComputer;
import org.tasksyncronizer.core.mapping.SelectionMapping;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.IncidentDetail;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;
import org.tasksyncronizer.core.operatorconsole.IncidentThreshold;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;
import org.tasksyncronizer.core.orchestration.FlowJobHandler;
import org.tasksyncronizer.core.orchestration.FlowLockWindow;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairRepository;

import java.io.UncheckedIOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The attachment job: carries content present on one side of a pair to the
 * other, and holds the flow's advisory lock only while it reads what to do and
 * writes what it did (LINK-9, ORCH-3, D145).
 *
 * <p><b>Why this is a job kind of its own and not a step of the poll tick.</b>
 * D16 requires that attachment handling not block field synchronization, and a
 * step of the poll cycle would delay that cycle by exactly the time the bytes
 * take. A job kind entirely under the lock would satisfy D16 only in the sense
 * of "a stuck attachment does not park the pair", which is a reading that empties
 * the requirement of the thing it was written for.
 *
 * <p><b>What it works on is a carrier row, never a pair walked to.</b> Both
 * questions — what has no hash, and what one side holds and the other does not
 * — are one query per flow (LINK-28.4).
 *
 * <p><b>Its incident bookkeeping is its own</b> (LINK-33). The general rule
 * (OPS-9) closes incidents of «every pair a job carried through» and reads that
 * from the pair's state — which this job does not move, by the third condition
 * of ORCH-3. Followed here it would close {@code USER_NOT_MAPPED} on the
 * strength of an attachment having travelled, a correction nobody asked for. So
 * it closes the incident of <em>that pair and that cause</em> whose transfer
 * went through, and nothing else.
 */
public final class AttachmentTransferCycle implements FlowJobHandler {

    private static final Logger LOG = LoggerFactory.getLogger(AttachmentTransferCycle.class);

    /**
     * The two causes that cut a <b>pair</b> out of the transfer while they are
     * open and undecided (LINK-33.2).
     *
     * <p>{@code ATTACHMENT_TOO_LARGE} is deliberately not among them: it closes
     * the carrier's row instead, because its outcome is fixed and cutting the
     * pair out would stop the record's healthy attachments over one file the
     * limit is about and they are not (LINK-30.1).
     */
    private static final Set<IncidentClassifier> BLOCKING_CAUSES = Set.of(
            IncidentClassifier.ATTACHMENT_CONTENT_MISSING,
            IncidentClassifier.ATTACHMENT_TRANSFER_REFUSED);

    private final FlowConfigRepository configs;
    private final Connectors connectors;
    private final EntityPairRepository pairs;
    private final AttachmentRefRepository carrier;
    private final SyncIncidentRepository incidentsOpen;
    private final IncidentIntake incidents;
    private final IncidentThreshold threshold;
    private final AttachmentMetrics metrics;
    private final AttachmentTransferSettings settings;
    private final MappingComputer computer;
    private final Registries registries;
    private final Clock clock;

    public AttachmentTransferCycle(
            FlowConfigRepository configs,
            Connectors connectors,
            EntityPairRepository pairs,
            AttachmentRefRepository carrier,
            SyncIncidentRepository incidentsOpen,
            IncidentIntake incidents,
            IncidentThreshold threshold,
            AttachmentMetrics metrics,
            AttachmentTransferSettings settings,
            MappingComputer computer,
            Registries registries,
            Clock clock) {

        this.configs = Objects.requireNonNull(configs, "configs");
        this.connectors = Objects.requireNonNull(connectors, "connectors");
        this.pairs = Objects.requireNonNull(pairs, "pairs");
        this.carrier = Objects.requireNonNull(carrier, "carrier");
        this.incidentsOpen = Objects.requireNonNull(incidentsOpen, "incidentsOpen");
        this.incidents = Objects.requireNonNull(incidents, "incidents");
        this.threshold = Objects.requireNonNull(threshold, "threshold");
        this.metrics = Objects.requireNonNull(metrics, "metrics");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.computer = Objects.requireNonNull(computer, "computer");
        this.registries = Objects.requireNonNull(registries, "registries");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * The registries one side resolves against, which the addressed read on the
     * refusal path needs — and only it.
     *
     * <p>A port rather than a {@code DSLContext} reached for, and per call
     * rather than bound at construction: an identity registry belongs to a
     * system and an enum dictionary to a <em>pair</em> of systems, so neither
     * may outlive the tick that read it (ENM-9).
     */
    public interface Registries {

        org.tasksyncronizer.core.mapping.UserIdentityResolver users(
                DSLContext lockedContext, FlowConfigEnvelope envelope, SideLabel side);

        org.tasksyncronizer.core.mapping.EnumDictionary enums(
                DSLContext lockedContext, FlowConfigEnvelope envelope, SideLabel side);

        /** For a context that resolves nothing — a flat attachment reference needs neither. */
        static Registries empty() {
            return new Registries() {
                @Override
                public org.tasksyncronizer.core.mapping.UserIdentityResolver users(
                        DSLContext lockedContext, FlowConfigEnvelope envelope, SideLabel side) {
                    return org.tasksyncronizer.core.mapping.UserIdentityResolver.empty();
                }

                @Override
                public org.tasksyncronizer.core.mapping.EnumDictionary enums(
                        DSLContext lockedContext, FlowConfigEnvelope envelope, SideLabel side) {
                    return org.tasksyncronizer.core.mapping.EnumDictionary.empty();
                }
            };
        }
    }

    /** What ran without the window — for a caller with no lock to put down. */
    @Override
    public void run(UUID flowId, DSLContext lockedContext) {
        run(flowId, lockedContext, FlowLockWindow.neverReleased());
    }

    @Override
    public void run(UUID flowId, DSLContext lockedContext, FlowLockWindow window) {
        Optional<StoredFlowConfig> stored = configs.find(lockedContext, flowId);
        if (stored.isEmpty()) {
            return;
        }
        JsonNode document = stored.get().document();
        if (!AttachmentSettings.from(document).transferAttachments()) {
            // Scheduled for a flow that has since dropped the declaration. The
            // schedule is the surface's to change; this tick simply does
            // nothing, which is what a flow that declared nothing gets.
            return;
        }
        FlowConfigEnvelope envelope = FlowConfigEnvelope.of(document);

        Tally tally = new Tally();
        boolean failed = false;
        try {
            // A limit an operator raised brings its rows back by itself: the
            // intake creates none afresh, the carrier being a journal
            // (LINK-30.6).
            int reopened = carrier.reopenWithinLimit(lockedContext, flowId, settings.maxSizeBytes());
            if (reopened > 0) {
                LOG.info("Flow {}: {} attachment(s) closed by an earlier size limit are back in work",
                        flowId, reopened);
            }
            // Once per execution, with the membership decided in memory: a
            // query per pair is what OPS-9 already forbids of a job that closes
            // incidents.
            Set<UUID> blocked = incidentsOpen.pairsWithAnUndecidedIncident(
                    lockedContext, flowId, BLOCKING_CAUSES);
            carry(flowId, envelope, blocked, tally, new TickReads(), lockedContext, window);
        } catch (RuntimeException failure) {
            failed = true;
            throw failure;
        } finally {
            // On every outcome, including a refusal, and never in place of it:
            // a refusal at the level of the flow is exactly what makes a tick
            // throw, and a threshold evaluated only on the normal returns never
            // fires for the case it exists for (LINK-33.4, OPS-11).
            finish(flowId, document, tally, failed, lockedContext);
        }
    }

    private void carry(
            UUID flowId,
            FlowConfigEnvelope envelope,
            Set<UUID> blocked,
            Tally tally,
            TickReads reads,
            DSLContext lockedContext,
            FlowLockWindow window) {

        AttachmentBudget.Spend spend = settings.budget().spend();
        // Per side, the selections whose direction out of it is open — the
        // platform's one predicate (LINK-19, FC-10, D139), asked once per tick.
        // Attachments go only where the flow writes, and only out of a side it
        // polls; a closed direction leaves its rows in the carrier, to travel
        // when it opens.
        Map<SideLabel, Set<String>> carrying = SelectionMapping.selectionsCarryingFrom(envelope);
        for (StoredAttachmentRef reference
                : work(flowId, carrying, lockedContext, settings.budget())) {
            if (!spend.mayBeginAnother()) {
                // Between attachments and never inside one: a budget that cut a
                // transfer off half way would make an attachment larger than the
                // budget impossible to carry ever, with no progress, no incident
                // and no line in the log (LINK-9.7).
                break;
            }
            if (blocked.contains(reference.pairId())) {
                tally.blocked();
                continue;
            }
            carryOne(flowId, envelope, carrying, reference, spend, tally, reads, lockedContext, window);
        }
    }

    /**
     * What this flow owes: content nothing has identified, and content one side
     * lacks that has somewhere to go.
     *
     * <p>Identifying is not narrowed by direction, and must not be: whether a
     * reference on the receiving side already holds some content is exactly
     * what an open direction's upload waits to know (LINK-10.1), and the
     * receiving side is often the one a closed direction would start from.
     * What a row of a closed direction gets out of that is its hash and never
     * an upload — {@link #carryOne} asks the direction again, because hashing
     * and carrying are one call.
     */
    private List<StoredAttachmentRef> work(
            UUID flowId, Map<SideLabel, Set<String>> carryingFrom,
            DSLContext lockedContext, AttachmentBudget budget) {
        List<StoredAttachmentRef> work = new ArrayList<>(
                carrier.awaitingHash(lockedContext, flowId, budget.attachments()));
        work.addAll(carrier.awaitingTransfer(lockedContext, flowId, budget.attachments(), carryingFrom));
        return work;
    }

    private void carryOne(
            UUID flowId,
            FlowConfigEnvelope envelope,
            Map<SideLabel, Set<String>> carrying,
            StoredAttachmentRef reference,
            AttachmentBudget.Spend spend,
            Tally tally,
            TickReads reads,
            DSLContext lockedContext,
            FlowLockWindow window) {

        Optional<EntityPair> pair = pairs.find(lockedContext, reference.pairId());
        if (pair.isEmpty()) {
            return;
        }
        SideLabel target = reference.side().other();
        String targetId = pair.get().identity().idOn(target);
        if (targetId == null) {
            return;
        }
        // Read under the lock, used outside it: the carrier is a platform table
        // and nothing of the platform's is read or written while the lock is
        // down (ORCH-3, condition 1).
        List<StoredAttachmentRef> ofPair = reads.ofPair(carrier, lockedContext, reference.pairId());
        Set<String> counterpartHashes = hashesOn(ofPair, target);
        // What the opposite side holds is only knowable once every reference of
        // it has been identified. While one of them has no hash, this call
        // identifies and carries nothing: deciding against a partial answer is
        // how one file attached independently to both records ends up uploaded
        // a second time (LINK-10.1). The transfer, if it is still owed, is the
        // next tick's.
        //
        // And only along an open direction. A row reaches this call from the
        // hashing half of the work too, which is deliberately not narrowed by
        // direction — and the one call hashes *and* uploads, so a row of a side
        // the flow does not poll, taken in before the flag was set, would
        // otherwise travel the moment the counterpart's references were all
        // identified (LINK-19, D139). Hashed, it stays in the carrier and goes
        // by the transfer half once the direction opens.
        boolean directionOpen = carrying.getOrDefault(reference.side(), Set.of())
                .contains(pair.get().identity().selection());
        boolean mayUpload = directionOpen && ofPair.stream()
                .noneMatch(row -> row.side() == target && !row.hashed() && !row.closed());
        Connector from = connectors.forSide(envelope, reference.side());
        Connector to = connectors.forSide(envelope, target);

        AttachmentTransfer.Outcome outcome;
        try {
            outcome = window.outsideTheLock(() -> AttachmentTransfer.carry(
                    from, to, targetId, reference, counterpartHashes, mayUpload,
                    settings.maxSizeBytes()));
        } catch (TransientConnectorException e) {
            // To the retry tiers like everywhere else, with no incident: a
            // network blip is not an operator's errand (D19, D35, LINK-30.4).
            throw e;
        } catch (CredentialRefusedException e) {
            // Not a verdict about this pair, and the catch-all below would make
            // it one. A refused credential is a failure of the flow's access to
            // a system (CONN-21): let out, it becomes one flow-level
            // PERMISSION_DENIED at the job's boundary and counts towards the
            // threshold; caught here it would become a blocking incident on
            // *every* pair of the flow, each of which an operator would then
            // have to clear by hand with RETRY_CAUSE after rotating the token.
            throw e;
        } catch (UncheckedIOException e) {
            // This node's own disk — the spill file, not anybody's system. Read
            // as a permanent refusal by the receiving system it would send an
            // operator into the wrong system entirely, and park the pair over a
            // full disk here.
            throw e;
        } catch (TargetMissingException e) {
            // "There is no such content" — which is a dangling reference or an
            // attachment detached between the intake and the hashing, and the
            // two answer alike. One addressed read tells them apart, on the
            // refusal path only (LINK-30.2, LINK-30.5).
            spend.begunAndAbandoned();
            settleMissingContent(flowId, envelope, pair.get(), reference, tally, reads, lockedContext);
            return;
        } catch (PermissionDeniedException e) {
            spend.begunAndAbandoned();
            refused(flowId, pair.get(), reference, e, tally, lockedContext);
            return;
        } catch (RuntimeException e) {
            // Every other refusal of an attachment method: permanent as far as
            // this job can tell, and one incident per pair rather than a
            // refusal on every tick (LINK-30.3). Not let out: the rows are
            // selected in a stable order, so a throw here is a poison pill and
            // the same row is first in every batch for ever (APL-9, LINK-3).
            spend.begunAndAbandoned();
            refused(flowId, pair.get(), reference, e, tally, lockedContext);
            return;
        }

        if (outcome instanceof AttachmentTransfer.Outcome.TooLarge tooLarge) {
            spend.begunAndAbandoned();
            tooLarge(flowId, pair.get(), reference, tooLarge, tally, reads, lockedContext);
            return;
        }
        AttachmentTransfer.Outcome.Carried carried = (AttachmentTransfer.Outcome.Carried) outcome;
        spend.moved(carried.sizeBytes());
        recordWhatWasCarried(flowId, reference, target, carried, tally, reads, lockedContext);
    }

    /**
     * The write half, under the lock again — and against the carrier as it
     * stands now, never against what was read before the bytes moved (ORCH-3,
     * condition 2).
     *
     * <p>A pair that has gone in the meantime — deleted, its tombstone cleaned
     * up — leaves nothing written: a row inserted for it would resurrect what is
     * no longer there (LINK-9.3).
     */
    private void recordWhatWasCarried(
            UUID flowId,
            StoredAttachmentRef reference,
            SideLabel target,
            AttachmentTransfer.Outcome.Carried carried,
            Tally tally,
            TickReads reads,
            DSLContext lockedContext) {

        Optional<StoredAttachmentRef> current = carrier.find(lockedContext, reference.id());
        if (current.isEmpty()) {
            LOG.debug("Attachment {} of pair {} is gone; nothing of it is recorded",
                    reference.externalId(), reference.pairId());
            return;
        }
        if (!current.get().hashed()) {
            carrier.hashed(lockedContext, reference.id(), carried.sha256(), carried.sizeBytes());
            reads.written(reference.pairId());
        }
        AttachmentRef written = carried.written();
        if (written != null) {
            // The window between the upload and this row is the one this order
            // leaves open, and it is closed by content rather than by a second
            // upload: the next tick hashes the receiving side's attachments and
            // finds its own there (LINK-29.2).
            carrier.recordCarried(lockedContext, flowId, reference.pairId(), target,
                    new AttachmentReference(written.id(), reference.fileName(),
                            reference.contentType(), carried.sizeBytes()),
                    carried.sha256(), clock.instant());
            reads.written(reference.pairId());
            tally.carried(carried.sizeBytes());
            LOG.info("Flow {} pair {}: attachment carried {} → {} ({} bytes)",
                    flowId, reference.pairId(), reference.side(), target, carried.sizeBytes());
        } else {
            tally.alreadyThere();
        }
        // Only this pair and only this job's own causes: the general rule of
        // OPS-9 reads a pair's state as the mark of a job having carried it
        // through, and this job moves no pair state (LINK-33.1).
        closeOwnCauses(lockedContext, flowId, reference.pairId(), reads);
    }

    private static Set<String> hashesOn(List<StoredAttachmentRef> ofPair, SideLabel side) {
        Set<String> hashes = new LinkedHashSet<>();
        for (StoredAttachmentRef row : ofPair) {
            if (row.side() == side && row.sha256() != null) {
                hashes.add(row.sha256());
            }
        }
        return hashes;
    }

    /**
     * «There is no such content»: one addressed read of the record settles
     * which of the two it is.
     *
     * <p>The reference is still on the record — a dangling reference, which the
     * platform did not create and may not remove (LINK-30.2). The reference is
     * gone — the attachment was detached between the intake and the hashing, so
     * the row is withdrawn quietly and nothing is reported (LINK-30.5). The
     * extra read is on the refusal path only.
     */
    private void settleMissingContent(
            UUID flowId,
            FlowConfigEnvelope envelope,
            EntityPair pair,
            StoredAttachmentRef reference,
            Tally tally,
            TickReads reads,
            DSLContext lockedContext) {

        Naming naming = stillNamed(envelope, pair, reference, lockedContext);
        if (naming == Naming.GONE) {
            // The attachment was detached. Which of the two forms that takes
            // depends only on whether this row had been hashed by the time the
            // download was refused, and neither of them is a dangling reference
            // the source system needs looking at.
            if (carrier.withdrawUnhashed(lockedContext, reference.id()) > 0) {
                reads.written(reference.pairId());
                tally.withdrawn();
                LOG.debug("Attachment {} of pair {} was detached before it was hashed; its row is withdrawn",
                        reference.externalId(), reference.pairId());
                return;
            }
            // Hashed already, so the row may not be withdrawn: its hash is what
            // keeps the anti-join from carrying the file back from the opposite
            // side (LINK-28.5). Closed instead, and quietly — there is nothing
            // to carry, nothing dangling, and nowhere for an operator to go, so
            // cutting the pair out of the transfer over it would stop the
            // record's healthy attachments for a file somebody legitimately
            // removed.
            tally.closedAsGone();
            carrier.close(lockedContext, reference.id(), AttachmentClosure.CONTENT_GONE,
                    reference.sizeBytes(), clock.instant());
            reads.written(reference.pairId());
            LOG.debug("Attachment {} of pair {} was detached after it was hashed; its row is closed",
                    reference.externalId(), reference.pairId());
            return;
        }
        tally.failed();
        // The identifier is in the log line below and not in the detail: a
        // detail is hashed whole into the fingerprint the threshold groups by,
        // message included, so one per attachment makes every attachment a cause
        // of its own (OPS-4).
        incidents.raise(lockedContext, RaisedIncident.onPair(
                flowId, pair.identity().selection(), pair.id(), reference.side(),
                pair.identity().idOn(reference.side()), pair.identity().idOn(reference.side().other()),
                IncidentDetail.of(IncidentClassifier.ATTACHMENT_CONTENT_MISSING, Map.of(
                        "errorType", TargetMissingException.class.getSimpleName(),
                        "message", naming == Naming.NAMED
                                ? "the record still names this attachment and the system serves no"
                                        + " content for it; the reference is dangling in the source"
                                        + " system, where the platform neither created it nor may"
                                        + " remove it"
                                : "the system serves no content for this attachment and would not"
                                        + " say whether the record still names it — the record did"
                                        + " not read back, or reads back deleted, which is"
                                        + " `deletions`' question and not this job's"))));
        LOG.warn("Flow {} pair {}: no content for attachment {} on side {}",
                flowId, pair.id(), reference.externalId(), reference.side());
    }

    /** What the addressed read of LINK-30.5 found out about the reference. */
    private enum Naming {

        /** The record names it, and the system serves nothing for it: dangling. */
        NAMED,
        /** The record does not name it any more: detached. */
        GONE,
        /**
         * The record would not say — it did not read back, or reads back
         * deleted.
         *
         * <p>Told apart from {@link #NAMED} because the incident is read by a
         * person: «the record still names this attachment» sends them to look
         * for a reference that may not be there at all. Not folded onto
         * {@link #GONE} either — a record that is gone is {@code deletions}'
         * question, and withdrawing or closing the row over a read that says
         * nothing about attachments would erase the platform's own evidence.
         */
        UNANSWERED
    }

    /** Whether the record still names this reference — the addressed read of LINK-30.5. */
    private Naming stillNamed(
            FlowConfigEnvelope envelope,
            EntityPair pair,
            StoredAttachmentRef reference,
            DSLContext lockedContext) {

        Optional<ExternalEntity> read = connectors.forSide(envelope, reference.side())
                .get(pair.identity().idOn(reference.side()));
        if (read.isEmpty() || read.get().deleted()) {
            return Naming.UNANSWERED;
        }
        SelectionMapping mapping = SelectionMapping.of(envelope, pair.identity().selection());
        Map<String, JsonNode> values = computer.canonOf(
                        mapping.side(reference.side()), read.get(),
                        registries.users(lockedContext, envelope, reference.side()),
                        registries.enums(lockedContext, envelope, reference.side()))
                .values();
        for (CanonFieldDeclaration declaration : mapping.side(reference.side()).declarations()) {
            if (declaration.kind() != org.tasksyncronizer.core.connector.FieldKind.ATTACHMENT_REF) {
                continue;
            }
            for (AttachmentReference named : AttachmentReference.in(values.get(declaration.canonField()))) {
                if (named.externalId().equals(reference.externalId())) {
                    return Naming.NAMED;
                }
            }
        }
        return Naming.GONE;
    }

    private void refused(
            UUID flowId,
            EntityPair pair,
            StoredAttachmentRef reference,
            RuntimeException refusal,
            Tally tally,
            DSLContext lockedContext) {

        tally.failed();
        // The refusal's type, never the text the external system worded it in:
        // a connector words a refusal about the request it refused, so one
        // outage becomes a hundred causes of one pair each and the threshold
        // never fires (OPS-4).
        //
        // The attachment's identifier is out of the detail ENTIRELY, the message
        // included — and «it goes into the message» was the mistake worth
        // naming, because the message reads as free text and is not: the whole
        // detail is canonicalized and hashed into the fingerprint the threshold
        // groups by (IncidentDetail). One identifier in it and an integration
        // account short of one right on two hundred pairs gives two hundred
        // fingerprints of one pair each — the threshold never fires and
        // v_incidents_by_cause shows no spike, which is the exact defect OPS-4
        // exists to prevent. It goes to the log line below, where a repeated
        // value costs nothing.
        incidents.raise(lockedContext, RaisedIncident.onPair(
                flowId, pair.identity().selection(), pair.id(), reference.side(),
                pair.identity().idOn(reference.side()), pair.identity().idOn(reference.side().other()),
                IncidentDetail.of(IncidentClassifier.ATTACHMENT_TRANSFER_REFUSED, Map.of(
                        "errorType", refusal.getClass().getSimpleName(),
                        "message", "the receiving system refused to take an attachment of this"
                                + " record; the right is granted outside the platform, and a system"
                                + " with no attachment channel at all lands here too"))));
        LOG.warn("Flow {} pair {}: attachment {} refused by side {} ({})",
                flowId, pair.id(), reference.externalId(), reference.side().other(),
                refusal.getClass().getSimpleName());
    }

    private void tooLarge(
            UUID flowId,
            EntityPair pair,
            StoredAttachmentRef reference,
            AttachmentTransfer.Outcome.TooLarge outcome,
            Tally tally,
            TickReads reads,
            DSLContext lockedContext) {

        tally.closedByTheLimit();
        // The row and not the pair: the outcome is fixed, and cutting the pair
        // out would stop the record's healthy attachments over one file the
        // limit is about and they are not (LINK-30.1).
        carrier.close(lockedContext, reference.id(), AttachmentClosure.TOO_LARGE,
                outcome.observedSize(), clock.instant());
        reads.written(reference.pairId());
        // Neither the identifier nor the observed size is in the detail: both
        // differ per attachment and the whole detail is hashed into the cause's
        // fingerprint, so a mapping dragging somebody's megabyte file onto every
        // record would be a thousand causes of one pair each instead of one
        // problem (OPS-4). The size is on the row that was just closed, where
        // the pair card shows it (INSP-15), and both are in the log line.
        incidents.raise(lockedContext, RaisedIncident.onPair(
                flowId, pair.identity().selection(), pair.id(), reference.side(),
                pair.identity().idOn(reference.side()), pair.identity().idOn(reference.side().other()),
                IncidentDetail.of(IncidentClassifier.ATTACHMENT_TOO_LARGE, Map.of(
                        "errorType", "SizeLimitExceeded",
                        "message", "an attachment of this record is over this deployment's size"
                                + " limit; its row is closed with the size that was observed and"
                                + " comes back by itself if the limit is raised above it"))));
        LOG.info("Flow {} pair {}: attachment {} is {} bytes, over the limit of {}; its row is closed",
                flowId, pair.id(), reference.externalId(), outcome.observedSize(),
                settings.maxSizeBytes());
    }

    /**
     * Closes this job's own causes for one pair, and no other capability's
     * (LINK-33.1) — once per pair per tick.
     *
     * <p>Once, because a pair's forty attachments arrive consecutively and the
     * first of them closes whatever this job had open against it; asking again
     * per row is thirty-nine reads under the flow's lock that can only answer
     * «nothing».
     */
    private void closeOwnCauses(DSLContext lockedContext, UUID flowId, UUID pairId, TickReads reads) {
        if (!reads.firstCloseOf(pairId)) {
            return;
        }
        Boolean noRowOverTheLimit = null;
        for (var incident : incidentsOpen.openForPair(lockedContext, pairId)) {
            if (incident.classifier() == IncidentClassifier.ATTACHMENT_CONTENT_MISSING
                    || incident.classifier() == IncidentClassifier.ATTACHMENT_TRANSFER_REFUSED) {
                incidentsOpen.closeById(lockedContext, incident.id(), clock.instant());
            } else if (incident.classifier() == IncidentClassifier.ATTACHMENT_TOO_LARGE) {
                // Its question is answered only when no row of the pair stands closed by the
                // limit: a raised limit brought the file back and it travelled (LINK-30.6,
                // LINK-33.1). A pair's other, small attachment travelling answers nothing about
                // the one the limit closed, so the carrier is asked rather than the transfer.
                if (noRowOverTheLimit == null) {
                    noRowOverTheLimit = carrier.ofPair(lockedContext, pairId).stream()
                            .noneMatch(row -> AttachmentClosure.TOO_LARGE.equals(row.closedReason()));
                }
                if (noRowOverTheLimit) {
                    incidentsOpen.closeById(lockedContext, incident.id(), clock.instant());
                }
            }
        }
    }

    private void finish(
            UUID flowId, JsonNode document, Tally tally, boolean failed, DSLContext lockedContext) {

        try {
            metrics.carried(flowId, tally.carried, tally.bytes);
            metrics.blocked(flowId, tally.blockedPairs);
            metrics.closedByTheLimit(flowId, tally.closed);
            threshold.enforce(flowId, document, lockedContext);
            if (tally.eventful()) {
                LOG.info("Flow {} attachment tick: {}", flowId, tally);
            } else {
                LOG.debug("Flow {} attachment tick: {}", flowId, tally);
            }
        } catch (RuntimeException bookkeeping) {
            if (failed) {
                // The connector's refusal is the one worth having; this would
                // reach the scheduler in its place (OPS-9, OPS-11).
                LOG.warn("Attachment tick bookkeeping failed for flow {} while a failure was already"
                        + " travelling: {}", flowId, bookkeeping.getClass().getSimpleName());
                return;
            }
            throw bookkeeping;
        }
    }

    /**
     * What this tick has already read of the carrier, and whose causes it has
     * already closed.
     *
     * <p>Both queries select rows ordered by {@code pair_id}, so a record's
     * forty attachments arrive consecutively and asking per row is forty
     * identical reads of the same pair — under the flow's advisory lock, which
     * is the resource this job kind was separated out to spare (ORCH-3, D16).
     *
     * <p><b>One pair deep, and dropped the moment a row of that pair is
     * written.</b> Not an optimization detail: within one pair, a second row
     * carrying the same content must see the hash the first one just recorded on
     * the receiving side, or the same bytes are uploaded twice — which is the
     * ordinary case rather than a corner, because sferaTasks issues a fresh
     * identifier per upload and one file attached twice is two rows with one
     * hash (LINK-28.2). A memo kept across a write would put that second copy
     * there silently.
     *
     * <p>So <b>every</b> write to a carrier row drops what was read of its pair
     * — the hash, the recorded counterpart reference, a withdrawal and a
     * closure alike. Not all four can produce that defect today; requiring the
     * one rule of all of them is what keeps the next write from having to be
     * reasoned about.
     */
    private static final class TickReads {

        private UUID pairId;
        private List<StoredAttachmentRef> rows;
        private final Set<UUID> ownCausesClosed = new HashSet<>();

        List<StoredAttachmentRef> ofPair(
                AttachmentRefRepository carrier, DSLContext lockedContext, UUID of) {

            if (!of.equals(pairId)) {
                pairId = of;
                rows = carrier.ofPair(lockedContext, of);
            }
            return rows;
        }

        /** Forgets what was read of a pair, because a row of it has just been written. */
        void written(UUID of) {
            if (of.equals(pairId)) {
                pairId = null;
                rows = null;
            }
        }

        /** Whether this is the first transfer of that pair to go through this tick. */
        boolean firstCloseOf(UUID of) {
            return ownCausesClosed.add(of);
        }
    }

    /** What one tick did, for one line at the end of it. */
    private static final class Tally {

        private int carried;
        private long bytes;
        private int alreadyThere;
        private int blockedPairs;
        private int closed;
        private int withdrawn;
        private int closedAsGone;
        private int failed;

        private void carried(long moved) {
            carried++;
            bytes += moved;
        }

        private void alreadyThere() {
            alreadyThere++;
        }

        private void blocked() {
            blockedPairs++;
        }

        private void closedByTheLimit() {
            closed++;
        }

        private void withdrawn() {
            withdrawn++;
        }

        /** A reference detached after its row had been hashed (LINK-30.5). */
        private void closedAsGone() {
            closedAsGone++;
        }

        private void failed() {
            failed++;
        }

        /** Whether anything changed an external system, which is what INFO is for. */
        private boolean eventful() {
            return carried > 0 || closed > 0 || failed > 0;
        }

        @Override
        public String toString() {
            return carried + " carried (" + bytes + " bytes), " + alreadyThere + " already there, "
                    + blockedPairs + " held by an open incident, " + closed + " closed by the limit, "
                    + withdrawn + " withdrawn, " + closedAsGone + " closed as detached, "
                    + failed + " failed";
        }
    }
}
