package org.tasksyncronizer.core.canon;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * The persisted per-field snapshot of the last mutually agreed canonical
 * state for one entity pair — the baseline for three-way comparison and the
 * sole mechanism for detecting a side's echo of its own prior write.
 *
 * <p>Only the columns canon-model owns: field values, per-field hashes, the
 * canonical links (CANON-10) and the canon version stamp (D47). Pair identity,
 * lifecycle state, and per-side versions belong to entity-pair-lifecycle and
 * are not modeled here.
 *
 * <p><b>Links are a part of their own, never values inside {@link #fields}.</b>
 * There they would be hashed and compared like any other value, and a target's
 * identifier is by construction different on the two sides (D121) — every pair
 * would read as diverged on every tick. They are held as pair identifiers for
 * the same reason, and {@link SnapshotLinks} carries why.
 */
public record EntityPairSnapshot(
        UUID id,
        Map<String, JsonNode> fields,
        Map<String, String> fieldHashes,
        SnapshotLinks links,
        int canonVersion) {

    public EntityPairSnapshot {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(fields, "fields");
        Objects.requireNonNull(fieldHashes, "fieldHashes");
        Objects.requireNonNull(links, "links");

        // See CanonEntity's compact constructor for why this is LinkedHashMap +
        // deepCopy rather than Map.copyOf: order matters to Rebaser's
        // changed-field report, and JsonNode field values can be mutable
        // ObjectNode/ArrayNode instances a caller still holds a reference to.
        Map<String, JsonNode> orderedFields = new LinkedHashMap<>();
        fields.forEach((name, value) -> orderedFields.put(name, value.deepCopy()));
        fields = Collections.unmodifiableMap(orderedFields);

        fieldHashes = Collections.unmodifiableMap(new LinkedHashMap<>(fieldHashes));
    }

    /**
     * Builds the snapshot to persist for {@code entity}, hashing every field.
     *
     * <p><b>Its links are <em>not</em> written by this.</b> {@link
     * CanonEntity#links} names records on the side the entity was read from,
     * and the snapshot names pairs — a translation only {@code entity_pair} can
     * make, at a moment when the targets of a freshly created record may have
     * no pair at all. The phase that attaches the links establishes them, with
     * {@link #withLinks}, out of what it actually applied (IL-9, CANON-10).
     */
    public static EntityPairSnapshot of(UUID id, CanonEntity entity) {
        return new EntityPairSnapshot(id, entity.fields(), CanonCodec.fieldHashes(entity),
                SnapshotLinks.notWritten(), entity.canonVersion());
    }

    /** The same snapshot with its links part replaced by what was applied. */
    public EntityPairSnapshot withLinks(SnapshotLinks replacement) {
        return new EntityPairSnapshot(id, fields, fieldHashes, replacement, canonVersion);
    }
}
