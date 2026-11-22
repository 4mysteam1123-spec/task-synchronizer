package org.tasksyncronizer.api.conflictdecisions;

import io.swagger.v3.oas.annotations.Operation;
import org.jooq.DSLContext;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.tasksyncronizer.api.ConsoleController.DecisionAccepted;
import org.tasksyncronizer.core.conflictdecisions.PairDecisions;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.operatorconsole.ConsoleService;
import org.tasksyncronizer.core.operatorconsole.IncompleteResolutionException;
import org.tasksyncronizer.core.operatorconsole.Resolution;
import org.tasksyncronizer.core.operatorconsole.ResolutionRepository;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * The operator's decisions about one pair over HTTP (DEC-2 … DEC-5, D153).
 *
 * <p>Every path that writes inserts a {@code resolution} row and nothing else,
 * and answers {@code 202 Accepted}: the pair is moved by its flow's tick under
 * the flow's lock (OPS-8, D34), and a stopped flow has no ticks, which the
 * answer says (OPS-8.2). A refusal known on submission is {@code 409} with the
 * refusal's code as {@code reason}; nothing is written then.
 *
 * <p>Up on the console's own flag and bringing no security filter chain of its
 * own: which paths are open is declared by the module that owns the chain
 * (OPS-17.2).
 */
@RestController
@RequestMapping("/api/console")
public class ConflictDecisionsController {

    private final PairDecisions decisions;
    private final DSLContext dsl;
    private final ResolutionRepository resolutions;

    public ConflictDecisionsController(PairDecisions decisions, DSLContext dsl, ResolutionRepository resolutions) {
        this.decisions = Objects.requireNonNull(decisions, "decisions");
        this.dsl = Objects.requireNonNull(dsl, "dsl");
        this.resolutions = Objects.requireNonNull(resolutions, "resolutions");
    }

    @Operation(summary = "Take a side on the field this divergence is about",
            description = "A one-off master of one event of one pair (DEC-2, D153). Carries the hashes the"
                    + " comparison block showed; the tick carries the decision out only if a re-read"
                    + " finds the same values, and settles it STALE otherwise (DEC-6). The reason is"
                    + " required and kept on the decision, never in the incident (DEC-8).")
    @PostMapping("/incidents/{incidentId}/take-side")
    public ResponseEntity<DecisionAccepted> takeSide(
            @PathVariable UUID incidentId, @RequestBody TakeSideRequest request) {

        return accepted(decisions.takeSide(incidentId, request.sideLabel(), request.shownField(),
                request.reason()));
    }

    @Operation(summary = "Carry this contested deletion",
            description = "Stands in for D76's unmet condition for this pair alone, executed by the one"
                    + " deletion transfer under its own declarations (DEC-3). Carries the hash of the"
                    + " surviving record the comparison block showed (DEC-6); irreversible (D23).")
    @PostMapping("/incidents/{incidentId}/carry-deletion")
    public ResponseEntity<DecisionAccepted> carryDeletion(
            @PathVariable UUID incidentId, @RequestBody CarryDeletionRequest request) {

        return accepted(decisions.carryDeletion(incidentId, request.survivorHash(), request.reason()));
    }

    @Operation(summary = "Re-create this record on the side where it went",
            description = "The one rebinding and the one creation door, also on a flow that does not"
                    + " declare restore (DEC-4, RST-4, D152). Destroys nothing, so carries nothing shown.")
    @PostMapping("/incidents/{incidentId}/restore-record")
    public ResponseEntity<DecisionAccepted> restoreRecord(@PathVariable UUID incidentId) {
        return accepted(decisions.restoreRecord(incidentId));
    }

    @Operation(summary = "Read this pair again, both sides",
            description = "A debt on both sides of a pair with no incident to decide about (DEC-5, D150) —"
                    + " the pair's own way back, where the only other one is a watermark rewind for a"
                    + " whole side.")
    @PostMapping("/pairs/{pairId}/reread")
    public ResponseEntity<DecisionAccepted> reread(@PathVariable UUID pairId) {
        return accepted(decisions.rereadPair(pairId));
    }

    @Operation(summary = "Every decision ever taken about this pair, with its outcome",
            description = "Oldest first. A decision taken by a tick and not yet carried out has no outcome;"
                    + " STALE and REFUSED name their reason (DEC-7).")
    @GetMapping("/pairs/{pairId}/decisions")
    public List<Resolution> ofPair(@PathVariable UUID pairId) {
        return resolutions.forPair(dsl, pairId);
    }

    @Operation(summary = "The newest decision on each open incident of this flow, with its outcome",
            description = "What the incidents list shows beside each row (DEC-7, OPS-8.6): one read for"
                    + " the whole list. A decision taken by a tick and not yet carried out has no outcome.")
    @GetMapping("/flows/{flowId}/latest-decisions")
    public List<Resolution> lastOnOpenIncidents(@PathVariable UUID flowId) {
        return resolutions.lastOnOpenIncidents(dsl, flowId);
    }

    private static ResponseEntity<DecisionAccepted> accepted(ConsoleService.Decision decision) {
        return ResponseEntity.accepted().body(new DecisionAccepted(
                decision.resolutionId(), decision.flowIsRunning(),
                decision.flowIsRunning()
                        ? "accepted; the flow's next tick re-reads the pair and carries it out"
                        : "accepted, and it will not be applied until this flow is started:"
                                + " decisions are applied by a tick, and a stopped flow has none"));
    }

    /** The hashes of one field as the comparison block showed them. */
    public record Shown(String snapshot, String a, String b) {
    }

    /**
     * @param side   the side whose value stands, {@code A} or {@code B}
     * @param shown  what the comparison block showed — required, because a
     *               decision with nothing shown would be executed over whatever
     *               stands by the time the tick arrives (DEC-6)
     * @param reason why, in the operator's words (DEC-8)
     */
    public record TakeSideRequest(String side, Shown shown, String reason) {

        SideLabel sideLabel() {
            if (!"A".equals(side) && !"B".equals(side)) {
                throw new IncompleteResolutionException(
                        "a side is taken by naming it, A or B (DEC-2); '" + side + "' is neither");
            }
            return SideLabel.valueOf(side);
        }

        Resolution.ShownField shownField() {
            return shown == null ? null : new Resolution.ShownField(shown.snapshot(), shown.a(), shown.b());
        }
    }

    /**
     * @param survivorHash the surviving record as the comparison block showed it (DEC-6)
     * @param reason       why, in the operator's words (DEC-8)
     */
    public record CarryDeletionRequest(String survivorHash, String reason) {
    }
}
