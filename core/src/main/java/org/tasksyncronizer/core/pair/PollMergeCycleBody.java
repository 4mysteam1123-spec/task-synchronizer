package org.tasksyncronizer.core.pair;

import org.tasksyncronizer.core.orchestration.FlowJobHandler;

/**
 * The poll/merge work {@code change-detection} fills into the tick this
 * capability registers ({@code POLL_MERGE_TICK}, D34).
 *
 * <p>A type of its own rather than a bare {@link FlowJobHandler}, so the
 * handoff is wire-able: {@code orchestration} refuses a second handler for the
 * same job kind, so change-detection cannot register its own tick — it
 * contributes this instead, and the deployment picks it up without either
 * capability's wiring changing. A deployment with no implementation runs the
 * tick's state work alone, which is what ships today.
 *
 * <p>It receives the same {@code flowId} and locked {@code DSLContext} the
 * handler was handed, and every {@code entity_pair} write it makes travels that
 * context — the connection holding the flow's advisory lock.
 */
@FunctionalInterface
public interface PollMergeCycleBody extends FlowJobHandler {
}
