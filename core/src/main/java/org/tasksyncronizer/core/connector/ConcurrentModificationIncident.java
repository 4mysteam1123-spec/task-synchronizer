package org.tasksyncronizer.core.connector;

/**
 * A third party changed the entity between a connector's read and its write
 * (D108).
 *
 * <p>Only reachable for a {@code supportsPartialUpdate: false} connector: one
 * that patches has no read-to-write window to lose a write in. Raising this
 * rather than writing anyway is the whole point — the alternative is silently
 * clobbering the intervening change.
 *
 * <p>{@link #CLASSIFIER} is the machine-readable incident code from D70's set,
 * which {@code sync_incident} is keyed by. That table and its enum belong to
 * the incident-handling capability; this constant is the value this capability
 * contributes to it (D108 extends D70), kept here as a string so the two do not
 * have to land in the same change.
 */
public class ConcurrentModificationIncident extends ConnectorException {

    /** D70 classifier value for this incident. */
    public static final String CLASSIFIER = "CONCURRENT_MODIFICATION";

    private final String entityId;

    public ConcurrentModificationIncident(String entityId, String message) {
        super(message);
        this.entityId = entityId;
    }

    public ConcurrentModificationIncident(String entityId, String message, Throwable cause) {
        super(message, cause);
        this.entityId = entityId;
    }

    public String entityId() {
        return entityId;
    }

    public String classifier() {
        return CLASSIFIER;
    }
}
