package org.tasksyncronizer.core.links;

import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.orchestration.FlowRepository;
import org.tasksyncronizer.core.pair.DeferredOperation;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairIdentity;
import org.tasksyncronizer.core.pair.EntityPairRepository;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The {@code pending_operation} table under entity-pair-lifecycle's
 * {@code DeferredOperations} (F11, D28): the same contract that capability's
 * in-memory double stands for, judged against the real rows.
 */
class PendingOperationsTest extends AbstractFlowConfigPostgresTest {

    private static final Instant NOW = Instant.parse("2026-08-19T10:00:00Z");
    private static final String TASK = "task";

    private final PendingOperations operations = new PendingOperations();
    private final EntityPairRepository pairs = new EntityPairRepository();

    @Test
    void aRecordedWaitIsUnresolvedUntilItIsResolved() {
        EntityPair pair = pending(newFlow(), "EXT-1");

        DeferredOperation wait = operations.record(dsl(), pair.id(), "link:B:EXT-2", NOW);

        assertThat(operations.unresolvedFor(dsl(), pair.id())).containsExactly(wait);
        operations.markResolved(dsl(), wait.id(), NOW.plusSeconds(60));
        assertThat(operations.unresolvedFor(dsl(), pair.id())).isEmpty();
    }

    @Test
    void anAbandonedWaitIsNotAResolvedOne() {
        EntityPair pair = pending(newFlow(), "EXT-1");
        operations.record(dsl(), pair.id(), "link:B:EXT-2", NOW);

        operations.closeAsAbandoned(dsl(), pair.id(), NOW.plusSeconds(60));

        assertThat(operations.unresolvedFor(dsl(), pair.id()))
                .as("nothing is left to wait for, which is what expiry means for the rows")
                .isEmpty();
        assertThat(operations.resolveDependency(dsl(), pair.identity().flowId(),
                LinkDependency.on(SideLabel.B, "EXT-2"), NOW.plusSeconds(120)))
                .as("a dependency arriving after expiry ends no wait: the pair has already been "
                        + "moved to ERROR, and resurrecting the row would resume it silently (D30)")
                .isZero();
    }

    @Test
    void aRecordArrivingEndsEveryWaitOnItInItsOwnFlowAndNoOther() {
        UUID flowId = newFlow();
        UUID otherFlow = newFlow();
        EntityPair waiting = pending(flowId, "EXT-1");
        EntityPair alsoWaiting = pending(flowId, "EXT-2");
        EntityPair elsewhere = pending(otherFlow, "EXT-3");
        String dependency = LinkDependency.on(SideLabel.B, "EXT-9").key();
        operations.record(dsl(), waiting.id(), dependency, NOW);
        operations.record(dsl(), alsoWaiting.id(), dependency, NOW);
        operations.record(dsl(), elsewhere.id(), dependency, NOW);

        int ended = operations.resolveDependency(
                dsl(), flowId, LinkDependency.on(SideLabel.B, "EXT-9"), NOW.plusSeconds(60));

        assertThat(ended).isEqualTo(2);
        assertThat(operations.unresolvedFor(dsl(), waiting.id())).isEmpty();
        assertThat(operations.unresolvedFor(dsl(), elsewhere.id()))
                .as("another flow's records are another flow's business, and its pairs are written "
                        + "under its own lock (D34)")
                .hasSize(1);
    }

    @Test
    void v12RewritesTheWaitsRecordedUnderTheOldKeyShape() {
        UUID flowId = newFlow();
        EntityPair plain = pending(flowId, "EXT-1");
        EntityPair escaped = pending(flowId, "EXT-2");
        // The shape `LinkDependency.key()` produced while the selection was
        // still part of the key: `link:<selection>:<side>:<id>`, with both
        // unconstrained parts escaped.
        operations.record(dsl(), plain.id(), "link:task:B:EXT-9", NOW);
        operations.record(dsl(), escaped.id(), "link:a\\:b:B:EXT\\:9", NOW);

        dsl().execute(rewriteStatementOfV12());

        assertThat(dependencyOf(plain))
                .as("a wait ends by string comparison against what resolution builds today, so a"
                        + " key left in the old shape is one nothing will ever produce again: the"
                        + " pair sits until the TTL moves it to ERROR (D30, D-U4)")
                .isEqualTo(LinkDependency.on(SideLabel.B, "EXT-9").key());
        assertThat(dependencyOf(escaped))
                .as("the selection was escaped when it was written, so the part ends at the first"
                        + " *unescaped* colon — cutting at the first colon of any kind would leave"
                        + " the rest of the selection sitting in the key")
                .isEqualTo(LinkDependency.on(SideLabel.B, "EXT:9").key());
    }

