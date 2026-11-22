package org.tasksyncronizer.core.conflictconsole;

import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.List;
import java.util.Map;

/**
 * What the comparison of a pair's two live answers concludes, field by field —
 * the block of the pair card (OCC-5).
 *
 * <p>Computed by the applying half's own functions ({@code TickVerdict}) and
 * stored nowhere: it is stale the moment either system is edited again, and a
 * row per pair per tick would be a store of answers nobody asked for.
 *
 * @param reason          why nothing was compared, where nothing was:
 *                        {@code SIDE_NOT_READ} (a side refused or did not
 *                        answer — named in {@code unanswered}, OCC-5.3),
 *                        {@code RECORD_NOT_SERVED} (a side answered with no
 *                        record: what the tick does then is the deletion and
 *                        restore paths' decision about the record, not a
 *                        comparison of fields), {@code NO_SNAPSHOT} (the pair
 *                        was never canonized), {@code NO_SUCH_SELECTION},
 *                        {@code MAPPING_UNREADABLE}, {@code NOT_OFFERED} (this
 *                        deployment computes no comparison)
 * @param unanswered      the sides that did not answer with a record, each with
 *                        the live read's outcome
 * @param carriedByTheTick whether the tick carries a pair in this state at all
 *                        ({@code SYNCED}, {@code DEFERRED}); a pair held by an
 *                        incident is compared, and the verdict is what the tick
 *                        does once it is released
 * @param master          the side the flow declares master, or {@code null}
 * @param survivorSide    where exactly one side answered with no record: the
 *                        side that still serves it
 * @param survivorHash    that side's state as one hash over the fields D76
 *                        looks at — what a decision to carry the deletion is
 *                        shown and carries, to be told stale (DEC-6, D153)
 */
public record PairComparison(
        Status status,
        String reason,
        Map<SideLabel, String> unanswered,
        String pairState,
        boolean carriedByTheTick,
        SideLabel master,
        List<Row> fields,
        SideLabel survivorSide,
        String survivorHash) {

    public PairComparison {
        unanswered = Map.copyOf(unanswered);
        fields = List.copyOf(fields);
    }

    public enum Status {
        COMPARED,
        NOT_COMPARED
    }

    static PairComparison notCompared(String reason, Map<SideLabel, String> unanswered) {
        return new PairComparison(Status.NOT_COMPARED, reason, unanswered, null, false, null, List.of(),
                null, null);
    }

    /** One side gone and the other read: the record's existence is the question (DEL-7, RST-2). */
    static PairComparison recordNotServed(
            Map<SideLabel, String> unanswered, String pairState, SideLabel survivorSide, String survivorHash) {
        return new PairComparison(Status.NOT_COMPARED, "RECORD_NOT_SERVED", unanswered, pairState, false, null,
                List.of(), survivorSide, survivorHash);
    }

    /** What a deployment that computes no comparison answers. */
    public static PairComparison notOffered() {
        return notCompared("NOT_OFFERED", Map.of());
    }

    /**
     * One compared field.
     *
     * @param outcome    {@code IN_AGREEMENT}, {@code CHANGED_ON_ONE_SIDE},
     *                   {@code CONVERGED} or {@code DIVERGED}
     * @param movedSide  the side that moved, for {@code CHANGED_ON_ONE_SIDE}
     * @param verdict    {@code NOTHING}, {@code CARRY}, {@code NOT_CARRIED},
     *                   {@code CATCH_UP}, {@code LEFT_TO_DELETIONS},
     *                   {@code RESOLVED_BY_MASTER}, {@code MASTER_WAITS} or
     *                   {@code RESIDUAL}
     * @param from       where a carried or resolved value comes from
     * @param to         where it goes
     * @param because    a residue's reason, as {@code BOTH_SIDES_DIVERGED}'s
     *                   {@code errorType} names it (CR-13)
     * @param closure    why a change is not carried: {@code DIRECTION_CLOSED},
     *                   {@code SKIP_RULE}, {@code NO_WRITE}
     * @param presented  for a residue, whether it is presented to an operator or
     *                   held because every direction is suppressed (APL-5)
     * @param snapshotHash the snapshot's hash of the field — with the two sides'
     *                   hashes, the values the outcome was computed over, which a
     *                   decision taken from this block carries to be told stale
     *                   (D153)
     * @param hashA      side A's hash, or {@code null} where it holds no value
     * @param knownA     whether side A maps the field at all (APL-1.4)
     */
    public record Row(
            String canonField,
            boolean link,
            String outcome,
            SideLabel movedSide,
            String verdict,
            SideLabel from,
            SideLabel to,
            String because,
            String closure,
            boolean presented,
            String snapshotHash,
            String hashA,
            boolean knownA,
            String hashB,
            boolean knownB) {
    }
}
