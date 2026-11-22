package org.tasksyncronizer.core.connector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;

import java.time.Instant;
import java.util.Objects;

/**
 * One entity as the external system represents it, plus the three facts the
 * engine needs before any mapping has happened.
 *
 * <p>The payload stays <em>native</em>: turning it into a canonical entity is
 * the core's mapping layer, driven by the flow's {@code read} expressions
 * (D100) over the native field names that flow's configuration declares. A
 * connector that canonized on its own would be holding semantics the star
 * topology puts in the core and flow config (D6, 6.2).
 *
 * @param id           the entity's identifier in its external system
 * @param updatedAt    last-modified time as the external system reports it —
 *                     the watermark is driven off this, so it comes from the
 *                     external system's clock, never the connector's
 * @param deleted      whether the external system considers it deleted/archived
 * @param nativePayload the raw representation the mapping layer reads from
 */
public record ExternalEntity(String id, Instant updatedAt, boolean deleted, JsonNode nativePayload) {

    /**
     * A record the external system no longer serves: an identifier, the moment
     * that was established, and nothing else.
     *
     * <p>What reconciliation hands on when an addressed read comes back empty
     * (DEL-12.2) — the same shape a connector that keeps tombstones returns from
     * {@code listChanged}, so the one path that reads a side has one thing to
     * understand rather than two. The payload is empty on purpose: a deleted
     * record's remaining fields are not a smaller version of the record, and
     * canonizing them would read a deletion as a handful of ordinary edits
     * (D14, D15).
     */
    public static ExternalEntity tombstone(String id, Instant at) {
        return new ExternalEntity(id, at, true, JsonNodeFactory.instance.objectNode());
    }

    public ExternalEntity {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(updatedAt, "updatedAt");
        Objects.requireNonNull(nativePayload, "nativePayload");
        nativePayload = nativePayload.deepCopy();
    }
}
