package org.tasksyncronizer.core.changedetection;

import org.jooq.DSLContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tasksyncronizer.core.changeapplication.ConfiguredSelection;
import org.tasksyncronizer.core.changeapplication.DeletionTransfer;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.CredentialRefusedException;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.PermissionDeniedException;
import org.tasksyncronizer.core.connector.TransientConnectorException;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.StoredFlowConfig;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.initialload.LoadedRecord;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.IncidentDetail;
import org.tasksyncronizer.core.operatorconsole.IncidentIntake;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.OwedReread;
import org.tasksyncronizer.core.pair.PairState;

import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Carries out the re-reads a verdict on a pair's incident owed (CD-23, D150):
 * reads the owed side by address and hands the record to the same entry a
 * record of the overlap window reaches.
 *
 * <p><b>Why a tick has to read at all.</b> It delivers only the records of its
 * window, and a record behind the cursor comes to nobody any more — so a
 * verdict that waits for its record to arrive is carried out never, which issue
 * #92 measured: 33 pairs under one {@code VALUE_NOT_MAPPED} stayed open after an
 * applied {@code RETRY_CAUSE}. The precedents are the D69 sweep and the load's
 * pass over refused creations: an addressed read under the flow's lock (D34),
 * bounded by a budget of the tick's own.
 *
 * <p><b>A debt is spent by an answer, never by an attempt.</b> Each outcome of
 * the read is named. A record goes to the applying half and settles its debt
 * there. A transient refusal keeps the debt and raises nothing — the next tick
 * offers it again. A refusal the connector names as a missing right is
 * {@code PERMISSION_DENIED} against the pair, and one it could not name is
 * {@code REREAD_FAILED} (OPS-27); both settle the debt, since kept it would cost
 * an external call every tick for ever over one unreadable record, and the next
 * decision owes it again. «No such record» is a signal and never a verdict
 * (CONN-23): on a flow that carries deletions it reaches the applying half as a
 * side that no longer serves its record — the form DEL-8's confirming read
 * gives it — and on one that does not, nothing is concluded from it. A side the
 * document declares unpolled is answered by the document, before any read
 * (CD-21): the direction out of it is closed (APL-13), so reading would carry
 * nothing.
 *
 * <p><b>The boundary is around the read, and only the read.</b> What the
 * outcomes above classify is the owed side's own {@code get}; once it has
 * answered, the record is the entry's, and what the entry raises reaches the
 * tick exactly as it does from a record of the window. The applying half files
 * every refusal of the counterpart or of the write against the pair itself
 * (APL-9), so what gets past it is a flow-level signal or a defect of the
 * platform — never «the owed read was refused»: filed here, it would name the
 * side whose read went through, send an operator to the wrong system, and
 * settle a debt whose record never went through. The debt stands instead, and
 * the next tick offers it again.
 */
public final class OwedRereadStep implements OwedRereads {

    private static final Logger LOG = LoggerFactory.getLogger(OwedRereadStep.class);

    private final Connectors connectors;
    private final EntityPairRepository pairs;
    private final IncidentIntake incidents;
    private final DeletionTransfer deletions;
    private final Clock clock;

