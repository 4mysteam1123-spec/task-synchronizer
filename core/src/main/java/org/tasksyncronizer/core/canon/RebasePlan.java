package org.tasksyncronizer.core.canon;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The result of a rebase dry run (D48): what recomputing the snapshot from
 * {@code currentState} would change, without having persisted anything yet.
 *
 * @param pairId            the entity pair being rebased
 * @param previousSnapshot  the snapshot on record before this rebase, if any
 * @param proposedSnapshot  the snapshot rebasing would replace it with
 * @param changedFields     fields whose hash in {@code proposedSnapshot} differs
 *                          from {@code previousSnapshot} — reported for operator
 *                          review, never turned into a sync action by rebasing
 *                          itself (D48)
 * @param changedLinkFields link fields whose target set the realignment moved
 *                          (CANON-10.3) — reported on the same terms and
 *                          equally not a transfer. Apart from {@code
 *                          changedFields} so that a reader can tell which kind
 *                          of field they are looking at
 */
public record RebasePlan(
        UUID pairId,
        Optional<EntityPairSnapshot> previousSnapshot,
        EntityPairSnapshot proposedSnapshot,
        List<String> changedFields,
        List<String> changedLinkFields) {

    public RebasePlan {
        changedFields = List.copyOf(changedFields);
        changedLinkFields = List.copyOf(changedLinkFields);
    }
}
