package org.tasksyncronizer.core.mapping;

import org.tasksyncronizer.core.connector.EntityDraft;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * The draft a {@code create} would carry, and what happened to every field the
 * receiving side maps (D118, D135).
 *
 * <p>Separate from an update patch because they are different sets: a draft
 * carries no {@code crossFlowLookup} — its value is recomputed against a pair
 * that does not exist yet — and no links at all (D29). That difference is where
 * the effect of an {@code onUnmapped: incident} policy is visible: the field is
 * thrown out of the record being created, so a field the receiving system
 * requires at creation means there will be no record.
 */
public record DraftComputation(EntityDraft draft, List<FieldComputation> computations) {

    public DraftComputation {
        Objects.requireNonNull(draft, "draft");
        computations = List.copyOf(Objects.requireNonNull(computations, "computations"));
    }

    /** What this draft meant to carry and could not (IL-22) — see {@link FieldComputation#holesOf}. */
    public Set<String> holes() {
        return FieldComputation.holesOf(computations, draft.values());
    }
}
