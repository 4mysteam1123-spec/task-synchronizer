package org.tasksyncronizer.core.connector;

import java.util.Objects;

/**
 * An opaque position in a listing, handed back to the connector verbatim to
 * fetch the next page (D119).
 *
 * <p>Opaque in the same sense as {@link ScopeDescriptor}: the core stores and
 * returns it, and never parses it. External APIs page by offset, by a
 * continuation token, or by a composite {@code (updated_at, id)} key, and the
 * core has no business knowing which.
 *
 * @param value the connector's own encoding of "resume here"
 */
public record PageCursor(String value) {

    public PageCursor {
        Objects.requireNonNull(value, "value");
        if (value.isBlank()) {
            throw new IllegalArgumentException("A page cursor must not be blank");
        }
    }
}
