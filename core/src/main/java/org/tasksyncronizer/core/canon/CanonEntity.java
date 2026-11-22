package org.tasksyncronizer.core.canon;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The sync engine's canonical entity model — the only vocabulary the core
 * interprets, regardless of which external system a connector maps from
 * (D6, D7). A connector translates its native representation into this
 * shape and back; the engine itself never looks past it.
 *
 * <p><b>Field-inclusion criterion (D49):</b> a field belongs in {@link #fields()}
 * only if the engine makes a decision based on it — conflict detection,
 * merge, or routing. A connector exposing a value the engine never acts on
 * is not, by itself, a reason to add it here; that value stays in the
 * connector's native representation, untouched and unmapped (D46). When
 * proposing a new canonical field, name the engine decision that depends on
 * it, or don't add it.
 *
 * <p>Enumerated values (statuses, priorities, link types) are deliberately
 * absent from this type system (D45) — their translation tables live in
 * per-flow mapping configuration, not in the canon.
 *
 * <p><b>{@code type} carries a selection label, and keeps the name for one
 * reason.</b> Everything upstream and downstream of it was renamed by
 * {@code selections-not-entity-types} — {@code LoadedRecord.selection()} fills
 * it and {@code CanonPatchComputer} passes it on as {@code
 * EntityDraft.selection()} — but {@code CanonCodec} writes it into the hashed
 * canonical form under the key {@code "type"}, and that form is what every
 * stored snapshot's hash was computed over. Renaming the key would invalidate
 * every snapshot in every deployment and so belongs to a canon version bump
 * (D47, D48), not to a rename. Until one happens, read this component as "the
 * flow's own label for the selection this entity was read under", never as a
 * type code the external system recognizes — that reading is exactly what
 * {@code EntityDraft.selection()} was renamed to prevent one frame further on.
 *
 * @param id           the entity's identifier within its external system
 * @param type         the flow's label for the selection this entity belongs
 *                     to (D78) — see the note above on why it is not called
 *                     {@code selection}
 * @param updatedAt    last-modified timestamp as reported by the external system
 * @param deleted      whether the entity is deleted/archived on its side
 * @param links        link-field name to target canonical id(s). Cardinality
 *                     ({@code one} vs {@code many}) is a mapping-config concern
 *                     (D100/D107), not modeled here: a single-valued link is
 *                     represented as a one-element list.
 * @param fields       open, typed-by-config bag of canonical field values — the
 *                     core has no compile-time schema per external system (D7)
 * @param canonVersion the canonical model version this entity was produced
 *                     under (D47), stamped so a later canon migration can tell
 *                     which snapshots need rebasing (D48)
 */
public record CanonEntity(
        String id,
        String type,
        Instant updatedAt,
        boolean deleted,
        Map<String, List<String>> links,
        Map<String, JsonNode> fields,
        int canonVersion) {

    public CanonEntity {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(updatedAt, "updatedAt");
        Objects.requireNonNull(links, "links");
        Objects.requireNonNull(fields, "fields");

        // LinkedHashMap, not Map.copyOf/Collectors.toUnmodifiableMap: both make no
        // iteration-order guarantee, which would make callers like Rebaser's
        // changed-field report non-deterministic across process restarts for the
        // exact same input. JsonNode.deepCopy() on each field value closes the
        // second half of the immutability gap Map.copyOf leaves open on its own:
        // it freezes map structure but not a mutable ObjectNode/ArrayNode a caller
        // still holds a reference to.
        Map<String, List<String>> orderedLinks = new LinkedHashMap<>();
        links.forEach((name, targets) -> orderedLinks.put(name, List.copyOf(targets)));
        links = Collections.unmodifiableMap(orderedLinks);

        Map<String, JsonNode> orderedFields = new LinkedHashMap<>();
        fields.forEach((name, value) -> orderedFields.put(name, value.deepCopy()));
        fields = Collections.unmodifiableMap(orderedFields);
    }
}
