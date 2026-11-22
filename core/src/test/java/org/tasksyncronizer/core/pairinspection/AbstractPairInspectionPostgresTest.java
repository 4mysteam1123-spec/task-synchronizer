package org.tasksyncronizer.core.pairinspection;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.tasksyncronizer.core.canon.CanonEntity;
import org.tasksyncronizer.core.canon.EntityPairSnapshot;
import org.tasksyncronizer.core.canon.EntityPairSnapshotRepository;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.orchestration.FlowRepository;
import org.tasksyncronizer.core.pair.EntityPairIdentity;
import org.tasksyncronizer.core.pair.EntityPairRepository;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * This capability's handle on the shared Testcontainers Postgres: the
 * flow-config base's container, Flyway migration and pooled data source, plus
 * the rows an inspected pair is assembled from — a flow with a document, a
 * pair, and a snapshot.
 */
abstract class AbstractPairInspectionPostgresTest extends AbstractFlowConfigPostgresTest {

    static final String TASK = "task";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    static DSLContext dsl() {
        return DSL.using(dataSource(), SQLDialect.POSTGRES);
    }

    static UUID newFlow() {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl()).create(flowId);
        return flowId;
    }

    /** A flow carrying a stored document, which is what the card renders addresses from. */
    static UUID newFlow(String document) {
        UUID flowId = newFlow();
        new FlowConfigRepository().save(dsl(), flowId, json(document), 0L);
        return flowId;
    }

    static UUID newPair(UUID flowId, String externalIdA, String externalIdB) {
        return new EntityPairRepository()
                .createPending(dsl(),
                        new EntityPairIdentity(flowId, TASK, externalIdA, externalIdB),
                        Instant.now())
                .id();
    }

    static void canonize(UUID pairId, Map<String, com.fasterxml.jackson.databind.JsonNode> fields) {
        new EntityPairSnapshotRepository(dsl()).save(EntityPairSnapshot.of(pairId, new CanonEntity(
                "any", TASK, Instant.parse("2026-09-05T12:00:00Z"), false, Map.of(), fields, 1)));
    }

    static void canonize(UUID pairId) {
        canonize(pairId, Map.of("title", TextNode.valueOf("an issue")));
    }

    static JsonNode json(String document) {
        try {
            return MAPPER.readTree(document);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
