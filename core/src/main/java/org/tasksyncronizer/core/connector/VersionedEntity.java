package org.tasksyncronizer.core.connector;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Objects;

/**
 * An entity as read for a read-modify-write, together with the token that says
 * "this is the state I based my write on" (D108).
 *
 * @param version      the external system's optimistic-concurrency token — an
 *                     ETag, a revision number, a {@code lastModified} the API
 *                     accepts as a precondition. Never {@code null}: a
 *                     connector targeting a system with no such token declares
 *                     {@link OptimisticConcurrency#NONE} and passes a constant
 *                     here, so that "unguarded" is a declaration in
 *                     {@code capabilities} rather than a silent null
 * @param nativePayload the whole entity, as the external system returned it
 */
public record VersionedEntity(String version, JsonNode nativePayload) {

    /** For a system with no concurrency primitive at all (D108, §12). */
    public static final String NO_VERSION = "";

    public VersionedEntity {
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(nativePayload, "nativePayload");
    }
}
