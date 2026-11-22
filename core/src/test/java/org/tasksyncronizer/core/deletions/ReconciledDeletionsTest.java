package org.tasksyncronizer.core.deletions;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.orchestration.FlowRepository;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairIdentity;
import org.tasksyncronizer.core.pair.EntityPairRepository;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task 3.4 and test 8.7's other half: D76's second condition, answered from two
 * stored moments rather than from a flag that is cleared (DEL-7, CD-22).
 */
class ReconciledDeletionsTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String TASK = "task";
    private static final Instant NOON = Instant.parse("2026-09-14T12:00:00Z");

    private final ReconciliationPassRepository passes = new ReconciliationPassRepository();
    private final EntityPairRepository pairs = new EntityPairRepository();
    private final ReconciledDeletions deletions = new ReconciledDeletions(passes, pairs);

    @Test
    @DisplayName("DEL-13: what the flow declares is what decides, and nothing else")
    void theFlowsOwnDeclarationDecides() {
        assertThat(deletions.enabledFor(read("""
                {"deletions": {"transferDeletions": true}}"""))).isTrue();
        assertThat(deletions.enabledFor(read("""
                {"deletions": {"transferDeletions": false}}"""))).isFalse();
        assertThat(deletions.enabledFor(read("{}")))
                .as("a flow that says nothing carries no deletion — the platform has now chosen"
                        + " this shape three times, and always because the cost of being wrong"
                        + " cannot be undone")
                .isFalse();
    }

    @Test
    @DisplayName("DEL-7: no mark means no tick saw this side move since the pair last agreed")
    void aSideNoTickSawMoveIsNotDisputed() {
        UUID flowId = newFlow();
        EntityPair pair = pair(flowId);
        passes.recordReconciled(dsl(), flowId, TASK, SideLabel.A,
                ReconciledDeletions.DEFAULT_SCOPE, NOON);

        assertThat(observedFor(flowId, pair)).isFalse();
    }

    @Test
    @DisplayName("DEL-7.2: a mark laid after the last reconciliation disputes the deletion")
    void aMarkSinceTheLastReconciliationDisputesTheDeletion() {
        UUID flowId = newFlow();
        EntityPair pair = pair(flowId);
        passes.recordReconciled(dsl(), flowId, TASK, SideLabel.A,
                ReconciledDeletions.DEFAULT_SCOPE, NOON);
        pairs.recordObservedChange(dsl(), pair.id(), SideLabel.A, NOON.plus(Duration.ofHours(1)));

        assertThat(observedFor(flowId, pair)).isTrue();
    }

    @Test
    @DisplayName("DEL-7: a mark older than the last reconciliation is quenched by comparison")
    void aMarkOlderThanTheLastReconciliationIsSpent() {
        // Quenched by a comparison and never by a write: cleared when the change
        // was carried, the mark would mean "there is an unsettled observed
        // change", which almost restates the pair's own state.
        UUID flowId = newFlow();
        EntityPair pair = pair(flowId);
        pairs.recordObservedChange(dsl(), pair.id(), SideLabel.A, NOON.minus(Duration.ofHours(2)));
        passes.recordReconciled(dsl(), flowId, TASK, SideLabel.A,
                ReconciledDeletions.DEFAULT_SCOPE, NOON);

        assertThat(observedFor(flowId, pair)).isFalse();
    }

    @Test
    @DisplayName("DEL-7.5: a first pass has no predecessor, and the condition counts as satisfied")
    void aFirstPassRestsOnTheSnapshotComparisonAlone() {
        UUID flowId = newFlow();
        EntityPair pair = pair(flowId);
        pairs.recordObservedChange(dsl(), pair.id(), SideLabel.A, NOON);

        assertThat(observedFor(flowId, pair))
                .as("read as disputed, a flow's first pass would carry no deletion at all and"
                        + " every one of them would wait for an operator; the window is named in"
                        + " the deployment guide instead")
                .isFalse();
    }

    @Test
    @DisplayName("CD-22: the mark is read per side, and one side's activity is not the other's")
    void aMarkOnOneSideSaysNothingAboutTheOther() {
        UUID flowId = newFlow();
        EntityPair pair = pair(flowId);
        passes.recordReconciled(dsl(), flowId, TASK, SideLabel.A,
                ReconciledDeletions.DEFAULT_SCOPE, NOON);
        passes.recordReconciled(dsl(), flowId, TASK, SideLabel.B,
                ReconciledDeletions.DEFAULT_SCOPE, NOON);
        pairs.recordObservedChange(dsl(), pair.id(), SideLabel.B, NOON.plus(Duration.ofHours(1)));

        assertThat(observedFor(flowId, pair))
                .as("the question is about the side the deletion would be carried to")
                .isFalse();
        assertThat(deletions.observedChangedSinceLastReconciliation(
                dsl(), flowId, TASK, SideLabel.B, pair.id())).isTrue();
    }

    private boolean observedFor(UUID flowId, EntityPair pair) {
        return deletions.observedChangedSinceLastReconciliation(
                dsl(), flowId, TASK, SideLabel.A, pair.id());
    }

    private EntityPair pair(UUID flowId) {
        return pairs.createPending(dsl(),
                new EntityPairIdentity(flowId, TASK, "OWN-1", "EXT-1"), NOON);
    }

    private static DSLContext dsl() {
        return DSL.using(dataSource(), SQLDialect.POSTGRES);
    }

    private static UUID newFlow() {
        UUID flowId = UUID.randomUUID();
        new FlowRepository(dsl()).create(flowId);
        return flowId;
    }

    private static JsonNode read(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
