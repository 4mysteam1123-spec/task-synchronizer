package org.tasksyncronizer.core.connector;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.Objects;

/**
 * One canonical field's change, as delivered to {@code update} (D104).
 *
 * <p>Every value in here is <b>already fully resolved by the core</b> — enum
 * mapped, user resolved, cross-flow lookup evaluated, any F4 business logic
 * applied. A connector passes {@code nativeValue} through untouched; it never
 * calls {@code $mapEnum()}, {@code $resolveUser()} or {@code $lookup()},
 * because those live once in the core and not once per connector (D6, 6.2).
 *
 * <p>Two shapes, because one is not enough (D117): a single resolved value for
 * scalars and {@code cardinality: one} links, and a structural
 * {@code added}/{@code removed} pair for {@code cardinality: many} links.
 */
public sealed interface CanonFieldChange {

    /**
     * The canonical field name. What a connector distinguishes fields <em>by</em>
     * — a link from a scalar, say — and never the address it writes to: that is
     * {@link #nativeField()} (D104, CONN-10.3).
     */
    String canonField();

    /**
     * The native field this change is written to, as the flow's configuration
     * spells it and as the discovered schema was checked against at save time
     * (D11).
     *
     * <p>A connector writes here and derives nothing. A name a connector worked
     * out for itself is checked by nothing at all — a connector taking canonical
     * and native names to coincide writes a key the system does not have,
     * succeeds, leaves the real field untouched, and rewrites the same entity
     * every cycle with no error anywhere.
     *
     * <p>One canonical field may arrive with different native names on different
     * records: a flow may legitimately address one canonical concept to
     * different fields for different categories of record (MAP-19). So this must
     * not be cached as "the native name of this canonical field".
     */
    String nativeField();

    /** The field's mapping-config {@code kind} (D100). */
    FieldKind kind();

    /**
     * The base shape (D104): {@code {canonField, nativeField, kind, nativeValue}}.
     *
     * @param nativeValue the resolved value, ready to be placed in the request
     *                    body as-is. A JSON null means the field was cleared —
     *                    which is a value, not an absence, and is distinct from
     *                    the field not appearing in the patch at all.
     */
    record ResolvedValue(String canonField, String nativeField, FieldKind kind, JsonNode nativeValue)
            implements CanonFieldChange {

        public ResolvedValue {
            Objects.requireNonNull(canonField, "canonField");
            Objects.requireNonNull(nativeField, "nativeField");
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(nativeValue, "nativeValue");
        }
    }

    /**
     * The structural shape for a {@code kind: link, cardinality: many} field
     * (D117): what to add and what to remove, computed by the core against the
     * last snapshot.
     *
     * <p>Not a single merged array, because most external systems expose only
     * per-element add/remove calls for links (Jira issue links being the
     * paradigm case). Handed the final array, a connector would have to read
     * the current external link state to work out the delta — the very
     * read-modify-write D99 exists to forbid. A connector whose API
     * <em>does</em> support bulk replace may reconstruct the target set from
     * these two lists plus the state it already knows.
     */
    record LinkSetChange(String canonField, String nativeField, List<JsonNode> added, List<JsonNode> removed)
            implements CanonFieldChange {

        public LinkSetChange {
            Objects.requireNonNull(canonField, "canonField");
            Objects.requireNonNull(nativeField, "nativeField");
            added = List.copyOf(Objects.requireNonNull(added, "added"));
            removed = List.copyOf(Objects.requireNonNull(removed, "removed"));
            if (added.isEmpty() && removed.isEmpty()) {
                throw new IllegalArgumentException(
                        "A link-set change with nothing added and nothing removed is not a change: " + canonField);
            }
        }

        /** Always {@link FieldKind#LINK} — the shape only exists for links. */
        @Override
        public FieldKind kind() {
            return FieldKind.LINK;
        }
    }
}
