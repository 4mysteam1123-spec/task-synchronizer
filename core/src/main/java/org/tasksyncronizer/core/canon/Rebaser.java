package org.tasksyncronizer.core.canon;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Recomputes an entity pair's snapshot and hashes from current state (D48),
 * for realigning after events like a canon version migration that make the
 * old snapshot stale without any real change having happened.
 *
 * <p>Reconciling what "current state" means when a flow's two sides
 * currently disagree on a field (three-way merge, master tie-breaking,
 * union-merge for many-cardinality links) is conflict-resolution's job, not
 * this capability's — {@link #plan} takes the already-resolved current
 * entity as given. What canon-model owns is the rest of D48: recomputing
 * the snapshot from it, reporting the diff against the old snapshot without
 * turning it into a sync action, and refusing to persist without that
 * report having been produced first (the mandatory dry run).
 */
public final class Rebaser {

    private Rebaser() {
    }

    /**
     * Dry run: computes what rebasing {@code pairId} to {@code currentState}
     * would change, without persisting anything (D48's mandatory dry run).
     *
     * <p>{@code previousSnapshot} empty means the pair has no baseline. Note
     * that {@link EntityPairSnapshotRepository#findById} does not report a
     * never-canonized pair that way — it answers with a present snapshot whose
     * {@code canonVersion} is {@code 0} — so a caller reading the baseline from
     * there passes {@link Optional#empty()} for such a pair itself rather than
     * handing on what it read.
     *
     * <p><b>It asks whether the pair may be realigned at all</b> (D116, RR-9).
     * A pair stopped in the middle of a per-revision replay has revisions still
     * to apply, and this operation's own assumption — that what both sides carry
     * now is agreed — is exactly what must not be applied to one. See {@link
     * RebaseHold} for why the answer is an argument rather than a default.
     *
     * <p><b>The links are recomputed too, and by the caller</b> (CANON-10.3).
     * They are handed in rather than taken off {@code currentState} because the
     * snapshot records a target as a <em>pair</em> and the canonical entity
     * records it as an identifier on the side it was read from (D140): the
     * translation is {@code entity_pair}'s, and this class reaches no database.
     * There is deliberately no overload without them — one would recompute the
     * values of a pair and leave its links as they were, which is a realignment
     * that realigns half of what it was called for, silently.
     */
    public static RebaseDecision plan(
            UUID pairId,
            Optional<EntityPairSnapshot> previousSnapshot,
            CanonEntity currentState,
            SnapshotLinks recomputedLinks,
            RebaseHold hold) {

        Objects.requireNonNull(hold, "hold");
        if (hold.holds(pairId)) {
            // D116. Not "planned and then not applied": a plan exists to be
            // handed to `apply`, and one produced for a pair that must not move
            // is one forgetful line away from moving it.
            return new RebaseDecision.Skipped(pairId);
        }
        EntityPairSnapshot proposedSnapshot =
                EntityPairSnapshot.of(pairId, currentState).withLinks(recomputedLinks);
        return new RebaseDecision.Rebase(new RebasePlan(pairId, previousSnapshot, proposedSnapshot,
                changedFieldNames(previousSnapshot, proposedSnapshot),
                changedLinkFieldNames(previousSnapshot, proposedSnapshot)));
    }

    /**
     * Persists the snapshot a prior {@link #plan} call proposed.
     *
     * <p>This only enforces call <em>order</em> — a {@link RebasePlan} must
     * exist before it can be applied — not that a human actually reviewed
     * it; nothing here stops {@code apply(plan(...), repository)} in one
     * expression. The operator-facing confirmation step D48/task 5.3 calls
     * for (surfacing the plan and requiring an explicit operator action
     * before persisting it) is UX belonging to operator-console, not yet
     * built; this method is the persistence half that capability calls into
     * once that confirmation happens.
     *
     * <p>{@code repository} writes the snapshot onto an {@code entity_pair} row
     * that must already exist: entity-pair-lifecycle creates the pair, and
     * {@link EntityPairSnapshotRepository#save} raises rather than inserting one
     * of its own. It must also be built from the locked context of the job
     * doing the rebase — see that class's comment.
     */
    public static EntityPairSnapshot apply(RebasePlan plan, EntityPairSnapshotRepository repository) {
        repository.save(plan.proposedSnapshot());
        return plan.proposedSnapshot();
    }

    /**
     * Link fields whose target set the realignment moved — reported for the
     * same reason the value fields are, and carried no further: a difference
     * found while realigning is not a change somebody made (CANON-9).
     *
     * <p>Reported apart from the value fields rather than mixed in with them. A
     * canonical field is a link or a value and never both, so one list would
     * still name each field once — but a reader of the plan could not tell
     * which kind it was looking at, and the two are acted on differently
     * everywhere else.
     */
    private static List<String> changedLinkFieldNames(
            Optional<EntityPairSnapshot> previous, EntityPairSnapshot proposed) {

        SnapshotLinks before = previous.map(EntityPairSnapshot::links).orElseGet(SnapshotLinks::notWritten);
        SnapshotLinks after = proposed.links();
        List<String> changed = new ArrayList<>();
        for (String field : after.fields()) {
            if (!after.targetsOf(field).equals(before.targetsOf(field))) {
                changed.add(field);
            }
        }
        for (String field : before.fields()) {
            if (!after.fields().contains(field)) {
                changed.add(field);
            }
        }
        return changed;
    }

    private static List<String> changedFieldNames(Optional<EntityPairSnapshot> previous, EntityPairSnapshot proposed) {
        Map<String, String> previousHashes = previous.map(EntityPairSnapshot::fieldHashes).orElseGet(Map::of);
        List<String> changed = new ArrayList<>();
        for (Map.Entry<String, String> field : proposed.fieldHashes().entrySet()) {
            if (!field.getValue().equals(previousHashes.get(field.getKey()))) {
                changed.add(field.getKey());
            }
        }
        for (String priorField : previousHashes.keySet()) {
            if (!proposed.fieldHashes().containsKey(priorField)) {
                changed.add(priorField);
            }
        }
        return changed;
    }
}
