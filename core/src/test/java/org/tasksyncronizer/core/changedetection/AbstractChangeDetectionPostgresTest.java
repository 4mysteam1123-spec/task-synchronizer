package org.tasksyncronizer.core.changedetection;

import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.orchestration.FlowRepository;

import java.util.UUID;

/**
 * This capability's handle on the shared Testcontainers Postgres: the
 * flow-config base's container, Flyway migration and pooled data source, plus
 * the flow row every {@code watermark} row has to name.
 */
abstract class AbstractChangeDetectionPostgresTest extends AbstractFlowConfigPostgresTest {

    static DSLContext dsl() {
        return DSL.using(dataSource(), SQLDialect.POSTGRES);
    }

    static UUID newFlow() {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl()).create(flowId);
        return flowId;
    }
}
