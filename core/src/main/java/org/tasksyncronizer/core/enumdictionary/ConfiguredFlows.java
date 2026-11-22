package org.tasksyncronizer.core.enumdictionary;

import org.jooq.DSLContext;

import java.util.List;

/**
 * Every configured flow of this deployment, with its desired state — what the
 * dictionary's write path decides ENM-7 and ENM-8 by.
 *
 * <p>A port, for the reason {@code ActiveFlows} and {@code DeployedConnectors}
 * are: {@code flow.state} belongs to {@code flow-admin-api}, a layer above this
 * one, and a query against that column written here would put the lower layer
 * in the upper one's debt.
 *
 * <p>It answers about <em>all</em> flows rather than about a connector pair.
 * Which flows span a pair is read out of their documents, and that reading is
 * this capability's own — pushing it into the port would put the pair's shape
 * into the adapter, where no test of these rules can reach it.
 */
@FunctionalInterface
public interface ConfiguredFlows {

    /** @param dsl the connection to read over; this is not a flow's work and takes no flow lock */
    List<ConfiguredFlow> all(DSLContext dsl);
}
