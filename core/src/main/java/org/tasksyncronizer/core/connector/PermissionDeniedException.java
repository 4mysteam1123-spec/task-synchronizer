package org.tasksyncronizer.core.connector;

/**
 * The integration account may not do what the flow asked (D70,
 * {@code PERMISSION_DENIED}).
 *
 * <p>Permanent by construction, and that is why it is a plain
 * {@link ConnectorException}: a right that has not been granted is not granted
 * on the next attempt either, and retrying spends the call budget to learn
 * nothing.
 *
 * <p>A refusal on an <em>enumeration</em> touches no record at all, so what it
 * says is about the flow and not about a pair — which is what makes it a
 * flow-level incident (OPS-3), and why the threshold that counts pairs would
 * never fire for it.
 */
public class PermissionDeniedException extends ConnectorException {

    public PermissionDeniedException(String message) {
        super(message);
    }

    public PermissionDeniedException(String message, Throwable cause) {
        super(message, cause);
    }
}
