package org.tasksyncronizer.core.operatorconsole;

import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * One operator decision, as it is accepted and as it reads back (D57, D71).
 *
 * <p>Accepted, not executed. The insertion arrives over HTTP and takes no
 * flow lock, so it cannot move a pair; a tick of the pair's own flow applies it
 * under that lock (D34, OPS-8). Until then the decision is pending, and that is
 * what the console must say — "accepted, will be applied", never "done".
 *
 * @param incidentId the cause this decides about. Decisions are taken against
 *                   an incident rather than a pair because there is one
 *                   incident row per cause (OPS-4), so one decision releases
 *                   every pair that cause holds. Null for the one form that is
 *                   about the flow rather than about a cause
 *                   ({@link ResolutionAction#REWIND_WATERMARK}) — naming a
 *                   bystanding incident there would have the tick retry its
 *                   pair and stamp its version on the way past, which nobody
 *                   asked for
 * @param pairId     the one pair the decision is about, for the forms that are
 *                   about one pair: the three destructive-or-restoring forms,
 *                   which name the incident as well, and
 *                   {@link ResolutionAction#REREAD_PAIR}, which names no
 *                   incident (DEC-1, DEC-5)
 * @param detail     what the form needs, in the vocabulary of that form: a
 *                   revision for {@link ResolutionAction#SKIP_REVISION}, and
 *                   nothing for {@link ResolutionAction#RETRY_CAUSE}
 * @param actor      the single account the surface has (D128) — recorded, and
 *                   never presented as an audit trail
 * @param acceptedAt when the decision was taken, which is null on a decision
 *                   not yet stored
 * @param appliedAt  when a tick consumed it, or null while it waits
 * @param outcome    what became of it once taken (DEC-7), or null while
 *                   nothing has — a form settled by its executor is taken by
 *                   one tick and settled by the delivery that meets it
 * @param outcomeReason the classified reason of a {@link DecisionOutcome#STALE}
 *                   or {@link DecisionOutcome#REFUSED} outcome
 */
public record Resolution(
        UUID id,
        UUID incidentId,
        UUID pairId,
        UUID flowId,
        ResolutionAction action,
        Map<String, String> detail,
        String actor,
        Instant acceptedAt,
        Instant appliedAt,
        DecisionOutcome outcome,
        String outcomeReason) {

    /** The key {@link ResolutionAction#SKIP_REVISION} names its revision under. */
    public static final String REVISION = "revision";

    /** The key {@link ResolutionAction#REWIND_WATERMARK} names its bound under. */
    public static final String BOUND = "bound";

    /** The key {@link ResolutionAction#REWIND_WATERMARK} names its reason under. */
    public static final String REASON = "reason";

    /** The key {@link ResolutionAction#TAKE_SIDE} names its field under. */
    public static final String CANON_FIELD = "canonField";

    /**
     * The key the side is named under: the side taken for
     * {@link ResolutionAction#TAKE_SIDE}, the surviving side for
     * {@link ResolutionAction#CARRY_DELETION}.
     */
    public static final String SIDE = "side";

    /** The keys of the hashes a destructive form was shown (DEC-6). */
    public static final String SNAPSHOT_HASH = "snapshotHash";
    public static final String HASH_A = "hashA";
    public static final String HASH_B = "hashB";
    public static final String SURVIVOR_HASH = "survivorHash";

    /**
     * The hashes of one field as the comparison block showed them (OCC-5,
     * DEC-6): the snapshot's and each side's, {@code null} where the corner held
     * no value. What a {@link ResolutionAction#TAKE_SIDE} is executed over, and
     * nothing else.
     */
    public record ShownField(String snapshot, String a, String b) {

        public String of(SideLabel side) {
            return side == SideLabel.A ? a : b;
        }
    }
    public Resolution {
        Objects.requireNonNull(flowId, "flowId");
        Objects.requireNonNull(action, "action");
        // The subject follows the form, here as in the column's own constraint:
        // a decision about a cause names one, and the rewind — which is about
        // the flow — must not, or "it relates to the flow" would rest on
        // nobody having filled the column in.
        boolean namesNoIncident = action == ResolutionAction.REWIND_WATERMARK
                || action == ResolutionAction.REREAD_PAIR;
        if (namesNoIncident != (incidentId == null)) {
            throw new IllegalArgumentException(
                    namesNoIncident
                            ? "a " + action + " is about the flow or a pair and names no incident (OPS-8)"
                            : "a " + action + " decides about an incident and has to name one (OPS-8)");
        }
        boolean namesAPair = action == ResolutionAction.REREAD_PAIR || action.settledByItsExecutor();
        if (namesAPair != (pairId != null)) {
            throw new IllegalArgumentException(
                    namesAPair
                            ? "a " + action + " is about one pair and has to name it (DEC-1)"
                            : "a " + action + " names no pair: its subject is the cause or the flow (OPS-8)");
        }
        detail = Map.copyOf(Objects.requireNonNull(detail, "detail"));
        Objects.requireNonNull(actor, "actor");
    }

    /** "The cause is gone; try what it was holding" (OPS-10). */
    public static Resolution retryCause(UUID incidentId, UUID flowId, String actor) {
        return new Resolution(null, incidentId, null, flowId, ResolutionAction.RETRY_CAUSE,
                Map.of(), actor, null, null, null, null);
    }

    /**
     * "Skip this one revision and go on from the next" (D115).
     *
     * @throws IllegalArgumentException if no revision is named. A revision skip
     *         that names none is not a narrower decision, it is a decision with
     *         no subject — accepted, it would be read by the replay as skipping
     *         whichever revision it happens to be stopped on next
     */
    public static Resolution skipRevision(
            UUID incidentId, UUID flowId, String actor, String revision) {

        if (revision == null || revision.isBlank()) {
            throw new IncompleteResolutionException(
                    "a " + ResolutionAction.SKIP_REVISION + " names the revision it skips (D115);"
                            + " without one there is nothing for the replay to resume after");
        }
        return new Resolution(null, incidentId, null, flowId, ResolutionAction.SKIP_REVISION,
                Map.of(REVISION, revision), actor, null, null, null, null);
    }

    /**
     * "Read this flow's window again from here, because …" (APL-7).
     *
     * <p>Both parts are required, and neither is defaulted. A rewind with no
     * bound is a cursor moved to wherever the applier happened to look; one
     * with no reason is a cursor that moved backwards with nothing in the
     * journal saying why, which is the thing that was indistinguishable from a
     * lost cursor and the reason no lever existed at all.
     *
     * @throws IllegalArgumentException if the bound or the reason is missing
     */
    public static Resolution rewindWatermark(
            UUID flowId, String actor, Instant bound, String reason) {

        if (bound == null) {
            throw new IncompleteResolutionException(
                    "a " + ResolutionAction.REWIND_WATERMARK + " names the bound it winds back to"
                            + " (APL-7.2); without one there is nothing to wind back to and the"
                            + " default would be a cursor moved by nobody's decision");
        }
        if (reason == null || reason.isBlank()) {
            throw new IncompleteResolutionException(
                    "a " + ResolutionAction.REWIND_WATERMARK + " records why it was taken (APL-7);"
                            + " a cursor that moved backwards with no reason in the journal reads"
                            + " exactly like a cursor that was lost");
        }
        return new Resolution(null, null, null, flowId, ResolutionAction.REWIND_WATERMARK,
                Map.of(BOUND, bound.toString(), REASON, reason), actor, null, null, null, null);
    }

    /**
     * "On this field of this pair, side {@code side}'s value stands" (DEC-2).
     *
     * @param shown  the hashes the comparison block showed — the decision is
     *               carried out over these and nothing else (DEC-6)
     * @param reason why, in a person's words; required, and kept on the decision
     *               and never in the incident's detail, which is hashed into the
     *               fingerprint (DEC-8, OPS-4)
     * @throws IncompleteResolutionException if the field, the side, the shown
     *         hashes or the reason is missing
     */
    public static Resolution takeSide(
            UUID incidentId, UUID pairId, UUID flowId, String actor,
            String canonField, SideLabel side, ShownField shown, String reason) {

        if (canonField == null || canonField.isBlank() || side == null || shown == null) {
            throw new IncompleteResolutionException(
                    "a " + ResolutionAction.TAKE_SIDE + " names the field, the side it takes and the"
                            + " values it was shown (DEC-2, DEC-6)");
        }
        requireReason(ResolutionAction.TAKE_SIDE, reason);
        Map<String, String> detail = new LinkedHashMap<>();
        detail.put(CANON_FIELD, canonField);
        detail.put(SIDE, side.name());
        putIfPresent(detail, SNAPSHOT_HASH, shown.snapshot());
        putIfPresent(detail, HASH_A, shown.a());
        putIfPresent(detail, HASH_B, shown.b());
        detail.put(REASON, reason);
        return new Resolution(null, incidentId, pairId, flowId, ResolutionAction.TAKE_SIDE,
                detail, actor, null, null, null, null);
    }

    /**
     * "Carry this contested deletion over what side {@code surviving} holds"
     * (DEC-3).
     *
     * @param survivorHash the hash of the surviving record the operator was
     *                     shown (DEC-6)
     * @throws IncompleteResolutionException if the side, the hash or the reason
     *         is missing
     */
    public static Resolution carryDeletion(
            UUID incidentId, UUID pairId, UUID flowId, String actor,
            SideLabel surviving, String survivorHash, String reason) {

        requireReason(ResolutionAction.CARRY_DELETION, reason);
        if (surviving == null || survivorHash == null || survivorHash.isBlank()) {
            throw new IncompleteResolutionException(
                    "a " + ResolutionAction.CARRY_DELETION + " names the surviving side and the state"
                            + " of it the operator was shown (DEC-6)");
        }
        return new Resolution(null, incidentId, pairId, flowId, ResolutionAction.CARRY_DELETION,
                Map.of(SIDE, surviving.name(), SURVIVOR_HASH, survivorHash, REASON, reason),
                actor, null, null, null, null);
    }

    /**
     * "Re-create this record where it went" (DEC-4). Nothing is destroyed, so
     * nothing shown is carried and no reason is required.
     */
    public static Resolution restoreRecord(UUID incidentId, UUID pairId, UUID flowId, String actor) {
        return new Resolution(null, incidentId, pairId, flowId, ResolutionAction.RESTORE_RECORD,
                Map.of(), actor, null, null, null, null);
    }

    /** "Read this pair again, both sides" (DEC-5). */
    public static Resolution rereadPair(UUID pairId, UUID flowId, String actor) {
        return new Resolution(null, null, pairId, flowId, ResolutionAction.REREAD_PAIR,
                Map.of(), actor, null, null, null, null);
    }

    private static void requireReason(ResolutionAction action, String reason) {
        if (reason == null || reason.isBlank()) {
            throw new IncompleteResolutionException(
                    "a " + action + " destroys somebody's edit and records the reason a person gave"
                            + " for it (DEC-8); without one the journal says what was lost and not why");
        }
    }

    private static void putIfPresent(Map<String, String> detail, String key, String value) {
        if (value != null) {
            detail.put(key, value);
        }
    }

    /** The field a {@link ResolutionAction#TAKE_SIDE} is about. */
    public String canonField() {
        return detail.get(CANON_FIELD);
    }

    /** The side taken, or the surviving side of a carried deletion. */
    public SideLabel side() {
        String side = detail.get(SIDE);
        return side == null ? null : SideLabel.valueOf(side);
    }

    /** What a {@link ResolutionAction#TAKE_SIDE} was shown. */
    public ShownField shownField() {
        return new ShownField(detail.get(SNAPSHOT_HASH), detail.get(HASH_A), detail.get(HASH_B));
    }

    /** What a {@link ResolutionAction#CARRY_DELETION} was shown of the surviving record. */
    public String survivorHash() {
        return detail.get(SURVIVOR_HASH);
    }

    /** The revision this decision skips, for the form that names one. */
    public String revision() {
        return detail.get(REVISION);
    }

    /** The bound a {@link ResolutionAction#REWIND_WATERMARK} winds back to. */
    public Instant bound() {
        String bound = detail.get(BOUND);
        return bound == null ? null : Instant.parse(bound);
    }

    /** Why the operator took this decision, for the form that records one. */
    public String reason() {
        return detail.get(REASON);
    }
}
