package org.tasksyncronizer.core.connector;

/**
 * Base for everything a connector can fail with.
 *
 * <p>Unchecked on purpose: a connector call sits inside a scheduled flow job,
 * where the failure handling that matters is the two retry tiers (D35) and
 * incident classification (D70) — not a {@code catch} block at every call
 * site.
 *
 * <p><b>Never put a credential in the message.</b> Exception messages reach
 * {@code operation_log} and {@code sync_incident}, which D91 puts off limits
 * for secrets.
 */
public class ConnectorException extends RuntimeException {

    public ConnectorException(String message) {
        super(message);
    }

    public ConnectorException(String message, Throwable cause) {
        super(message, cause);
    }
}
