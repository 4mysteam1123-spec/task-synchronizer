package org.tasksyncronizer.core.connector;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * What {@code update} receives: only the canonical fields that changed since
 * the last snapshot (D99).
 *
 * <p>Never a full entity. A connector handed the whole desired state cannot
 * tell "field this flow does not map" from "field this flow deliberately
 * cleared", so it would overwrite every unmapped external field on every sync
 * cycle. Computing the diff once, in the core, also keeps diffing out of every
 * connector — where it would be reimplemented with per-connector bugs.
 *
 * @param changes the changed fields; empty is rejected, because "update with
 *                nothing to update" is a caller bug, not a no-op worth sending
 *                to an external API
 */
public record EntityPatch(List<CanonFieldChange> changes) {

    public EntityPatch {
        changes = List.copyOf(Objects.requireNonNull(changes, "changes"));
        if (changes.isEmpty()) {
            throw new IllegalArgumentException("An update patch must contain at least one change (D99)");
        }
        Set<String> seen = new LinkedHashSet<>();
        for (CanonFieldChange change : changes) {
            if (!seen.add(change.canonField())) {
                throw new IllegalArgumentException(
                        "Field '" + change.canonField() + "' appears more than once in one patch");
            }
        }
    }
}
