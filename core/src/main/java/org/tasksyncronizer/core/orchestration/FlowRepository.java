package org.tasksyncronizer.core.orchestration;

import org.jooq.DSLContext;

import java.util.Optional;
import java.util.UUID;

import static org.tasksyncronizer.core.jooq.tables.Flow.FLOW;

/**
 * Reads and writes the one {@code flow} column orchestration owns: {@code
 * lock_key}, the per-flow advisory-lock key (D120). Flow configuration,
 * version, master role and state live on the same table but belong to other
 * capabilities.
 *
 * <p>The key itself is assigned by the column's sequence default, not by this
 * class — so a flow created by any other path (an operator's raw INSERT, a
 * future configuration API) still gets a unique key.
 */
public final class FlowRepository {

    private final DSLContext dsl;

    public FlowRepository(DSLContext dsl) {
        this.dsl = dsl;
    }

    /**
     * Creates a flow and returns the lock key the database assigned to it.
     */
    public long create(UUID flowId) {
        return dsl.insertInto(FLOW)
                .set(FLOW.ID, flowId)
                .returningResult(FLOW.LOCK_KEY)
                .fetchSingle()
                .value1();
    }

    public Optional<Long> findLockKey(UUID flowId) {
        return dsl.select(FLOW.LOCK_KEY)
                .from(FLOW)
                .where(FLOW.ID.eq(flowId))
                .fetchOptional()
                .map(record -> record.value1());
    }
}
