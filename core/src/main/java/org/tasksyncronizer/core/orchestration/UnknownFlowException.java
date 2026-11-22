package org.tasksyncronizer.core.orchestration;

import java.util.UUID;

/**
 * Thrown when a job names a flow that has no {@code flow} row — and therefore
 * no lock key to be exclusive on. Rather than run the job unprotected, the
 * attempt fails: an unlockable job mutating {@code entity_pair} is exactly
 * the D34 violation that surfaces later as a rare, non-reproducible
 * discrepancy.
 */
public class UnknownFlowException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final UUID flowId;

    public UnknownFlowException(UUID flowId) {
        super("No flow row (and so no advisory lock key) for flow " + flowId);
        this.flowId = flowId;
    }

    /** The flow that has no row — named, so a caller can report it without parsing the message. */
    public UUID flowId() {
        return flowId;
    }
}
