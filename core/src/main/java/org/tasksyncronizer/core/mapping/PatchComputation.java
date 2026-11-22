package org.tasksyncronizer.core.mapping;

import org.tasksyncronizer.core.connector.EntityPatch;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * The patch an {@code update} would carry, and what happened to every field the
 * receiving side maps (D99, D135).
 *
 * <p>Empty rather than an empty patch when nothing changed: a patch naming no
 * field is a write that moves the record's change time and produces an echo on
 * the next cycle, so the absence of a patch and a patch with no changes are not
 * interchangeable.
 */
public record PatchComputation(Optional<EntityPatch> patch, List<FieldComputation> computations) {

    public PatchComputation {
        Objects.requireNonNull(patch, "patch");
        computations = List.copyOf(Objects.requireNonNull(computations, "computations"));
    }

    /** What this patch meant to carry and could not (RR-5.4) — see {@link FieldComputation#holesOf}. */
    public Set<String> holes() {
        return FieldComputation.holesOf(
                computations, patch.map(EntityPatch::changes).orElse(List.of()));
    }
}
