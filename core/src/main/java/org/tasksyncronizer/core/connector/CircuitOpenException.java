package org.tasksyncronizer.core.connector;

/**
 * The circuit breaker refused the call: the external API has been failing
 * enough that continuing to hammer it is worse than stopping (D19).
 *
 * <p>Transient by inheritance, and that is the intended reading — an open
 * circuit says "not now", not "never". The in-process retry tier deliberately
 * does <em>not</em> retry it (retrying inside the window is what the breaker
 * exists to prevent); the scheduler tier picks the work up on a later tick,
 * by which time the circuit may have closed (D35).
 */
public class CircuitOpenException extends TransientConnectorException {

    public CircuitOpenException(String message, Throwable cause) {
        super(message, cause);
    }
}
