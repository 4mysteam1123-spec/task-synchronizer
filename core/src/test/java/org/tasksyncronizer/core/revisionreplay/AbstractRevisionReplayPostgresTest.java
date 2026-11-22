package org.tasksyncronizer.core.revisionreplay;

import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.orchestration.FlowRepository;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;

/**
 * This capability's handle on the shared Testcontainers Postgres: the
 * flow-config base's container, Flyway migration and pooled data source, plus
 * the flow row every pair has to name.
 */
abstract class AbstractRevisionReplayPostgresTest extends AbstractFlowConfigPostgresTest {

    static DSLContext dsl() {
        return DSL.using(dataSource(), SQLDialect.POSTGRES);
    }

    static UUID newFlow() {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl()).create(flowId);
        return flowId;
    }

    /**
     * A clock a test moves by hand.
     *
     * <p>Needed wherever what is asserted is that a <em>later</em> step stamped
     * something: a fixed clock makes "this job carried the pair through" and
     * "somebody else did, an hour ago" the same instant, so an
     * incident-closing session would close on either and the assertion would
     * hold with the mechanism removed.
     */
    static final class MovingClock extends Clock {

        private Instant now;

        MovingClock(Instant from) {
            this.now = from;
        }

        void advance(Duration by) {
            now = now.plus(by);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
