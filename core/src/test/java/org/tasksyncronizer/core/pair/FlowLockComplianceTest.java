package org.tasksyncronizer.core.pair;

import com.fasterxml.jackson.databind.node.TextNode;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.canon.CanonCodec;
import org.tasksyncronizer.core.canon.EntityPairSnapshot;
import org.tasksyncronizer.core.canon.SnapshotLinks;
import org.tasksyncronizer.core.canon.EntityPairSnapshotRepository;
import org.tasksyncronizer.core.orchestration.FlowJobHandler;
import org.tasksyncronizer.core.orchestration.FlowLock;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.sql.Connection;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.tasksyncronizer.core.jooq.tables.EntityPair.ENTITY_PAIR;

/**
 * Section 7: every {@code entity_pair} mutation happens inside a
 * {@code FlowJobHandler} invocation for the flow that owns the row, and travels
 * the {@link DSLContext} that handler was handed — the connection holding the
 * flow's advisory lock (D34).
 */
class FlowLockComplianceTest extends AbstractPairPostgresTest {

    private final PairLifecycle lifecycle = new PairLifecycle(
            Clock.fixed(Instant.parse("2026-08-19T10:00:00Z"), ZoneOffset.UTC),
            new InMemoryDeferredOperations());
    private final EntityPairRepository pairs = new EntityPairRepository();
    private final FlowLock lock = new FlowLock(dataSource());

    @Test
    void ofTwoNodesRunningTheSameFlowsPollMergeTickExactlyOneProceeds() {
        UUID flowId = newFlow();
        long before = countPairs();
        AtomicBoolean deferringNodeRan = new AtomicBoolean();
        FlowJobHandler creatingWork = (flow, locked) ->
                lifecycle.createPending(locked,
                        new EntityPairIdentity(flow, "task", UUID.randomUUID().toString(), null));

        boolean firstNodeRan = lock.tryRunExclusively(flowId, nodeA -> {
            creatingWork.run(flowId, nodeA);
            // A second pooled connection is what another node looks like from
            // the database's point of view.
            boolean secondNodeRan = lock.tryRunExclusively(flowId, nodeB -> {
                deferringNodeRan.set(true);
                creatingWork.run(flowId, nodeB);
            });
            assertThat(secondNodeRan).as("the second node defers cleanly rather than failing").isFalse();
        });

        assertThat(firstNodeRan).isTrue();
        assertThat(deferringNodeRan).isFalse();
        assertThat(countPairs())
                .as("no entity_pair row is written by the deferring node")
                .isEqualTo(before + 1);
    }

    @Test
    void theTransitionEntryPointHasNoOverloadThatOmitsTheCallersContext() {
        for (Method method : PairLifecycle.class.getDeclaredMethods()) {
            if (!Modifier.isPublic(method.getModifiers())) {
                continue;
            }
            assertThat(method.getParameterTypes())
                    .as("%s must take the caller's locked context", method.getName())
                    .isNotEmpty();
            assertThat(method.getParameterTypes()[0])
                    .as("%s must take the caller's locked context first", method.getName())
                    .isEqualTo(DSLContext.class);
        }
    }

    @Test
    void theTransitionEntryPointOpensNoConnectionOfItsOwn() {
        assertThat(PairLifecycle.class.getDeclaredFields())
                .as("a data source or connection held here would be a way around the flow's lock")
                .noneSatisfy(field -> assertThat(field.getType())
                        .isIn(javax.sql.DataSource.class, Connection.class));
    }

    @Test
    void aHandlersSnapshotWriteTravelsTheHandlersOwnContext() {
        // Observable rather than asserted by inspection: if the snapshot went
        // over a connection of its own, it would survive a rollback of the
        // handler's transaction and the pair's row would then disagree with
        // its own snapshot.
        UUID flowId = newFlow();
        EntityPair pair = lifecycle.createPending(dsl(),
                new EntityPairIdentity(flowId, "task", "own-1", null));
        EntityPairSnapshot snapshot = new EntityPairSnapshot(pair.id(),
                Map.of("summary", TextNode.valueOf("Written inside the handler")),
                Map.of("summary", CanonCodec.hashFieldValue(TextNode.valueOf("Written inside the handler"))),
                SnapshotLinks.notWritten(), 1);

        assertThatThrownBy(() -> lock.tryRunExclusively(flowId, locked ->
                locked.transaction(configuration -> {
                    DSLContext handlerContext = DSL.using(configuration);
                    new EntityPairSnapshotRepository(handlerContext).save(snapshot);
                    lifecycle.transition(handlerContext, pair.id(), PairState.SYNCED);
                    throw new IllegalStateException("the handler fails midway");
                })))
                .hasMessage("the handler fails midway");

        assertThat(new EntityPairSnapshotRepository(dsl()).findById(pair.id()).orElseThrow().fields())
                .as("the snapshot and its transition are one unit of work, so neither survived")
                .isEmpty();
        assertThat(pairs.find(dsl(), pair.id()).orElseThrow().state()).isEqualTo(PairState.PENDING);
    }

