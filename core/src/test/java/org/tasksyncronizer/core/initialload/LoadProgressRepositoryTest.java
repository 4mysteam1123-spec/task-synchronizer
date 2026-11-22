package org.tasksyncronizer.core.initialload;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.PageCursor;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task 2.1: the cursor D36 makes initial load resumable through.
 *
 * <p>The cursor is the connector's own opaque token (D119), stored and handed
 * back unread — which is why these tests never construct one that means
 * anything, only check that what went in comes back.
 */
class LoadProgressRepositoryTest extends AbstractInitialLoadPostgresTest {

    private static final String TASK = "task";
    private static final String DEFAULT_SCOPE = "default";
    /** What a side with no declared scope is paged under. */
    private static final ScopeDescriptor WHOLE_SIDE = ScopeDescriptor.everything();

    private final LoadProgressRepository progress = new LoadProgressRepository();

    @Test
    void aSelectionThatHasNeverLoadedHasNoProgress() {
        UUID flowId = newFlow();

        assertThat(progress.find(dsl(), flowId, TASK, SideLabel.B, DEFAULT_SCOPE)).isEmpty();
    }

    @Test
    void aCommittedCursorReadsBack() {
        UUID flowId = newFlow();

        progress.commit(dsl(), flowId, TASK, SideLabel.B, DEFAULT_SCOPE, WHOLE_SIDE,
                Optional.of(new PageCursor("page-2")));

        assertThat(progress.find(dsl(), flowId, TASK, SideLabel.B, DEFAULT_SCOPE))
                .hasValueSatisfying(recorded ->
                        assertThat(recorded.cursor()).contains(new PageCursor("page-2")));
    }

    @Test
    void committingAgainAdvancesTheSameRowRatherThanAddingOne() {
        UUID flowId = newFlow();

        progress.commit(dsl(), flowId, TASK, SideLabel.B, DEFAULT_SCOPE, WHOLE_SIDE,
                Optional.of(new PageCursor("page-2")));
        progress.commit(dsl(), flowId, TASK, SideLabel.B, DEFAULT_SCOPE, WHOLE_SIDE,
                Optional.of(new PageCursor("page-3")));

        assertThat(progress.find(dsl(), flowId, TASK, SideLabel.B, DEFAULT_SCOPE))
                .hasValueSatisfying(recorded ->
                        assertThat(recorded.cursor()).contains(new PageCursor("page-3")));
    }

    @Test
    void aLoadWithNoNextCursorIsRecordedAsStartedRatherThanAsAbsent() {
        UUID flowId = newFlow();

        progress.commit(dsl(), flowId, TASK, SideLabel.B, DEFAULT_SCOPE, WHOLE_SIDE, Optional.empty());

        assertThat(progress.find(dsl(), flowId, TASK, SideLabel.B, DEFAULT_SCOPE))
                .as("a load that drained its last page has progress; it does not read as never started")
                .hasValueSatisfying(recorded -> assertThat(recorded.cursor()).isEmpty());
    }

    @Test
    void scopesOfOneSelectionAdvanceIndependently() {
        UUID flowId = newFlow();

        progress.commit(dsl(), flowId, TASK, SideLabel.B, "project-x", WHOLE_SIDE,
                Optional.of(new PageCursor("x-2")));
        progress.commit(dsl(), flowId, TASK, SideLabel.B, "project-y", WHOLE_SIDE,
                Optional.of(new PageCursor("y-7")));

        assertThat(progress.find(dsl(), flowId, TASK, SideLabel.B, "project-x"))
                .hasValueSatisfying(recorded -> assertThat(recorded.cursor()).contains(new PageCursor("x-2")));
        assertThat(progress.find(dsl(), flowId, TASK, SideLabel.B, "project-y"))
                .hasValueSatisfying(recorded -> assertThat(recorded.cursor()).contains(new PageCursor("y-7")));
    }

    @Test
    void theTwoSidesOfOneSelectionAdvanceIndependently() {
        UUID flowId = newFlow();

        // A flow backfills from its source side and enumerates the counterpart
        // side into the match index; two passes over two systems, each with its
        // own paging.
        progress.commit(dsl(), flowId, TASK, SideLabel.B, DEFAULT_SCOPE, WHOLE_SIDE,
                Optional.of(new PageCursor("b-4")));

        assertThat(progress.find(dsl(), flowId, TASK, SideLabel.A, DEFAULT_SCOPE))
                .as("one side's progress is not the other's, or the counterpart pass would resume "
                        + "at the source's cursor")
                .isEmpty();
        assertThat(progress.find(dsl(), flowId, TASK, SideLabel.B, DEFAULT_SCOPE))
                .hasValueSatisfying(recorded -> assertThat(recorded.cursor()).contains(new PageCursor("b-4")));
    }

