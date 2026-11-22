package org.tasksyncronizer.core.connector;

/**
 * A failure worth trying again: a timeout, a 5xx, a dropped connection, a
 * rate-limit rejection.
 *
 * <p>This is the signal the in-process retry tier keys on (D35). A connector
 * that wraps every failure in this type turns permanent errors — a 404, a
 * malformed request, a revoked token — into repeated pointless calls against
 * the external API, so classify honestly: anything that will fail identically
 * on the next attempt is a plain {@link ConnectorException}.
 */
public class TransientConnectorException extends ConnectorException {

    public TransientConnectorException(String message) {
        super(message);
    }

    public TransientConnectorException(String message, Throwable cause) {
        super(message, cause);
    }
}
