package org.tasksyncronizer.core.initialload;

import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.Map;
import java.util.Optional;

/**
 * Where a load gets the connector serving a side of its flow.
 *
 * <p>A port rather than a direct dependency on a registry, for the reason
 * {@code DeployedConnectors} is one: a flow's configuration names its two
 * connectors <em>by name</em> (N10 — a side declaration carries no credential
 * and no client), while which object serves that name, and how it was built, is
 * the deployment's business.
 */
@FunctionalInterface
public interface Connectors {

    /** Empty when this deployment serves no connector by that name. */
    Optional<Connector> byName(String connector);

    /**
     * The connector serving one side of {@code flow}.
     *
     * <p>Here rather than repeated at each of the load's three call sites. What
     * it says when the name is unserved is the deployment diagnostic an
     * operator reads first, and three copies of it are three chances for the
     * one that gets improved not to be the one that fires.
     *
     * @throws IllegalStateException if this deployment serves no connector by
     *         the name that side declares
     */
    default Connector forSide(FlowConfigEnvelope flow, SideLabel side) {
        String name = flow.connectorOf(side);
        return byName(name).orElseThrow(() -> new IllegalStateException(
                "Flow side " + side + " names connector '" + name
                        + "', which this deployment does not serve"));
    }

    /** The fixed set a test or a single-connector deployment runs. */
    static Connectors of(Map<String, Connector> byName) {
        Map<String, Connector> copy = Map.copyOf(byName);
        return connector -> Optional.ofNullable(copy.get(connector));
    }
}
