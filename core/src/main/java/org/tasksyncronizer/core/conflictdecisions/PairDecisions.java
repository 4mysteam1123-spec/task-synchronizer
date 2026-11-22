package org.tasksyncronizer.core.conflictdecisions;

import com.fasterxml.jackson.databind.JsonNode;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.tasksyncronizer.core.deletions.DeletionsSettings;
import org.tasksyncronizer.core.flowadmin.FlowState;
import org.tasksyncronizer.core.flowadmin.FlowStateRepository;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.flowconfig.StoredFlowConfig;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.mapping.SelectionMapping;
import org.tasksyncronizer.core.operatorconsole.ConsoleService;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.JournalAction;
import org.tasksyncronizer.core.operatorconsole.OperatorJournal;
import org.tasksyncronizer.core.operatorconsole.Resolution;
import org.tasksyncronizer.core.operatorconsole.ResolutionRepository;
import org.tasksyncronizer.core.operatorconsole.SyncIncident;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;
import org.tasksyncronizer.core.operatorconsole.UnknownIncidentException;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairState;

import java.time.Clock;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * The four forms of decision about one pair, accepted on the console's surface
 * (DEC-2 … DEC-5, D153).
 *
 * <p><b>Accepted, never executed.</b> Each is a row of {@code resolution} and
 * nothing else (D57, D71, OPS-8): the pair is moved by its flow's tick under the
 * flow's advisory lock, through the same paths the master rule, the deletion
 * transfer and the restore take. This class takes no lock and writes nothing
 * but the row and its journal entry — the insertion arrives over HTTP, and a
 * lock here would queue it behind the very cycle that is failing.
 *
 * <p><b>Refused on submission wherever the answer is already known.</b> A
 * decision the tick could only refuse would read as "taken" to an operator who
 * never looks at its outcome. What can still change between submission and
 * tick — the sides, the document, the pair's state — is asked again by the
 * executor and settles the decision as {@code STALE} or {@code REFUSED}
 * (DEC-7).
 *
 * <p><b>The destructive two carry what the operator was shown.</b> The hashes
 * come from the comparison block of the pair card ({@code conflict-console},
 * OCC-5); a decision executed over whatever the side holds by the time the tick
 * reaches it would destroy an edit nobody saw (DEC-6).
 */
public final class PairDecisions {

    private static final Set<String> SIDE_TAKEABLE = Set.of("NoMasterDeclared", "NoLinkBaseline");
    private static final Set<String> CARRIABLE = Set.of("SurvivorMoved", "SurvivorObservedChanged");
    private static final Set<String> RESTORABLE =
            Set.of("RestoreNotEnabled", "RecordReturned", "SurvivorMoved", "SurvivorObservedChanged");
    private static final String ERROR_TYPE = "errorType";

    private final DSLContext dsl;
    private final SyncIncidentRepository incidents;
    private final ResolutionRepository resolutions;
    private final OperatorJournal journal;
    private final FlowStateRepository states;
    private final EntityPairRepository pairs;
    private final FlowConfigRepository configs;
    private final Connectors connectors;
    private final String actor;
    private final Clock clock;

