package org.tasksyncronizer.core.flowadmin;

/**
 * Попытка перехода вне закрытого множества {@link FlowStateTransitions}.
 *
 * <p>Поднимается, а не отвечается молчаливым бездействием: отсутствующий
 * переход — дефект вызывающего, а не состояние, в котором может оказаться
 * поток, и он обязан проявиться там, где написан вызывающий.
 */
public class IllegalFlowStateTransitionException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final FlowState from;
    private final FlowState to;

    public IllegalFlowStateTransitionException(FlowState from, FlowState to) {
        super("flow.state has no transition " + from + " -> " + to
                + "; the transition set of FAPI-4 is closed, so this is a defect in the caller"
                + " rather than a state a flow can reach");
        this.from = from;
        this.to = to;
    }

    public FlowState from() {
        return from;
    }

    public FlowState to() {
        return to;
    }
}