    public OwedRereadStep(
            Connectors connectors,
            EntityPairRepository pairs,
            IncidentIntake incidents,
            DeletionTransfer deletions,
            Clock clock) {

        this.connectors = Objects.requireNonNull(connectors, "connectors");
        this.pairs = Objects.requireNonNull(pairs, "pairs");
        this.incidents = Objects.requireNonNull(incidents, "incidents");
        this.deletions = Objects.requireNonNull(deletions, "deletions");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public int run(
            UUID flowId,
            StoredFlowConfig stored,
            FlowConfigEnvelope flow,
            RecordDelivery.Session delivery,
            int limit,
            Instant deadline,
            DSLContext lockedContext) {

        Objects.requireNonNull(delivery, "delivery");
        int answered = 0;
        Map<String, ConfiguredSelection> configured = new HashMap<>();
        for (OwedReread debt : pairs.owedRereads(lockedContext, flowId, limit)) {
            if (!clock.instant().isBefore(deadline)) {
                return answered;
            }
            if (!delivery.stillOwed(debt)) {
                continue;
            }
            if (reread(flowId, stored, flow, debt, delivery, configured, lockedContext)) {
                answered++;
            }
        }
        return answered;
    }

    /** @return whether the debt was answered in this call */
    private boolean reread(
            UUID flowId,
            StoredFlowConfig stored,
            FlowConfigEnvelope flow,
            OwedReread debt,
            RecordDelivery.Session delivery,
            Map<String, ConfiguredSelection> configured,
            DSLContext lockedContext) {

        String selection = debt.pair().identity().selection();
        if (!flow.polled(debt.side())) {
            // CD-23.6: the direction out of an unpolled side is closed (APL-13),
            // so a read would carry nothing — and the answer is the document's,
            // taken before any external call, the way the D69 sweep answers a
            // suppressed pair of such a side (CD-21).
            LOG.debug("Flow {}: side {} of pair {} owed a re-read and is declared unpolled; settled"
                    + " without a read (CD-23.6)", flowId, debt.side(), debt.pair().id());
            delivery.answered(debt, clock.instant(), lockedContext);
            return true;
        }
        // A tombstone owes a re-read only where an operator decided to restore
        // the record served again under it (DEC-4): the record goes to the one
        // entry, which meets the tombstone there (RST-3).
        boolean workable = debt.pair().state() == PairState.SYNCED
                || debt.pair().state() == PairState.DEFERRED
                || debt.pair().state() == PairState.DELETED;
        if (!flow.selections().contains(selection) || !workable || debt.externalId() == null) {
            // Nothing the applying half could do with the record: the selection
            // is gone from the document, or the pair has since left the states a
            // pass may work on (APL-10) — its new incident is what a next verdict
            // answers. Settled rather than read, or it is a read per tick for ever.
            LOG.debug("Flow {}: pair {} ({}) owes a re-read nothing could act on; settled without"
                    + " a read", flowId, debt.pair().id(), debt.pair().state());
            delivery.answered(debt, clock.instant(), lockedContext);
            return true;
        }

        Connector connector = connectors.forSide(flow, debt.side());
        Instant readAt = clock.instant();
        Optional<ExternalEntity> record;
        try {
            record = connector.get(debt.externalId());
        } catch (CredentialRefusedException e) {
            // About the account, not this record: the job's flow-level
            // boundary files it (OPS-3), exactly as the applying half lets it
            // through. Parked pair by pair it would take the flow into
            // incidents one record at a time.
            throw e;
        } catch (TransientConnectorException e) {
            // A refusal that will pass. The debt stands with its moment, so
            // the next tick offers it again first (PAIR-26.3); nothing is
            // raised, because nothing is wrong with the record.
            LOG.debug("Flow {}: re-reading side {} of pair {} met a transient refusal ({}); it is"
                            + " offered again next tick",
                    flowId, debt.side(), debt.pair().id(), e.getClass().getSimpleName());
            return false;
        } catch (PermissionDeniedException e) {
            refused(flowId, debt, IncidentClassifier.PERMISSION_DENIED, e,
                    "the integration account may not read this record, which a verdict owed a"
                            + " re-read; the right is granted outside the platform (D68)",
                    delivery, lockedContext);
            return true;
        } catch (RuntimeException e) {
            refused(flowId, debt, IncidentClassifier.REREAD_FAILED, e,
                    "a re-read this record was owed by a verdict was refused, and the connector"
                            + " could not name why; what the system said is in the log line that"
                            + " filed this (OPS-27)",
                    delivery, lockedContext);
            return true;
        }
        ConfiguredSelection resolved = configured.computeIfAbsent(
                selection, key -> ConfiguredSelection.of(stored, flow, key));

        if (record.isEmpty() || record.get().deleted()) {
            if (deletions.enabledFor(stored.document())) {
                // DEL-8's form: the applying half meets a side that no longer
                // serves its record, and what becomes of the pair is DEL-7's —
                // the conjunction of D76, decided in one place.
                LOG.info("Flow {}: side {} of pair {} no longer serves its record on a re-read a"
                                + " verdict owed; handing it to the applying half as DEL-8 does",
                        flowId, debt.side(), debt.pair().id());
                delivery.deliverAbsence(
                        new LoadedRecord(flowId, selection, debt.side(),
                                ExternalEntity.tombstone(debt.externalId(), readAt)),
                        resolved, readAt, lockedContext);
            } else {
                // CD-23.5: a signal and never a verdict (CONN-23). A flow that
                // declares no transfer of deletions reconciles nothing (DEL-13.1).
                LOG.info("Flow {}: side {} of pair {} did not serve its record on a re-read a verdict"
                                + " owed; the flow carries no deletions, so nothing is concluded and"
                                + " the debt is settled",
                        flowId, debt.side(), debt.pair().id());
                delivery.answered(debt, readAt, lockedContext);
            }
            return true;
        }
        delivery.deliver(stored, new LoadedRecord(flowId, selection, debt.side(), record.get()),
                connector, () -> resolved, readAt, lockedContext);
        return true;
    }

    /**
     * Files a refusal against the pair and settles the debt (CD-23).
     *
     * <p>The detail names the side and the refusal's <b>type</b> and never what
     * the system said: that text is about the request — a record number, a
     * time — and one outage would read as a cause per pair (RR-7.4, OPS-4). It
     * goes to the log, where the stack trace is worth more anyway.
     */
    private void refused(
            UUID flowId,
            OwedReread debt,
            IncidentClassifier classifier,
            RuntimeException refusal,
            String message,
            RecordDelivery.Session delivery,
            DSLContext lockedContext) {

        LOG.warn("Flow {}: re-reading side {} of pair {} was refused ({}); filed against the pair",
                flowId, debt.side(), debt.pair().id(), classifier, refusal);
        incidents.raise(lockedContext, RaisedIncident.onPair(
                flowId, debt.pair().identity().selection(), debt.pair().id(), debt.side(),
                debt.pair().identity().externalIdA(), debt.pair().identity().externalIdB(),
                IncidentDetail.of(classifier, Map.of(
                        "side", debt.side().name(),
                        "errorType", refusal.getClass().getSimpleName(),
                        "message", message))));
        delivery.answered(debt, clock.instant(), lockedContext);
    }
}