    public PairDecisions(
            DSLContext dsl,
            SyncIncidentRepository incidents,
            ResolutionRepository resolutions,
            OperatorJournal journal,
            FlowStateRepository states,
            EntityPairRepository pairs,
            FlowConfigRepository configs,
            Connectors connectors,
            String actor,
            Clock clock) {

        this.dsl = Objects.requireNonNull(dsl, "dsl");
        this.incidents = Objects.requireNonNull(incidents, "incidents");
        this.resolutions = Objects.requireNonNull(resolutions, "resolutions");
        this.journal = Objects.requireNonNull(journal, "journal");
        this.states = Objects.requireNonNull(states, "states");
        this.pairs = Objects.requireNonNull(pairs, "pairs");
        this.configs = Objects.requireNonNull(configs, "configs");
        this.connectors = Objects.requireNonNull(connectors, "connectors");
        this.actor = Objects.requireNonNull(actor, "actor");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * "On the field this divergence is about, side {@code side}'s value stands"
     * (DEC-2).
     *
     * <p>The field is the incident's, read off its detail, and never one the
     * request names beside it: a decision about one field filed against another
     * field's incident would be executed over values nobody was shown.
     */
    public ConsoleService.Decision takeSide(
            UUID incidentId, SideLabel side, Resolution.ShownField shown, String reason) {

        SyncIncident incident = openIncident(incidentId, IncidentClassifier.BOTH_SIDES_DIVERGED);
        String errorType = incident.detail().fields().get(ERROR_TYPE);
        if ("DirectionSuppressed".equals(errorType)) {
            throw new DecisionRefusedException(DecisionRefusal.DIRECTION_SUPPRESSED,
                    "the way the value would travel is closed on this record; writing it would declare a"
                            + " direction outside the section that declares one (CR-7.2)");
        }
        if ("MasterWinsByAbsence".equals(errorType)) {
            throw new DecisionRefusedException(DecisionRefusal.MASTER_WINS_BY_ABSENCE,
                    "the winning value is an absence: carrying it means clearing the field on the other"
                            + " side, and this path clears nothing anywhere (CR-16.2)");
        }
        if (!SIDE_TAKEABLE.contains(errorType)) {
            throw notThisCause(incident, "a side is taken on a divergence left with NoMasterDeclared"
                    + " or NoLinkBaseline (DEC-2)");
        }
        Resolution resolution = Resolution.takeSide(incident.id(), incident.pairId(), incident.flowId(),
                actor, incident.detail().fields().get("canonField"), side, shown, reason);
        return accept(resolution, "TAKE_SIDE " + side + " on '" + resolution.canonField() + "' of pair "
                + incident.pairId() + ": " + reason);
    }

    /** "Carry this contested deletion over what the surviving side holds" (DEC-3). */
    public ConsoleService.Decision carryDeletion(UUID incidentId, String survivorHash, String reason) {
        SyncIncident incident = openIncident(incidentId, IncidentClassifier.DELETE_CONTESTED);
        if (!CARRIABLE.contains(incident.detail().fields().get(ERROR_TYPE))) {
            throw notThisCause(incident, "a deletion is carried where it met an edit — SurvivorMoved or"
                    + " SurvivorObservedChanged (DEC-3)");
        }
        SideLabel surviving = survivingSideOf(incident);
        JsonNode document = documentOf(incident.flowId());
        // Irreversible (D23), so none of the three is assumed: each is the
        // deletion path's own condition, read here because it is already known.
        if (!DeletionsSettings.from(document).transferDeletions()) {
            throw new DecisionRefusedException(DecisionRefusal.DELETIONS_NOT_DECLARED,
                    "this flow does not declare the transfer of deletions (\"deletions\":"
                            + " {\"transferDeletions\": true}), and a decision is not a second way to"
                            + " declare it (DEL-13)");
        }
        FlowConfigEnvelope envelope = FlowConfigEnvelope.of(document);
        if (!SelectionMapping.of(envelope, incident.selection()).carriesFrom(surviving.other())) {
            throw new DecisionRefusedException(DecisionRefusal.DIRECTION_SUPPRESSED,
                    "the way into side " + surviving + " is closed: this flow writes nothing there, or"
                            + " does not poll the side the deletion was found on (DEL-11.2, DEL-11.4)");
        }
        if (!supportsDeletion(envelope, surviving)) {
            throw new DecisionRefusedException(DecisionRefusal.DELETION_NOT_SUPPORTED,
                    "the connector of side " + surviving + " declares that its system serves no deletion"
                            + " (DEL-11.3)");
        }
        Resolution resolution = Resolution.carryDeletion(incident.id(), incident.pairId(), incident.flowId(),
                actor, surviving, survivorHash, reason);
        return accept(resolution, "CARRY_DELETION to side " + surviving + " of pair " + incident.pairId()
                + ": " + reason);
    }

    /** "Re-create this record on the side where it went" (DEC-4). */
    public ConsoleService.Decision restoreRecord(UUID incidentId) {
        SyncIncident incident = openIncident(incidentId, IncidentClassifier.DELETE_CONTESTED);
        String errorType = incident.detail().fields().get(ERROR_TYPE);
        if ("DirectionSuppressed".equals(errorType)) {
            throw new DecisionRefusedException(DecisionRefusal.DIRECTION_SUPPRESSED,
                    "the way into the side the record would be re-created on is closed; a pair rebound"
                            + " with nowhere to be created would wait for its permit for ever (RST-2.5)");
        }
        if (!RESTORABLE.contains(errorType)) {
            throw notThisCause(incident, "a record is restored on a contested deletion (DEC-4)");
        }
        SideLabel surviving = survivingSideOf(incident);
        FlowConfigEnvelope envelope = FlowConfigEnvelope.of(documentOf(incident.flowId()));
        if (!SelectionMapping.of(envelope, incident.selection()).carriesFrom(surviving)) {
            throw new DecisionRefusedException(DecisionRefusal.DIRECTION_SUPPRESSED,
                    "the way from side " + surviving + " into side " + surviving.other() + " is closed,"
                            + " so the record has nowhere to be re-created (RST-2.5)");
        }
        Resolution resolution = Resolution.restoreRecord(incident.id(), incident.pairId(), incident.flowId(), actor);
        return accept(resolution, "RESTORE_RECORD on side " + surviving.other() + " of pair " + incident.pairId());
    }

    /** "Read this pair again, both sides" (DEC-5). */
    public ConsoleService.Decision rereadPair(UUID pairId) {
        EntityPair pair = pairs.find(dsl, pairId).orElseThrow(() -> new DecisionRefusedException(
                DecisionRefusal.NO_SUCH_PAIR, "No pair " + pairId));
        DecisionRefusal refusal = switch (pair.state()) {
            case SYNCED, DEFERRED, ERROR, NEEDS_ATTENTION -> null;
            case PENDING -> DecisionRefusal.PAIR_PENDING;
            case SKIPPED -> DecisionRefusal.PAIR_SKIPPED;
            case DELETED -> DecisionRefusal.PAIR_DELETED;
        };
        if (refusal != null) {
            throw new DecisionRefusedException(refusal, whyNotReread(pair.state()));
        }
        return accept(Resolution.rereadPair(pairId, pair.flowId(), actor), "REREAD_PAIR on pair " + pairId);
    }

    private static String whyNotReread(PairState state) {
        return switch (state) {
            case PENDING -> "a pair in PENDING is the creation door's to finish, and CREATE_UNCONFIRMED is"
                    + " not retried (OPS-26)";
            case SKIPPED -> "a suppressed pair leaves SKIPPED by its rule, re-evaluated when the document"
                    + " changes (D69)";
            case DELETED -> "a tombstone belongs to reconciliation; a record served again under it is met"
                    + " there (RST-3)";
            default -> "a pair in " + state + " is not re-read";
        };
    }

    private SyncIncident openIncident(UUID incidentId, IncidentClassifier expected) {
        SyncIncident incident = incidents.find(dsl, incidentId)
                .orElseThrow(() -> new UnknownIncidentException(incidentId));
        if (incident.classifier() != expected || incident.pairId() == null) {
            throw notThisCause(incident, "this form decides about " + expected + " on one pair");
        }
        if (!incident.open()) {
            throw new DecisionRefusedException(DecisionRefusal.INCIDENT_CLOSED,
                    "the incident is closed — the pair went through, and what was shown is not what"
                            + " stands any more (DEC-6)");
        }
        return incident;
    }

    private static DecisionRefusedException notThisCause(SyncIncident incident, String what) {
        return new DecisionRefusedException(DecisionRefusal.NOT_THIS_CAUSE,
                what + "; this incident is " + incident.classifier()
                        + " with errorType " + incident.detail().fields().get(ERROR_TYPE));
    }

    /**
     * The side a contested deletion is about: the one that survived, which is
     * the side its incident names (DEL-7, RST-3).
     */
    private static SideLabel survivingSideOf(SyncIncident incident) {
        if (incident.side() == null) {
            throw notThisCause(incident, "a contested deletion names the side that survived");
        }
        return incident.side();
    }

    private JsonNode documentOf(UUID flowId) {
        return configs.find(dsl, flowId).map(StoredFlowConfig::document)
                .orElseThrow(() -> new DecisionRefusedException(DecisionRefusal.NO_DOCUMENT,
                        "flow " + flowId + " has no configuration document"));
    }

    private boolean supportsDeletion(FlowConfigEnvelope envelope, SideLabel side) {
        return connectors.forSide(envelope, side).capabilities().supportsDeletion();
    }

    /**
     * The row and its journal entry, one transaction — as {@link ConsoleService}
     * records every decision (D132) — and whether a tick will apply it soon.
     */
    private ConsoleService.Decision accept(Resolution resolution, String journalled) {
        UUID id = dsl.transactionResult(configuration -> {
            DSLContext tx = DSL.using(configuration);
            UUID accepted = resolutions.accept(tx, resolution, clock.instant());
            journal.record(tx, resolution.flowId(), JournalAction.DECISION_ACCEPTED, actor, journalled);
            return accepted;
        });
        boolean running = states.find(dsl, resolution.flowId())
                .filter(FlowState.ACTIVE::equals)
                .isPresent();
        return new ConsoleService.Decision(id, running);
    }
}
