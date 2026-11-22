package org.tasksyncronizer.core.operatorconsole;

import java.util.UUID;

/**
 * A decision naming an incident this deployment has no row for (OPS-8).
 *
 * <p>Its own type rather than an {@link IllegalArgumentException}, for the
 * reason {@code UnknownFlowException} is one: the caller wrote an id that names
 * nothing, and a surface that cannot tell that from a defect of its own answers
 * both with a 500 — sending an operator to the service log for a mistake they
 * can see and correct themselves.
 */
public class UnknownIncidentException extends RuntimeException {

    private final UUID incidentId;

    public UnknownIncidentException(UUID incidentId) {
        super("No incident " + incidentId);
        this.incidentId = incidentId;
    }

    public UUID incidentId() {
        return incidentId;
    }
}
