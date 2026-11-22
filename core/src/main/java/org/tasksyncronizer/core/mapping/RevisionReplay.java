package org.tasksyncronizer.core.mapping;

import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.RevisionRef;

import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;

/**
 * One entity's history walked through one flow's mapping (D84, D86, D135): the
 * revisions, the state at each of them, and the patch between neighbours.
 *
 * <p>Here rather than in each caller. A second loop over the same history is not
 * a copy of a few lines — it is a second answer about what that history did, and
 * a dry run's answer would part company with the transfer's on the first entity
 * where nobody could tell any more (DRY-14). The transfer path applies each
 * patch and records its progress; the dry run shows them; the walk is one.
 *
 * <p><b>Nothing here writes.</b> It reads the source through {@link
 * RevisionSource}, which offers no write at all, and hands each step back — so
 * applying a patch to the receiving system, recording progress and stopping at a
 * batch's budget all belong to the caller (IL-19).
 *
 * <p>Steps are produced one at a time, and that is load-bearing rather than
 * tidy: the transfer writes each patch to the receiving system before the next
 * revision is read, and a read that fails at revision five must leave the four
 * already written where they are (DRY-10). Computing the whole feed first would
 * turn a failure anywhere into the loss of writes no rollback can take back.
 */
public final class RevisionReplay {

    private final MappingComputer computer;
    private final RevisionSource source;
    private final String entityId;
    private final SideMapping sourceMapping;
    private final SideMapping targetMapping;
    private final UserIdentityResolver sourceUsers;
    private final UserIdentityResolver targetUsers;
    private final EnumDictionary sourceDictionary;
    private final EnumDictionary targetDictionary;

    /**
     * Each side is named by three things and not two: its mapping, the identity
     * registry it resolves people through, and its half of the connector pair's
     * enum correspondences (D136). The third is here for the same reason the
     * second is — it belongs to a system rather than to the mapping, and it must
     * not outlive the tick that read it (ENM-9).
     */
    public RevisionReplay(
            MappingComputer computer,
            RevisionSource source,
            String entityId,
            SideMapping sourceMapping,
            SideMapping targetMapping,
            UserIdentityResolver sourceUsers,
            UserIdentityResolver targetUsers,
            EnumDictionary sourceDictionary,
            EnumDictionary targetDictionary) {

        this.computer = Objects.requireNonNull(computer, "computer");
        this.source = Objects.requireNonNull(source, "source");
        this.entityId = Objects.requireNonNull(entityId, "entityId");
        this.sourceMapping = Objects.requireNonNull(sourceMapping, "sourceMapping");
        this.targetMapping = Objects.requireNonNull(targetMapping, "targetMapping");
        this.sourceUsers = Objects.requireNonNull(sourceUsers, "sourceUsers");
        this.targetUsers = Objects.requireNonNull(targetUsers, "targetUsers");
        this.sourceDictionary = Objects.requireNonNull(sourceDictionary, "sourceDictionary");
        this.targetDictionary = Objects.requireNonNull(targetDictionary, "targetDictionary");
    }

    /** One revision of the history, and what applying it to the counterpart would be. */
    public record Step(RevisionRef revision, CanonComputation state, PatchComputation patch) {

        public Step {
            Objects.requireNonNull(revision, "revision");
            Objects.requireNonNull(state, "state");
            Objects.requireNonNull(patch, "patch");
        }

        /**
         * The revision's state less what its patch could not carry — what the
         * counterpart holds of this revision once the patch is written (IL-22,
         * RR-5.4). The base the next step is computed from, and what a snapshot
         * taken here is built from: a value that did not resolve on write never
         * reached the counterpart, and a snapshot claiming it did would read
         * the source as unmoved once the dictionary is corrected.
         */
        public CanonComputation carried() {
            return state.without(patch.holes());
        }
    }

    /** The whole history the source keeps for this entity, oldest first. */
    public List<RevisionRef> history() {
        return source.revisions(entityId, Optional.empty());
    }

    /**
     * The revisions after {@code anchor} — what a resumed replay has left to
     * apply (D86).
     *
     * <p>The anchor is handed to the source, and the answer is truncated here as
     * well: a connector that filters server-side returns only what follows it,
     * one that cannot returns the whole history, and the anchor's position in it
     * is what the core cuts by (D110). A connector that no longer holds the
     * anchor answers with everything it has, which is what stops a resumed
     * replay from silently jumping ahead.
     */
    public List<RevisionRef> historyAfter(String anchor) {
        Objects.requireNonNull(anchor, "anchor");
        List<RevisionRef> answer = source.revisions(entityId, Optional.of(anchor));
        for (int i = 0; i < answer.size(); i++) {
            if (answer.get(i).revision().equals(anchor)) {
                return answer.subList(i + 1, answer.size());
            }
        }
        return answer;
    }

    /** The entity's canonical state at one revision, through the source side's mapping. */
    public CanonComputation stateAt(String revision) {
        return canonOf(source.at(entityId, revision));
    }

    /** The entity as the caller already read it, canonized the same way. */
    public CanonComputation canonOf(ExternalEntity state) {
        return computer.canonOf(sourceMapping, state, sourceUsers, sourceDictionary);
    }

    /**
     * The steps that carry {@code from} through {@code revisions}, computed one
     * at a time as they are asked for.
     *
     * @param from      the state the first step is a patch away from — what
     *                  the counterpart already holds of the revision applied
     *                  to it, less what that write could not carry (IL-22),
     *                  never an intermediate revision (D87)
     * @param revisions the revisions still to apply, oldest first
     */
    public Iterator<Step> from(CanonComputation from, List<RevisionRef> revisions) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(revisions, "revisions");
        return new Steps(from, List.copyOf(revisions));
    }

    private final class Steps implements Iterator<Step> {

        private CanonComputation applied;
        private final List<RevisionRef> revisions;
        private int next;

        private Steps(CanonComputation applied, List<RevisionRef> revisions) {
            this.applied = applied;
            this.revisions = revisions;
        }

        @Override
        public boolean hasNext() {
            return next < revisions.size();
        }

        @Override
        public Step next() {
            if (!hasNext()) {
                throw new NoSuchElementException("the history has no revision after "
                        + (revisions.isEmpty() ? "the state replay started from"
                                : revisions.get(revisions.size() - 1).revision()));
            }
            RevisionRef revision = revisions.get(next++);
            CanonComputation at = stateAt(revision.revision());
            PatchComputation patch = computer.patchOf(
                    targetMapping, applied.values(), at.values(), targetUsers, targetDictionary);
            Step step = new Step(revision, at, patch);
            // What went, not the revision's whole state: a field the patch could
            // not carry is not something the counterpart holds, so the next
            // patch tries it again — raising the same incident, one row whose
            // counter moves (OPS-4) — and carries it once it resolves (IL-22.5).
            applied = step.carried();
            return step;
        }
    }
}