    /**
     * The rewrite exactly as V12 ships it, so this proves the shipped statement
     * rather than a copy of it that can drift away from the migration.
     */
    private static String rewriteStatementOfV12() {
        String migration = migrationSource("db/migration/V12__entity_pair_target_lookup.sql");
        int start = migration.indexOf("update pending_operation");
        assertThat(start).as("V12 is expected to rewrite the recorded keys").isNotNegative();
        return migration.substring(start, migration.indexOf(';', start));
    }

    private static String migrationSource(String resource) {
        try (var stream = PendingOperationsTest.class.getClassLoader().getResourceAsStream(resource)) {
            return new String(Objects.requireNonNull(stream, resource).readAllBytes(), UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private String dependencyOf(EntityPair pair) {
        return operations.unresolvedFor(dsl(), pair.id()).get(0).dependency();
    }

    @Test
    void aWaitCannotBeRecordedForAPairThatDoesNotExist() {
        assertThatThrownBy(() -> operations.record(dsl(), UUID.randomUUID(), "link:B:EXT-2", NOW))
                .as("the flow the row belongs to comes off the pair; without one there is no flow "
                        + "whose job would ever resume it")
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aWaitWhoseSubjectTheSourceNoLongerNamesIsWithdrawnRatherThanResolved() {
        // LINK-26: "resolved" means the dependency appeared, which is what lets
        // a pair resume; "abandoned" means the TTL ran out, which takes it to
        // ERROR. "Nobody asks for this link any more" is a third fact —
        // resuming is right, but nothing appeared — and V10 already refused
        // once to fold two outcomes into one column.
        UUID flowId = newFlow();
        EntityPair pair = pending(flowId, "EXT-1");
        operations.record(dsl(), pair.id(), LinkDependency.on(SideLabel.B, "EXT-8").key(), NOW);
        operations.record(dsl(), pair.id(), LinkDependency.on(SideLabel.B, "EXT-9").key(), NOW);

        int withdrawn = operations.withdrawLinkWaitsExcept(
                dsl(), pair.id(), SideLabel.B, List.of("EXT-8"), NOW.plusSeconds(60));

        assertThat(withdrawn).isEqualTo(1);
        assertThat(operations.unresolvedFor(dsl(), pair.id()))
                .extracting(DeferredOperation::dependency)
                .containsExactly(LinkDependency.on(SideLabel.B, "EXT-8").key());
        assertThat(operations.resolveDependency(dsl(), flowId,
                LinkDependency.on(SideLabel.B, "EXT-9"), NOW.plusSeconds(120)))
                .as("a target arriving after the source stopped asking for it ends no wait: the"
                        + " wait is closed, and reopening it would resume a pair on a link nobody"
                        + " asked to write")
                .isZero();
    }

    @Test
    void aFreshReadingOfOneSideLeavesTheOtherSidesWaitsAndEveryOtherKindAlone() {
        // A pair can be waiting on a cross-flow lookup (D93) or a recompute
        // (D101) at the same time, and a reading of its links says nothing
        // whatever about those — nor about what was read from the other side.
        UUID flowId = newFlow();
        EntityPair pair = pending(flowId, "EXT-1");
        operations.record(dsl(), pair.id(), LinkDependency.on(SideLabel.A, "OWN-8").key(), NOW);
        operations.record(dsl(), pair.id(), "lookup:sprint:42", NOW);

        operations.withdrawLinkWaitsExcept(
                dsl(), pair.id(), SideLabel.B, List.of(), NOW.plusSeconds(60));

        assertThat(operations.unresolvedFor(dsl(), pair.id()))
                .extracting(DeferredOperation::dependency)
                .containsExactlyInAnyOrder(
                        LinkDependency.on(SideLabel.A, "OWN-8").key(), "lookup:sprint:42");
    }

    private EntityPair pending(UUID flowId, String externalId) {
        return pairs.createPending(
                dsl(), new EntityPairIdentity(flowId, TASK, null, externalId), NOW);
    }

    private static UUID newFlow() {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl()).create(flowId);
        return flowId;
    }

    private static DSLContext dsl() {
        return DSL.using(dataSource(), SQLDialect.POSTGRES);
    }
}