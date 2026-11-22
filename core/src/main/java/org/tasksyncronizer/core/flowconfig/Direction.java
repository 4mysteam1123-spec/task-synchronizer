package org.tasksyncronizer.core.flowconfig;

/**
 * A direction of propagation, as a configured rule expresses it (D106's
 * {@code appliesTo: toOwn | toExternal}).
 *
 * <p>Resolved to a concrete {@link SideLabel} only through
 * {@link FlowConfigEnvelope#sideFor(Direction)}, which reads the flow's own-system
 * designation. Nothing else derives a direction from a side label: if a second
 * place did, the two would disagree the first time a flow declares side
 * {@code B} as its own system.
 */
public enum Direction {

    /** Toward the organization's own system. */
    TO_OWN,

    /** Toward the external business system. */
    TO_EXTERNAL
}
