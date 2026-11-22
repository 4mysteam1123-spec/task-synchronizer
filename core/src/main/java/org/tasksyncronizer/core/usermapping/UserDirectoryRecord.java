package org.tasksyncronizer.core.usermapping;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/**
 * One person as a system's user directory describes them, in the only terms
 * this capability needs: which identifier they carry, under which kind.
 *
 * <p>Nothing here says what the value <em>is</em> in the external system's own
 * terms — a display name, a domain account, an identity object. Extracting an
 * identifier out of whatever the system stores is the flow's expression's job
 * and this capability receives it already extracted (D104).
 *
 * @param reference how the directory names this record, carried for diagnostics
 *                  only: when two records collide on a value, the report has to
 *                  be able to say which two
 * @param identifiers at most one value per kind; a value that normalizes to
 *                    nothing — {@code null} included — is dropped here rather
 *                    than stored (UM-1.3). Dropped rather than refused because
 *                    a directory whose export carries an absent column as
 *                    {@code null} is the ordinary case, and refusing it would
 *                    abort the whole import over one person with no address:
 *                    {@code Map.copyOf} rejects a null value, so the record
 *                    could not even be built.
 */
public record UserDirectoryRecord(String reference, Map<UserMatchType, String> identifiers) {

    public UserDirectoryRecord {
        Objects.requireNonNull(reference, "reference");
        Objects.requireNonNull(identifiers, "identifiers");
        Map<UserMatchType, String> carried = new EnumMap<>(UserMatchType.class);
        identifiers.forEach((matchType, value) -> {
            Objects.requireNonNull(matchType, "identifier kind");
            if (value != null) {
                carried.put(matchType, value);
            }
        });
        identifiers = Collections.unmodifiableMap(carried);
    }
}
