package org.tasksyncronizer.core.comments;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.CommentTextFormat;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.InMemoryConnector;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What the poll tick's mark says, and the one answer that writes nothing
 * (CMT-7).
 *
 * <p>{@code NONE} is the only answer that takes a pair-side out of the job's
 * reach, which is why it is the one a connector may not reach for when its own
 * payload does not say — and why this checks {@code UNKNOWN} separately rather
 * than treating the two as «not present».
 */
class CommentIntakeTest extends AbstractCommentPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Instant NOON = Instant.parse("2026-09-16T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOON, ZoneOffset.UTC);

    private final CommentScanRepository scans = new CommentScanRepository();
    private final CommentIntake intake = new StoredCommentIntake(scans, CLOCK);
    private final InMemoryConnector connector = InMemoryConnector.builder()
            .commentTextFormat(CommentTextFormat.PLAIN).build();

    @Test
    @DisplayName("CMT-7.1: a record that has comments marks its pair-side")
    void aRecordWithCommentsIsMarked() {
        UUID flow = newFlow();
        UUID pair = pairedRecord(flow, "PPTS-1", "4242");
        scans.scanned(dsl(), flow, pair, SideLabel.A, NOON.minusSeconds(600));
        scans.scanned(dsl(), flow, pair, SideLabel.B, NOON.minusSeconds(600));

        intake.delivered(dsl(), flow, carrying(), "task", SideLabel.A, connector, withCount(1));

        assertThat(scans.due(dsl(), flow, CommentScanSelectionTest.filter(Set.of()), 10, null))
                .extracting(CommentWork::side).containsExactly(SideLabel.A);
    }

    @Test
    @DisplayName("CMT-7: a positive «none» is the one answer that saves the look")
    void aCounterOfZeroMarksNothing() {
        UUID flow = newFlow();
        UUID pair = pairedRecord(flow, "PPTS-1", "4242");
        scans.scanned(dsl(), flow, pair, SideLabel.A, NOON.minusSeconds(600));
        scans.scanned(dsl(), flow, pair, SideLabel.B, NOON.minusSeconds(600));

        intake.delivered(dsl(), flow, carrying(), "task", SideLabel.A, connector, withCount(0));

        assertThat(scans.due(dsl(), flow, CommentScanSelectionTest.filter(Set.of()), 10, null)).isEmpty();
    }

    @Test
    @DisplayName("CMT-7: an answer that does not say costs a look rather than a silence")
    void anUnknownAnswerMarks() {
        UUID flow = newFlow();
        UUID pair = pairedRecord(flow, "PPTS-1", "4242");
        scans.scanned(dsl(), flow, pair, SideLabel.A, NOON.minusSeconds(600));
        scans.scanned(dsl(), flow, pair, SideLabel.B, NOON.minusSeconds(600));

        intake.delivered(dsl(), flow, carrying(), "task", SideLabel.A, connector, withoutACount());

        assertThat(scans.due(dsl(), flow, CommentScanSelectionTest.filter(Set.of()), 10, null))
                .as("sferaTasks' paged projection carries no comments key at all, and a connector"
                        + " answering NONE there would take every record of that side out of the job")
                .extracting(CommentWork::side).containsExactly(SideLabel.A);
    }

    @Test
    @DisplayName("CMT-4.1: a flow that declares no transfer is marked for nothing")
    void aFlowThatCarriesNoCommentsPaysNoRow() {
        UUID flow = newFlow();
        UUID pair = pairedRecord(flow, "PPTS-1", "4242");
        scans.scanned(dsl(), flow, pair, SideLabel.A, NOON.minusSeconds(600));
        scans.scanned(dsl(), flow, pair, SideLabel.B, NOON.minusSeconds(600));

        intake.delivered(dsl(), flow, MAPPER.createObjectNode(), "task", SideLabel.A, connector, withCount(3));

        assertThat(scans.due(dsl(), flow, CommentScanSelectionTest.filter(Set.of()), 10, null)).isEmpty();
    }

    private static JsonNode carrying() {
        return MAPPER.createObjectNode().set("comments", MAPPER.createObjectNode()
                .put("transferComments", true)
                .put("attribution", "none"));
    }

    private static ExternalEntity withCount(int comments) {
        return new ExternalEntity("PPTS-1", NOON, false,
                MAPPER.createObjectNode().put(InMemoryConnector.COMMENT_COUNT_FIELD, comments));
    }

    private static ExternalEntity withoutACount() {
        return new ExternalEntity("PPTS-1", NOON, false,
                MAPPER.createObjectNode().put("name", "a task"));
    }
    /**
     * «There is no such record» is lifted by the record being delivered — and
     * a record with no comments is delivered too.
     *
     * <p>Lifted only by a mark, the signal outlived every record whose answer
     * was a positive {@code NONE}: a work item with {@code CommentCount} zero
     * writes no mark, so one 404 kept its pair out of the transfer until
     * somebody commented on that work item directly.
     */
    @Test
    @DisplayName("CMT-8.7: a delivered record with no comments still ends «there is no such record»")
    void aDeliveryWithNoCommentsEndsTheAbsence() {
        UUID flow = newFlow();
        UUID pair = pairedRecord(flow, "PPTS-1", "4242");
        scans.scanned(dsl(), flow, pair, SideLabel.A, NOON.minusSeconds(600));
        scans.scanned(dsl(), flow, pair, SideLabel.B, NOON.minusSeconds(600));
        new CommentRefRepository().record(dsl(), flow, pair, SideLabel.B, "CMT-1", NOON.minusSeconds(600));
        scans.targetMissing(dsl(), flow, pair, SideLabel.A, NOON.minusSeconds(300));
        assertThat(scans.due(dsl(), flow, CommentScanSelectionTest.filter(Set.of()), 10, null))
                .as("B's original has nowhere to go while A is taken to be absent")
                .isEmpty();

        intake.delivered(dsl(), flow, carrying(), "task", SideLabel.A, connector, withCount(0));

        assertThat(scans.due(dsl(), flow, CommentScanSelectionTest.filter(Set.of()), 10, null))
                .as("the poll delivered A's record, so it is there — and B's original is owed to it")
                .extracting(CommentWork::side).containsExactly(SideLabel.B);
    }

    @Test
    @DisplayName("CMT-8: a record is marked by its address, whatever state its pair is in")
    void aPairAnOperatorHoldsIsMarkedAllTheSame() {
        UUID flow = newFlow();
        UUID pair = pairedRecord(flow, "PPTS-1", "4242");
        new org.tasksyncronizer.core.pair.EntityPairRepository().updateState(dsl(), pair,
                org.tasksyncronizer.core.pair.PairState.PENDING,
                org.tasksyncronizer.core.pair.PairState.NEEDS_ATTENTION, null, null, NOON);
        scans.scanned(dsl(), flow, pair, SideLabel.A, NOON.minusSeconds(600));
        scans.scanned(dsl(), flow, pair, SideLabel.B, NOON.minusSeconds(600));

        intake.delivered(dsl(), flow, carrying(), "task", SideLabel.A, connector, withCount(1));

        assertThat(scans.due(dsl(), flow, CommentScanSelectionTest.filter(Set.of()), 10, null))
                .as("which pairs get comments is the job's question (CMT-8), and a pair a divergence"
                        + " holds today is owed the comments written on it the moment it is settled")
                .extracting(CommentWork::side).containsExactly(SideLabel.A);
    }
}
