package org.tasksyncronizer.core.coverage;

import java.util.UUID;

/**
 * Whether a flow's desired state is active (FAPI-4) — the one thing this
 * capability has to know about a column it does not own.
 *
 * <p>A port for the reason {@code ActiveFlows} is one: {@code flow.state}
 * belongs to {@code flow-admin-api}, a layer above this one, and a query
 * written here would put the lower layer in the upper one's debt. It is asked
 * twice and answered the same way both times — coverage is not computed for a
 * running flow (COV-18), and an enumeration that began before a start must not
 * go on reading against a document the flow is now executing.
 */
@FunctionalInterface
public interface RunningFlows {

    boolean isActive(UUID flowId);

    /** A deployment where nothing is running — what a test over stopped flows says. */
    static RunningFlows none() {
        return flowId -> false;
    }
}
