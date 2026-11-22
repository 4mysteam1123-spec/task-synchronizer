package org.tasksyncronizer.core.orchestration;

/**
 * Thrown when the database could not be reached to take or release a flow's
 * advisory lock. The job does not run: without the lock there is no
 * exclusivity guarantee to run under (D34).
 */
public class FlowLockException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public FlowLockException(String message, Throwable cause) {
        super(message, cause);
    }
}
