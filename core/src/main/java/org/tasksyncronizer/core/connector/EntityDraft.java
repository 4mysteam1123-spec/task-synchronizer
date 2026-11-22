package org.tasksyncronizer.core.connector;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * What {@code create} receives: the whole entity, because at creation time
 * there is no snapshot to diff against (D99).
 *
 * <p>The values are resolved exactly as in an {@link EntityPatch} (D104), but
 * the type only admits {@link CanonFieldChange.ResolvedValue} — the
 * {@code added}/{@code removed} shape is meaningless without a prior state, so
 * a {@code cardinality: many} link arrives here as its full resolved list
 * (D117).
 *
 * <p><b>{@code selection} is the flow's label, not the system's.</b> It is
 * opaque to the connector. Where an external system requires a type on the
 * entities it creates, that value arrives among {@code values} as an ordinary
 * mapped field; a connector that substituted this label, or a default of its
 * own, would file every record the flow synchronizes under one type, succeed,
 * and leave no error anywhere.
 *
 * @param selection the flow's own label for the selection being created (e.g.
 *               {@code "issue"}) — never a type code the external system has to
 *               recognize
 * @param values every mapped, writable field's resolved value, each carrying
 *               the native field name it is written under (CONN-10.5) — the
 *               creation path cannot be addressed differently from the update
 *               path
 */
public record EntityDraft(String selection, List<CanonFieldChange.ResolvedValue> values) {

    public EntityDraft {
        Objects.requireNonNull(selection, "selection");
        values = List.copyOf(Objects.requireNonNull(values, "values"));
        Set<String> seen = new LinkedHashSet<>();
        for (CanonFieldChange.ResolvedValue value : values) {
            if (!seen.add(value.canonField())) {
                throw new IllegalArgumentException(
                        "Field '" + value.canonField() + "' appears more than once in one draft");
            }
        }
    }
}
