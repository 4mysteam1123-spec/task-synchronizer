package org.tasksyncronizer.core.flowconfig;

import java.util.Objects;
import java.util.Set;

/**
 * Which connectors this deployment serves, as the save path needs to know them:
 * by name, and by nothing else.
 *
 * <p>A side of a flow declares its connector <em>by name</em> (N10 — a side
 * declaration carries no credential and no client), so a name no deployed
 * connector answers to is a typo, and a typo in it is worth rejecting: a side
 * with no connector behind it can be neither read nor written, and the flow
 * would never have started working (FC-5.4).
 *
 * <p>A port rather than a direct dependency on a registry, for the reason
 * {@code Connectors} is one: which object serves a name, and how it was built,
 * is the deployment's business and not the configuration's. It answers one
 * question because one is all this capability may ask — what a connector can
 * do belongs to {@code capabilities()}, and what its external system holds the
 * platform does not read at all.
 */
@FunctionalInterface
public interface DeployedConnectors {

    /**
     * Accepts every name.
     *
     * <p>For a deployment — or a test — that has not been told which connectors
     * exist. It cannot tell a typo from a connector it simply does not know
     * about, and reporting every side of every document as misnamed would be
     * noise rather than a finding.
     */
    static DeployedConnectors unknown() {
        return connector -> true;
    }

    /** Exactly these names, which is what a deployment serving connectors knows. */
    static DeployedConnectors named(Set<String> names) {
        Set<String> copy = Set.copyOf(Objects.requireNonNull(names, "names"));
        return copy::contains;
    }

    /** Whether a connector by this name is deployed. */
    boolean knows(String connector);
}
