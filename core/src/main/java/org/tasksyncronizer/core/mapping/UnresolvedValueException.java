package org.tasksyncronizer.core.mapping;

import java.util.Objects;

/**
 * A resolve function had no answer for a value (D26, D70, D93).
 *
 * <p>Raised out of the expression rather than returned as a null, because the
 * three cases below are decisions an operator or another capability has to
 * make, and a null would make them indistinguishable from a field the external
 * system legitimately left empty. What happens next is the field's declared
 * policy — an incident, a configured default, or a deferral — dispatched where
 * the field is evaluated, not here.
 */
public final class UnresolvedValueException extends RuntimeException {

    /** Why the value could not be resolved; the identity an incident is keyed by (D69). */
    public enum Cause {

        /** The table carries no entry for this native value (D70). */
        VALUE_NOT_MAPPED,

        /** No user identity matches this native identifier (D26). */
        USER_NOT_MAPPED,

        /** The source flow has not produced this value yet (D93). */
        SOURCE_NOT_READY
    }

    private final transient Cause cause;

    UnresolvedValueException(Cause cause, String message) {
        super(message);
        this.cause = Objects.requireNonNull(cause, "cause");
    }

    public Cause cause() {
        return cause;
    }
}
