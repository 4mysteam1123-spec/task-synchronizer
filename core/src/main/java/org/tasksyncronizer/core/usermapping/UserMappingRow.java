package org.tasksyncronizer.core.usermapping;

import java.util.Objects;
import java.util.UUID;

/**
 * One row of the registry: what one system calls one person, under one kind of
 * identifier.
 *
 * <p>Both spellings travel together because both are needed and neither
 * substitutes for the other — the normalized form is what every lookup compares
 * (F10), the native form is what the write channel hands back to the system
 * (D105).
 *
 * @param identity            the platform's key for the person (UM-7)
 * @param connector           the system, named as a flow's side names it
 * @param identifierNormalized {@code identifier} through {@link UserIdentifiers}
 */
public record UserMappingRow(
        UUID identity,
        String connector,
        UserMatchType matchType,
        String identifier,
        String identifierNormalized,
        UserMappingSource source) {

    public UserMappingRow {
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(connector, "connector");
        Objects.requireNonNull(matchType, "matchType");
        Objects.requireNonNull(identifier, "identifier");
        Objects.requireNonNull(identifierNormalized, "identifierNormalized");
        Objects.requireNonNull(source, "source");
    }

    /**
     * Normalizes {@code identifier} on the way in, so a row cannot exist whose
     * two spellings disagree.
     *
     * @throws IllegalArgumentException if {@code identifier} normalizes to
     *         nothing — an unidentifiable value is not stored at all (UM-1.3),
     *         and the callers that meet one in a directory drop it rather than
     *         asking for a row
     */
    public static UserMappingRow of(
            UUID identity,
            String connector,
            UserMatchType matchType,
            String identifier,
            UserMappingSource source) {

        String normalized = UserIdentifiers.normalize(identifier).orElseThrow(() ->
                new IllegalArgumentException("An identifier that normalizes to nothing is not an identifier"));
        return new UserMappingRow(identity, connector, matchType, identifier, normalized, source);
    }
}