    @Test
    void aFailureBetweenRecordingADependencyAndDeferringLeavesNeither() {
        // A store that writes its row and then leaves the pair's transition to
        // fail: the row is recorded, the guarded update finds the pair no
        // longer in the state it was read in, and raises.
        UUID flowId = newFlow();
        InMemoryDeferredOperations operations = new InMemoryDeferredOperations();
        PairLifecycle lifecycle = lifecycleOn(new DeferredOperations() {
            @Override
            public DeferredOperation record(
                    DSLContext dsl, UUID pairId, String dependency, Instant recordedAt) {
                DeferredOperation recorded = operations.record(dsl, pairId, dependency, recordedAt);
                moveOutOfBand(dsl, pairId);
                return recorded;
            }

            @Override
            public void markResolved(DSLContext dsl, UUID operationId, Instant resolvedAt) {
                operations.markResolved(dsl, operationId, resolvedAt);
            }

            @Override
            public List<DeferredOperation> unresolvedFor(DSLContext dsl, UUID pairId) {
                return operations.unresolvedFor(dsl, pairId);
            }

            @Override
            public java.util.Map<UUID, Instant> oldestUnresolvedByPair(DSLContext dsl, UUID flowId) {
                return operations.oldestUnresolvedByPair(dsl, flowId);
            }

            @Override
            public java.util.Map<UUID, Instant> oldestUnresolvedFor(
                    DSLContext dsl, java.util.Collection<UUID> pairIds) {
                return operations.oldestUnresolvedFor(dsl, pairIds);
            }

            @Override
            public void closeAsAbandoned(DSLContext dsl, UUID pairId, Instant abandonedAt) {
                operations.closeAsAbandoned(dsl, pairId, abandonedAt);
            }
        });
        EntityPair pair = lifecycle.createPending(dsl(),
                new EntityPairIdentity(flowId, "task", "own-torn-defer", null));

        assertThatThrownBy(() -> lock.tryRunExclusively(flowId, locked ->
                lifecycle.defer(locked, pair.id(), "a dependency")))
                .isInstanceOf(IllegalStateException.class);

        assertThat(pairs.find(dsl(), pair.id()).orElseThrow().state())
                .as("the out-of-band write and everything after it rolled back together,"
                        + " so no half-deferral survives")
                .isEqualTo(PairState.PENDING);
    }

    @Test
    void aFailureWhileAbandoningAnExpiredPairsWaitsLeavesItDeferredRatherThanResumable() {
        UUID flowId = newFlow();
        MutableClock clock = new MutableClock(Instant.parse("2026-08-19T12:00:00Z"));
        InMemoryDeferredOperations operations = new InMemoryDeferredOperations();
        PairLifecycle lifecycle = new PairLifecycle(clock, new DeferredOperations() {
            @Override
            public DeferredOperation record(
                    DSLContext dsl, UUID pairId, String dependency, Instant recordedAt) {
                return operations.record(dsl, pairId, dependency, recordedAt);
            }

            @Override
            public void markResolved(DSLContext dsl, UUID operationId, Instant resolvedAt) {
                operations.markResolved(dsl, operationId, resolvedAt);
            }

            @Override
            public List<DeferredOperation> unresolvedFor(DSLContext dsl, UUID pairId) {
                return operations.unresolvedFor(dsl, pairId);
            }

            @Override
            public java.util.Map<UUID, Instant> oldestUnresolvedByPair(DSLContext dsl, UUID flowId) {
                return operations.oldestUnresolvedByPair(dsl, flowId);
            }

            @Override
            public java.util.Map<UUID, Instant> oldestUnresolvedFor(
                    DSLContext dsl, java.util.Collection<UUID> pairIds) {
                return operations.oldestUnresolvedFor(dsl, pairIds);
            }

            @Override
            public void closeAsAbandoned(DSLContext dsl, UUID pairId, Instant abandonedAt) {
                throw new IllegalStateException("the store fails while closing the pair's waits");
            }
        });
        EntityPair pair = lifecycle.createPending(dsl(),
                new EntityPairIdentity(flowId, "task", "own-torn-expiry", null));
        lifecycle.transition(dsl(), pair.id(), PairState.SYNCED);
        lifecycle.defer(dsl(), pair.id(), "a dependency that never arrives");
        clock.advance(Duration.ofHours(1));

        assertThatThrownBy(() -> lock.tryRunExclusively(flowId, locked ->
                lifecycle.expireDeferredPairs(locked, flowId, Duration.ofMinutes(1))))
                .hasMessage("the store fails while closing the pair's waits");

        assertThat(pairs.find(dsl(), pair.id()).orElseThrow().state())
                .as("an expiry that could not abandon the waits is not half-applied: the pair"
                        + " keeps its unresolved rows, rather than becoming a DEFERRED pair with"
                        + " nothing outstanding that the next tick resumes as though the"
                        + " dependency had arrived")
                .isEqualTo(PairState.DEFERRED);
        assertThat(operations.unresolvedFor(dsl(), pair.id())).isNotEmpty();
    }

