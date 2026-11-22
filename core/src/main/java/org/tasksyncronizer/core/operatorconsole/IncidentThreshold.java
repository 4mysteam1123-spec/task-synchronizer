package org.tasksyncronizer.core.operatorconsole;

import com.fasterxml.jackson.databind.JsonNode;
import org.jooq.DSLContext;

import java.util.UUID;

/**
 * Stops a flow that keeps breaking on the same cause (OPS-11).
 *
 * <p><b>One number, two failures.</b> Counted only within a tick, a threshold
 * catches an explosion — one typo, thousands of records at once — and misses a
 * trickle: five pairs a tick against a hundred never stops a flow, while a day
 * of it collects thousands of stuck pairs behind a single incident row that does
 * not even stand out in a list. Counted over the flow's <em>open</em> incidents
 * it catches both, because a burst is immediately visible in the same total, and
 * it resets itself when the cause closes, so nothing has to zero it.
 *
 * <p><b>Evaluated in every job that raises incidents</b>, each under its own
 * advisory lock. Only in the poll tick it would not do the job it exists for:
 * the explosion — a refusal repeating on every record — happens in the backfill,
 * and the backfill holds the lock for whole batches, so the poll would not get
 * it for a long time and the flow would go on burning records exactly as the
 * threshold exists to stop.
 *
 * <p><b>The flow stops, not one of its selections.</b> An active flow whose work
 * is quietly extinguished is indistinguishable from a healthy one, and a
 * divergence between desired state and schedule is what the platform presents
 * elsewhere as a fault (FAPI-5) — so it must not produce one itself. The cost of
 * stopping the whole flow, including selections that are fine, is a pause: the
 * document, the load progress and the pairs all survive it.
 */
@FunctionalInterface
public interface IncidentThreshold {

    /**
     * Stops {@code flowId} if it has passed what its document allows.
     *
     * <p>Called at the end of a job, after it has committed its own work: a job
     * that stopped its flow half way would abandon the records it had read.
     *
     * @param document the flow's stored document, as the job read it — never a
     *                 second read of its own, which could return a newer version
     *                 than the job is running under
     */
    void enforce(UUID flowId, JsonNode document, DSLContext lockedContext);

    /** For a context that does not stop flows: nothing is counted and nothing stops. */
    static IncidentThreshold none() {
        return (flowId, document, lockedContext) -> { };
    }
}
