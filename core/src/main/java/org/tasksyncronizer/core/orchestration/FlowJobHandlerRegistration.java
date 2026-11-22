package org.tasksyncronizer.core.orchestration;

import java.util.Objects;

/**
 * A {@link FlowJobHandler} together with the {@link FlowJobKind} it implements.
 *
 * <p>This is how a capability that owns scheduled work plugs into the
 * scheduler without the wiring module knowing what the work is: it contributes
 * one registration, and {@link FlowJobScheduler} routes that kind of job to it.
 * The pairing exists because a handler is a function — it cannot say for
 * itself which kind it serves.
 */
public record FlowJobHandlerRegistration(FlowJobKind kind, FlowJobHandler handler) {

    public FlowJobHandlerRegistration {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(handler, "handler");
    }
}