    @Test
    void aDeferredPairCannotBeMovedByThePlainTransitionEntryPoint() {
        UUID flowId = newFlow();
        EntityPair pair = deferredPair(lifecycle, flowId);

        assertThatThrownBy(() -> lock.tryRunExclusively(flowId, locked ->
                lifecycle.transition(locked, pair.id(), PairState.SYNCED)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("resumeReadyPairs")
                .hasMessageContaining("expireDeferredPairs");

        assertThat(pairs.find(dsl(), pair.id()).orElseThrow().state())
                .as("DEFERRED -> SYNCED exists in D12, but only the methods that also settle the"
                        + " pair's operations may take it")
                .isEqualTo(PairState.DEFERRED);
    }

    /** Simulates another writer between the two writes of one unit of work. */
    private static void moveOutOfBand(DSLContext dsl, UUID pairId) {
        dsl.update(ENTITY_PAIR)
                .set(ENTITY_PAIR.STATE, PairState.ERROR.name())
                .where(ENTITY_PAIR.ID.eq(pairId))
                .execute();
    }

    private static PairLifecycle lifecycleOn(DeferredOperations operations) {
        return new PairLifecycle(
                Clock.fixed(Instant.parse("2026-08-19T12:00:00Z"), ZoneOffset.UTC), operations);
    }

    @Test
    void aHandlerRunningForOneFlowWritesOnlyThatFlowsPairs() {
        UUID owningFlow = newFlow();
        UUID otherFlow = newFlow();
        InMemoryDeferredOperations operations = new InMemoryDeferredOperations();
        PairLifecycle lifecycle = new PairLifecycle(
                Clock.fixed(Instant.parse("2026-08-19T10:00:00Z"), ZoneOffset.UTC), operations);

        EntityPair mine = deferredPair(lifecycle, owningFlow);
        EntityPair theirs = deferredPair(lifecycle, otherFlow);
        operations.unresolvedFor(dsl(), mine.id())
                .forEach(operation -> lifecycle.dependencyAvailable(dsl(), operation.id()));
        operations.unresolvedFor(dsl(), theirs.id())
                .forEach(operation -> lifecycle.dependencyAvailable(dsl(), operation.id()));

        lock.tryRunExclusively(owningFlow, locked -> lifecycle.resumeReadyPairs(locked, owningFlow));

        assertThat(pairs.find(dsl(), mine.id()).orElseThrow().state()).isEqualTo(PairState.SYNCED);
        assertThat(pairs.find(dsl(), theirs.id()).orElseThrow().state())
                .as("another flow's pair is that flow's own tick to write, however ready it is")
                .isEqualTo(PairState.DEFERRED);
    }

    private EntityPair deferredPair(PairLifecycle lifecycle, UUID flowId) {
        EntityPair pair = lifecycle.createPending(dsl(),
                new EntityPairIdentity(flowId, "task", UUID.randomUUID().toString(), null));
        lifecycle.transition(dsl(), pair.id(), PairState.SYNCED);
        return lifecycle.defer(dsl(), pair.id(), "a dependency");
    }

    private static long countPairs() {
        return dsl().fetchCount(ENTITY_PAIR);
    }
}
