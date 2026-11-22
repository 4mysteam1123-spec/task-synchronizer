package org.tasksyncronizer.core.conflictdecisions;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.flowadmin.FlowStateRepository;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.FlowConfigRepository;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.initialload.Connectors;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.IncidentDetail;
import org.tasksyncronizer.core.operatorconsole.OperatorJournal;
import org.tasksyncronizer.core.operatorconsole.RaisedIncident;
import org.tasksyncronizer.core.operatorconsole.Resolution;
import org.tasksyncronizer.core.operatorconsole.ResolutionRepository;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;
import org.tasksyncronizer.core.orchestration.FlowLock;
import org.tasksyncronizer.core.orchestration.FlowRepository;
import org.tasksyncronizer.core.pair.EntityPairIdentity;
import org.tasksyncronizer.core.pair.EntityPairRepository;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task 2.3: the newest member of the family {@code AdminOperationsTakeNoFlowLockTest},
 * {@code ResolutionInsertTakesNoFlowLockTest} and the rest — accepting a decision
 * about one pair takes no flow lock and writes nothing but {@code resolution}
 * (OPS-8, D34).
 *
 * <p>The pair is moved by the tick that applies the decision, under the lock;
 * an acceptance that moved it, or owed it a re-read, would be a write to
 * {@code entity_pair} outside that lock — and an acceptance that took the lock
 * would queue an operator's decision behind the very cycle that is failing.
 */
class PairDecisionsTakeNoFlowLockTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Instant NOON = Instant.parse("2026-10-01T12:00:00Z");

    @Test
    @DisplayName("OPS-8: a side is taken while the flow's lock is held by a running job")
    void aDecisionIsAcceptedWhileTheFlowLockIsHeld() throws Exception {
        UUID flowId = newFlow();
        UUID pairId = newPair(flowId);
        UUID incidentId = diverged(flowId, pairId);
        PairDecisions decisions = decisions();

        CountDownLatch lockHeld = new CountDownLatch(1);
        CountDownLatch releaseLock = new CountDownLatch(1);
        Thread job = new Thread(() -> new FlowLock(dataSource()).tryRunExclusively(flowId, locked -> {
            lockHeld.countDown();
            try {
                releaseLock.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }));
        job.start();
        try {
            assertThat(lockHeld.await(30, TimeUnit.SECONDS)).isTrue();
            AtomicReference<UUID> taken = new AtomicReference<>();
            AtomicReference<UUID> reread = new AtomicReference<>();
            Thread decide = new Thread(() -> {
                taken.set(decisions.takeSide(incidentId, SideLabel.A,
                        new Resolution.ShownField("s", "a", "b"), "because").resolutionId());
                reread.set(decisions.rereadPair(pairId).resolutionId());
            });
            decide.start();
            decide.join(Duration.ofSeconds(10));

            assertThat(decide.isAlive())
                    .as("a decision that waited on the flow lock would still be running here")
                    .isFalse();
            assertThat(taken.get()).isNotNull();
            assertThat(reread.get()).isNotNull();
        } finally {
            releaseLock.countDown();
            job.join();
        }
    }

    @Test
    @DisplayName("OPS-8: accepting writes no pair and no incident — the tick moves the pair")
    void acceptingWritesNothingButTheDecision() {
        UUID flowId = newFlow();
        UUID pairId = newPair(flowId);
        UUID incidentId = diverged(flowId, pairId);
        String pairBefore = rowOf("entity_pair", pairId);
        String incidentBefore = rowOf("sync_incident", incidentId);

        decisions().takeSide(incidentId, SideLabel.B, new Resolution.ShownField("s", "a", "b"), "because");
        decisions().rereadPair(pairId);

        assertThat(rowOf("entity_pair", pairId))
                .as("no state moved and no re-read owed: both are the tick's, under the lock (D34)")
                .isEqualTo(pairBefore);
        assertThat(rowOf("sync_incident", incidentId)).isEqualTo(incidentBefore);
        assertThat(new ResolutionRepository().forPair(dsl(), pairId)).hasSize(2);
    }

    private static String rowOf(String table, UUID id) {
        return dsl().fetchOne("select t::text from " + table + " t where id = ?", id).get(0, String.class);
    }

    private PairDecisions decisions() {
        return new PairDecisions(dsl(), new SyncIncidentRepository(), new ResolutionRepository(),
                OperatorJournal.none(), new FlowStateRepository(), new EntityPairRepository(),
                new FlowConfigRepository(),
                Connectors.of(Map.of("own-system", InMemoryConnector.builder().build(),
                        "jira", InMemoryConnector.builder().build())),
                "operator", Clock.fixed(NOON, ZoneOffset.UTC));
    }

    private static UUID diverged(UUID flowId, UUID pairId) {
        SyncIncidentRepository incidents = new SyncIncidentRepository();
        incidents.raise(dsl(), RaisedIncident.onPair(flowId, "task", pairId, SideLabel.B, "EXT-1", "OWN-1",
                IncidentDetail.of(IncidentClassifier.BOTH_SIDES_DIVERGED, Map.of(
                        "canonField", "title", "errorType", "NoMasterDeclared", "message", "m"))), NOON);
        return incidents.open(dsl(), flowId).get(0).id();
    }

    private static UUID newFlow() {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl()).create(flowId);
        try {
            new FlowConfigRepository().save(dsl(), flowId, MAPPER.readTree("""
                    {"sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                     "selections": {"task": {"mappings": {"A": {"canonFields": {}}, "B": {"canonFields": {}}}}}}"""),
                    0);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        return flowId;
    }

    private static UUID newPair(UUID flowId) {
        UUID id = new EntityPairRepository().createPending(dsl(),
                new EntityPairIdentity(flowId, "task", "OWN-1", "EXT-1"), NOON).id();
        dsl().execute("update entity_pair set state = 'SYNCED' where id = ?", id);
        return id;
    }

    private static DSLContext dsl() {
        return DSL.using(dataSource(), SQLDialect.POSTGRES);
    }
}
