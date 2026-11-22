package org.tasksyncronizer.core.activation;

import java.util.UUID;

/**
 * Told that a flow has stopped doing work, so whatever a capability holds
 * <em>in this process</em> on that flow's behalf can be let go.
 *
 * <p>A port, for the same reason {@code ActiveFlows} and {@code DeployedConnectors}
 * are: activation must not read a capability that sits above or beside it.
 * Today's one implementation drops change-detection's per-flow meters, which a
 * gauge would otherwise re-read at every scrape for the life of the JVM — a flow
 * an operator deliberately stopped publishing a staleness that grows for ever.
 *
 * <p><b>Not a place to do work.</b> It runs inside {@link FlowActivation#deactivate},
 * which holds no flow advisory lock and must stay able to stop a flow that is
 * busy (F12). A listener that wrote {@code entity_pair} rows would be writing
 * them outside the lock (D34); a listener that blocked would make stopping a
 * flow conditional on something else finishing. It is process-local state that
 * belongs here and nothing else.
 */
@FunctionalInterface
public interface FlowDeactivationListener {

    void flowDeactivated(UUID flowId);

    /** What a deployment that holds nothing per flow gets. */
    static FlowDeactivationListener none() {
        return flowId -> { };
    }
}
