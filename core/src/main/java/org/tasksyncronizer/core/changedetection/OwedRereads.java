package org.tasksyncronizer.core.changedetection;

import org.jooq.DSLContext;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.StoredFlowConfig;

import java.time.Instant;
import java.util.UUID;

/**
 * The step of a poll tick that carries out the re-reads a verdict owed (CD-23,
 * D150).
 *
 * <p>A port with a no-op default rather than a branch in the tick, the shape
 * {@code ChangeApplication} has: "this deployment does not re-read" is then a
 * bean somebody left out, visible in the wiring.
 */
public interface OwedRereads {

    /**
     * Reads, by address, up to {@code limit} of this flow's owed sides, oldest
     * first, and hands each record to {@code delivery}.
     *
     * @return how many debts it reached an answer on
     */
    int run(
            UUID flowId,
            StoredFlowConfig stored,
            FlowConfigEnvelope flow,
            RecordDelivery.Session delivery,
            int limit,
            Instant deadline,
            DSLContext lockedContext);

    /** For a context that deploys no re-read step: debts stand until a window answers them. */
    static OwedRereads none() {
        return (flowId, stored, flow, delivery, limit, deadline, lockedContext) -> 0;
    }
}
