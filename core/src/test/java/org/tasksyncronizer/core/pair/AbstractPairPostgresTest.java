package org.tasksyncronizer.core.pair;

import com.fasterxml.jackson.databind.node.TextNode;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.tasksyncronizer.core.canon.CanonEntity;
import org.tasksyncronizer.core.canon.EntityPairSnapshot;
import org.tasksyncronizer.core.canon.EntityPairSnapshotRepository;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.orchestration.FlowRepository;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * The entity-pair-lifecycle tests' handle on the shared Testcontainers Postgres:
 * the flow-config base's container, Flyway migration and pooled data source,
 * plus the two things these tests need on top of it.
 *
 * <p>The base's pool is what section 7 of this change needs and not merely what
 * it inherits: that section is about which connection a write travels on (D34),
 * and a base that handed every collaborator one shared connection could not
 * tell a write inside the flow's lock from one outside it.
 */
abstract class AbstractPairPostgresTest extends AbstractFlowConfigPostgresTest {

    static DSLContext dsl() {
        return DSL.using(dataSource(), SQLDialect.POSTGRES);
    }

    /** A flow row, which every pair needs before it can name one. */
    static UUID newFlow() {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl()).create(flowId);
        return flowId;
    }

    /**
     * Writes a pair's first canonical snapshot, as a completed creation does.
     *
     * <p>Needed by any test whose subject depends on a pair having <em>been</em>
     * created rather than merely being in {@code SYNCED} — the retry's choice of
     * target above all (PAIR-24). In production the two are inseparable:
     * {@code LoadMatcher.finish} writes the snapshot and moves the pair in one
     * unit of work, so a {@code SYNCED} pair without a snapshot is a state only
     * a test can build.
     */
    static void canonize(UUID pairId) {
        new EntityPairSnapshotRepository(dsl()).save(EntityPairSnapshot.of(pairId, new CanonEntity(
                "any", "task", Instant.parse("2026-09-05T12:00:00Z"), false,
                Map.of(), Map.of("title", TextNode.valueOf("an issue")), 1)));
    }
}
