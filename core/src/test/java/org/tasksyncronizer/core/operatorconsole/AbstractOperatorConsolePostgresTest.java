package org.tasksyncronizer.core.operatorconsole;

import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import com.fasterxml.jackson.databind.node.TextNode;
import org.tasksyncronizer.core.canon.CanonEntity;
import org.tasksyncronizer.core.canon.EntityPairSnapshot;
import org.tasksyncronizer.core.canon.EntityPairSnapshotRepository;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.orchestration.FlowRepository;
import org.tasksyncronizer.core.pair.EntityPairIdentity;
import org.tasksyncronizer.core.pair.EntityPairRepository;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * This capability's handle on the shared Testcontainers Postgres: the
 * flow-config base's container, Flyway migration and pooled data source, plus
 * the two rows every {@code sync_incident} row may name — a flow, and a pair.
 */
abstract class AbstractOperatorConsolePostgresTest extends AbstractFlowConfigPostgresTest {

    static final String TASK = "task";

    static DSLContext dsl() {
        return DSL.using(dataSource(), SQLDialect.POSTGRES);
    }

    static UUID newFlow() {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl()).create(flowId);
        return flowId;
    }

    /** A pair of this flow, named on side {@code A} only, as a reserved one is. */
    static UUID newPair(UUID flowId, String externalId) {
        return new EntityPairRepository()
                .createPending(dsl(), new EntityPairIdentity(flowId, TASK, externalId, null), Instant.now())
                .id();
    }

    /**
     * Writes a pair's first canonical snapshot, as a completed creation does.
     *
     * <p>Needed wherever a test's subject depends on the pair having <em>been</em>
     * created rather than merely being in {@code SYNCED} — a retry's choice of
     * target above all (PAIR-24). In production the two are inseparable, so a
     * {@code SYNCED} pair with no snapshot is a state only a test can build.
     */
    static void canonize(UUID pairId) {
        new EntityPairSnapshotRepository(dsl()).save(EntityPairSnapshot.of(pairId, new CanonEntity(
                "any", TASK, Instant.parse("2026-09-05T12:00:00Z"), false,
                Map.of(), Map.of("title", TextNode.valueOf("an issue")), 1)));
    }
}
