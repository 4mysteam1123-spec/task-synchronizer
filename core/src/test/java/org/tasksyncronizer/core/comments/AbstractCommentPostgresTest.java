package org.tasksyncronizer.core.comments;

import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.orchestration.FlowRepository;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairIdentity;
import org.tasksyncronizer.core.pair.EntityPairRepository;

import java.util.UUID;

/**
 * This capability's handle on the shared Testcontainers Postgres, plus the two
 * rows every carrier row has to name: a flow and a pair.
 */
abstract class AbstractCommentPostgresTest extends AbstractFlowConfigPostgresTest {

    static DSLContext dsl() {
        return DSL.using(dataSource(), SQLDialect.POSTGRES);
    }

    static UUID newFlow() {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl()).create(flowId);
        return flowId;
    }

    /** A pair naming both of its sides — which is what the job's selection is by (CMT-8). */
    static UUID pairedRecord(UUID flowId, String idOnA, String idOnB) {
        EntityPairRepository pairs = new EntityPairRepository();
        EntityPair pair = pairs.createPending(dsl(),
                new EntityPairIdentity(flowId, "task", idOnA, null), java.time.Instant.now());
        pairs.recordCounterpart(dsl(), pair.id(), SideLabel.B, idOnB);
        return pair.id();
    }
}
