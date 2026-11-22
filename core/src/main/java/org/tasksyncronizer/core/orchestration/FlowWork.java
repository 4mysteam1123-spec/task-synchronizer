package org.tasksyncronizer.core.orchestration;

import org.jooq.DSLContext;

/**
 * The body of a job that mutates one flow's rows, run by
 * {@link FlowLock#tryRunExclusively}.
 *
 * <p>The {@link DSLContext} handed in is bound to the connection that holds
 * the flow's advisory lock. Flow-mutating work SHALL go through it rather
 * than through a separately obtained connection: the lock's lifetime is that
 * connection's lifetime (D34), so writes issued elsewhere could outlive the
 * exclusivity they rely on.
 */
@FunctionalInterface
public interface FlowWork {

    void run(DSLContext lockedContext);
}
