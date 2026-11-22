package org.tasksyncronizer.core.connector;

/**
 * The external system's call budget is spent (D19, D70
 * {@code RATE_LIMITED}).
 *
 * <p>A {@link TransientConnectorException}, because it is the definition of
 * "not now, but yes later": the in-process retry tier keys on that type (D35),
 * and this is the case it was written for.
 *
 * <p>Reported as a flow-level incident all the same (OPS-3). A rate limit that
 * one retry clears leaves no trace worth keeping; one that outlives the retries
 * is a flow making no progress against a system that will not have it, and
 * attributing that to whichever record happened to be in flight would send an
 * operator to a record with nothing wrong with it.
 */
public class RateLimitedException extends TransientConnectorException {

    public RateLimitedException(String message) {
        super(message);
    }

    public RateLimitedException(String message, Throwable cause) {
        super(message, cause);
    }
}