    @Test
    void aCommittedCursorRecordsTheScopeItWasPagedUnder() {
        UUID flowId = newFlow();
        ScopeDescriptor scope = ScopeDescriptor.of(
                new ObjectMapper().createObjectNode().put("project", "OPS"));

        progress.commit(dsl(), flowId, TASK, SideLabel.B, DEFAULT_SCOPE, scope,
                Optional.of(new PageCursor("page-2")));

        assertThat(progress.find(dsl(), flowId, TASK, SideLabel.B, DEFAULT_SCOPE))
                .as("a cursor is only meaningful against the listing that produced it, so the row "
                        + "has to say which scope that was")
                .hasValueSatisfying(recorded ->
                        assertThat(recorded.scopeDescriptor()).isEqualTo(scope.fingerprint()));
    }

    @Test
    void aForgottenPassReadsAsOneThatNeverStartedRatherThanOneThatDrained() {
        UUID flowId = newFlow();
        progress.commit(dsl(), flowId, TASK, SideLabel.B, DEFAULT_SCOPE, WHOLE_SIDE,
                Optional.of(new PageCursor("page-2")));

        progress.forget(dsl(), flowId, TASK, SideLabel.B, DEFAULT_SCOPE);

        assertThat(progress.find(dsl(), flowId, TASK, SideLabel.B, DEFAULT_SCOPE)).isEmpty();
        assertThat(progress.drained(dsl(), flowId, TASK, SideLabel.B, DEFAULT_SCOPE))
                .as("a row reset to \"no cursor\" instead of deleted reads as a pass that has read "
                        + "its last page, which is the opposite of what forgetting one means")
                .isFalse();
    }

    @Test
    void aPassDrainedUnderAnotherScopeIsNotDrainedUnderTheDeclaredOne() throws Exception {
        UUID flowId = newFlow();
        ScopeDescriptor before = ScopeDescriptor.of(new ObjectMapper().readTree("{\"project\": \"KL\"}"));
        ScopeDescriptor after = ScopeDescriptor.of(new ObjectMapper().readTree("{\"project\": \"OPS\"}"));
        progress.commit(dsl(), flowId, TASK, SideLabel.B, DEFAULT_SCOPE, before, Optional.empty());

        assertThat(progress.drainedUnder(dsl(), flowId, TASK, SideLabel.B, DEFAULT_SCOPE, before))
                .isTrue();
        assertThat(progress.drainedUnder(dsl(), flowId, TASK, SideLabel.B, DEFAULT_SCOPE, after))
                .as("an empty cursor says the old listing was read through, not the new one")
                .isFalse();
    }

    @Test
    void forgettingOnePassLeavesTheOtherSidesAlone() {
        UUID flowId = newFlow();
        progress.commit(dsl(), flowId, TASK, SideLabel.A, DEFAULT_SCOPE, WHOLE_SIDE,
                Optional.of(new PageCursor("a-3")));
        progress.commit(dsl(), flowId, TASK, SideLabel.B, DEFAULT_SCOPE, WHOLE_SIDE,
                Optional.of(new PageCursor("b-4")));

        progress.forget(dsl(), flowId, TASK, SideLabel.A, DEFAULT_SCOPE);

        assertThat(progress.find(dsl(), flowId, TASK, SideLabel.A, DEFAULT_SCOPE)).isEmpty();
        assertThat(progress.find(dsl(), flowId, TASK, SideLabel.B, DEFAULT_SCOPE))
                .as("each side declares its own selection, so an edit to one is not an edit to both")
                .hasValueSatisfying(recorded -> assertThat(recorded.cursor()).contains(new PageCursor("b-4")));
    }

    @Test
    void twoFlowsDoNotShareProgressForTheSameSelection() {
        UUID one = newFlow();
        UUID other = newFlow();

        progress.commit(dsl(), one, TASK, SideLabel.B, DEFAULT_SCOPE, WHOLE_SIDE,
                Optional.of(new PageCursor("page-2")));

        assertThat(progress.find(dsl(), other, TASK, SideLabel.B, DEFAULT_SCOPE)).isEmpty();
    }
}
