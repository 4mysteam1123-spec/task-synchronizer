package org.tasksyncronizer.core.orchestration;

import org.jooq.DSLContext;

/**
 * The body of a job that may put the flow's lock down while it works an
 * external system, and take it up again (D145, ORCH-3).
 *
 * <p>Separate from {@link FlowWork} rather than replacing it: releasing the
 * lock is admissible under three conditions and no others (see
 * {@link FlowLockWindow}), and a signature every job body shares would make the
 * exception look like an ordinary facility.
 */
@FunctionalInterface
public interface ReleasableFlowWork {

    void run(DSLContext lockedContext, FlowLockWindow window);
}
