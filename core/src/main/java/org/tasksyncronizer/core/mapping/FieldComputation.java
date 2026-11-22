package org.tasksyncronizer.core.mapping;

import org.tasksyncronizer.core.connector.CanonFieldChange;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * What {@link MappingComputer} did with one canonical field of one record, and
 * — where it evaluated it — what came out (D135, DRY-4).
 *
 * <p>Two cases rather than an outcome and a null. A field left out of a draft
 * or a patch is not a field that evaluated to nothing: a link is left out
 * <em>by construction</em> (D29), a field with no canonical value has nothing
 * to write this cycle, and a field whose value did not change is deliberately
 * not rewritten. Read as "absent", each of those looks to an analyst like a
 * mapping that produces nothing — which is a defect they would then go and
 * hunt for in a document that is correct.
 *
 * <p>The transfer path reads the incidents out of the evaluated ones and
 * ignores the rest; a dry run shows all of them, which is the whole reason the
 * reasons are named (IL-19.3).
 */
public sealed interface FieldComputation {

    /** The field this is about, with the entry that was selected for it (MAP-19). */
    MappedField field();

    /**
     * The field was evaluated in this direction, and this is what it produced.
     *
     * @param resolutions what the resolve functions resolved on the way to that
     *                    outcome — the row of the translation table, the entry
     *                    of the identity registry, the value taken from another
     *                    flow's snapshot (DRY-4). Empty unless the computation
     *                    was asked to trace, which a transfer never is
     */
    record Evaluated(MappedField field, MappingOutcome outcome, List<Resolution> resolutions)
            implements FieldComputation {

        public Evaluated {
            Objects.requireNonNull(field, "field");
            Objects.requireNonNull(outcome, "outcome");
            resolutions = List.copyOf(Objects.requireNonNull(resolutions, "resolutions"));
        }
    }

    /** The field was not evaluated, for a reason that is not "it produced nothing". */
    record NotEvaluated(MappedField field, Reason reason) implements FieldComputation {

        public NotEvaluated {
            Objects.requireNonNull(field, "field");
            Objects.requireNonNull(reason, "reason");
        }
    }

    /** Why a field a side does map was left out of what was computed. */
    enum Reason {

        /**
         * A link field: an entity is created without its links and a later
         * phase attaches them (D29, D31), and a link in a replay patch would
         * carry the source system's id for its target.
         */
        LINK_ATTACHED_BY_ITS_OWN_PHASE,

        /**
         * The canonical state carries no value for this field, so there is
         * nothing to write — which is not the same as an expression that
         * produced nothing (D10).
         */
        NO_CANONICAL_VALUE,

        /**
         * The canonical value is the one the previous state already carried, so
         * a patch does not name it (D99).
         */
        UNCHANGED_SINCE_PREVIOUS_STATE
    }

    /**
     * The canonical fields a draft or a patch meant to carry and could not — a
     * value that did not resolve on write, so the receiving system never got it
     * (IL-22, RR-5.4, APL-6.4). Two outcomes say that: an incident, raised for
     * an operator, and a deferral — a {@code $lookup()} in a write expression
     * whose source flow has no value yet (D93). Both leave the field out of
     * what went, and a snapshot claiming it went reads the source as unmoved
     * once the dictionary is corrected or the lookup resolves.
     *
     * <p>Only those. A field with no write channel (D118) never reaches a
     * computation at all, and one whose write produced nothing ({@code Absent})
     * says nothing about what the receiver ought to hold; counting either as a
     * gap would take out of a snapshot a value the receiver was never meant to
     * be told about. One answer for the three paths that build a snapshot from
     * what went out, because three readings of these computations would part on
     * the first new outcome of a mapping, and silently (D135).
     */
    static Set<String> holesOf(
            List<FieldComputation> computations, Collection<? extends CanonFieldChange> carried) {

        Set<String> went = new LinkedHashSet<>();
        carried.forEach(change -> went.add(change.canonField()));
        Set<String> holes = new LinkedHashSet<>();
        for (FieldComputation computation : computations) {
            if (computation instanceof Evaluated evaluated
                    && (evaluated.outcome() instanceof MappingOutcome.Incident
                            || evaluated.outcome() instanceof MappingOutcome.Deferred)
                    && !went.contains(evaluated.field().canonField())) {
                holes.add(evaluated.field().canonField());
            }
        }
        return Set.copyOf(holes);
    }
}
