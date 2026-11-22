package org.tasksyncronizer.core.operatorconsole;

/**
 * A decision that does not carry what its form requires (APL-7.2, D115).
 *
 * <p>An {@link IllegalArgumentException}, because that is what it is — the
 * javadoc of every factory that throws it says so, and nothing that catches the
 * broader type stops working. A type of its own beside it, because a surface
 * has to tell "the caller left something out" from "the service is broken", and
 * a bare {@code IllegalArgumentException} answers both the same way: the first
 * is a 400 with the missing part named, the second a 500 and a look at the log.
 */
public class IncompleteResolutionException extends IllegalArgumentException {

    public IncompleteResolutionException(String message) {
        super(message);
    }
}
