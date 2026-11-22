package org.tasksyncronizer.connectors.mstfs;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.CommentDraft;
import org.tasksyncronizer.core.connector.CommentPresence;
import org.tasksyncronizer.core.connector.CommentTextFormat;
import org.tasksyncronizer.core.connector.ExternalComment;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.TargetMissingException;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Comments in TFS (CMT-6), against the shapes the measured collection answered
 * with on 2026-09-16 ({@code recorded/comments/}).
 *
 * <p>Four measured facts shape this and none of them follows from the
 * documentation: the resource exists <b>only as a preview</b>, so it cannot
 * share {@link MsTfsWire#API_VERSION} and is pinned on its own; <b>the team
 * project is required in the path</b>, which the D8 surface does not hand this
 * connector; the listing is <b>newest first</b> unless asked otherwise and is
 * paged by a {@code continuationToken}; and a comment's {@code text} is
 * <b>HTML</b> — text written into it unescaped loses everything from the first
 * {@code <}, silently, with {@code 200}.
 */
class MsTfsCommentTest extends MsTfsTestBase {

    private static final Instant NOON = Instant.parse("2026-09-16T12:00:00Z");

    @Test
    @DisplayName("TFS-23.1: presence is read off System.CommentCount, with no call at all")
    void presenceIsFreeOnAWorkItemThatWasRead() {
        int withComments = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "a bug"));
        int without = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "another bug"));
        tfs.withComment(withComments, "<div>первый</div>", "User 349");
        MsTfsConnector connector = connector(10);

        ExternalEntity commented = connector.get(String.valueOf(withComments)).orElseThrow();
        ExternalEntity quiet = connector.get(String.valueOf(without)).orElseThrow();

        assertThat(connector.commentPresence(commented)).isEqualTo(CommentPresence.PRESENT);
        assertThat(connector.commentPresence(quiet))
                .as("a counter of zero is a positive statement, and the one that saves a call")
                .isEqualTo(CommentPresence.NONE);
    }

    /**
     * The other shape, and the one the recordings do <b>not</b> cover: a work
     * item read without the counter — a projection that named its fields, or a
     * collection that omits it where there are none.
     *
     * <p>{@code NONE} inferred from an absent field would take that record out
     * of the comment job for good, on a guess about a field nobody measured
     * (TFS-23.2).
     */
    @Test
    @DisplayName("TFS-23.2: a payload that does not carry the counter says nothing, not «none»")
    void anAbsentCounterIsNotAnAbsenceOfComments() {
        ExternalEntity withoutTheCounter = new ExternalEntity(
                "1696", NOON, false, MAPPER.createObjectNode().put("System.Title", "a bug"));

        assertThat(connector(10).commentPresence(withoutTheCounter))
                .isEqualTo(CommentPresence.UNKNOWN);
    }

    /**
     * A counter that stayed the same says nothing: it counts <em>live</em>
     * comments, and TFS' goes down on a deletion (measured). One added while
     * another is removed leaves it where it was (CMT-7).
     */
    @Test
    @DisplayName("CMT-7.3: the count is a presence answer and never a change answer")
    void theCountGoesDownOnADeletion() {
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "a bug"));
        tfs.withComment(id, "<div>первый</div>", "User 349");
        tfs.withComment(id, "<div>второй</div>", "User 349");
        MsTfsConnector connector = connector(10);

        tfs.removeComment(id, tfs.commentIds(id).get(0));

        assertThat(connector.get(String.valueOf(id)).orElseThrow()
                .nativePayload().path("System.CommentCount").asInt())
                .isEqualTo(1);
    }

    @Test
    @DisplayName("TFS-23.3: comments come back oldest first, with the identity TFS addresses them by")
    void readsCommentsOldestFirst() {
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "a bug"));
        tfs.withComment(id, "<div>первый</div>", "User 349");
        tfs.withComment(id, "<div>второй</div>", "User 994");

        List<ExternalComment> comments = connector(10).listComments(String.valueOf(id));

        assertThat(comments).extracting(ExternalComment::text)
                .as("the resource answers newest first by default; the connector asks for order=asc,"
                        + " because the transfer writes originals in createdAt order (CMT-8)")
                .containsExactly("<div>первый</div>", "<div>второй</div>");
        assertThat(comments).extracting(ExternalComment::textFormat)
                .containsOnly(CommentTextFormat.HTML);
        assertThat(comments).extracting(ExternalComment::authorLabel)
                .as("createdBy is an identity object; its displayName is what a person reads")
                .containsExactly("User 349", "User 994");
        assertThat(comments.get(0).id()).isNotBlank();
        assertThat(comments.get(0).createdAt()).isNotNull();
    }

    /**
     * The listing is paged by a {@code continuationToken} that is the next
     * element's {@code createdDate}, and the last page carries none. The core
     * has no cursor to hold between ticks here — the unit of work is a
     * pair-side within one tick — so the connector walks to the end.
     */
    @Test
    @DisplayName("TFS-23.3: the connector walks the continuation token to the end")
    void walksEveryPage() {
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "a bug"));
        for (int i = 1; i <= 7; i++) {
            tfs.withComment(id, "<div>" + i + "</div>", "User 349");
        }
        tfs.pageCommentsBy(2);

        assertThat(connector(10).listComments(String.valueOf(id)))
                .as("a walk that stopped at the first page would leave a record's older comments"
                        + " never carried, and nothing would report it")
                .hasSize(7);
    }

    @Test
    @DisplayName("TFS-23.4: the comment resource is pinned on its own preview version")
    void pinsItsOwnApiVersion() {
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "a bug"));
        tfs.withComment(id, "<div>первый</div>", "User 349");

        connector(10).listComments(String.valueOf(id));

        assertThat(commentRequests())
                .as("api-version=5.0 is refused outright by this resource (measured), so sharing"
                        + " MsTfsWire.API_VERSION would mean no comment ever travelled")
                .allSatisfy(url -> assertThat(url).contains("api-version=6.0-preview.3"));
        assertThat(commentRequests())
                .as("the team project is required in the path; without it the resource answers 404")
                .allSatisfy(url -> assertThat(url).contains("/" + PROJECT + "/_apis/wit/workItems/"));
    }

    @Test
    @DisplayName("TFS-23: a written comment comes back as the element the write produced")
    void writesOneComment() {
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "a bug"));
        MsTfsConnector connector = connector(10);

        ExternalComment written = connector.addComment(
                String.valueOf(id), new CommentDraft("<div>перенесённый</div>", CommentTextFormat.HTML));

        assertThat(written.text()).isEqualTo("<div>перенесённый</div>");
        assertThat(connector.listComments(String.valueOf(id)))
                .extracting(ExternalComment::id).containsExactly(written.id());
    }

    @Test
    @DisplayName("CMT-1.2: the same text written twice is two comments")
    void theSameTextTwiceIsTwoComments() {
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "a bug"));
        MsTfsConnector connector = connector(10);

        ExternalComment first = connector.addComment(
                String.valueOf(id), new CommentDraft("<div>+1</div>", CommentTextFormat.HTML));
        ExternalComment second = connector.addComment(
                String.valueOf(id), new CommentDraft("<div>+1</div>", CommentTextFormat.HTML));

        assertThat(second.id()).isNotEqualTo(first.id());
        assertThat(connector.listComments(String.valueOf(id))).hasSize(2);
    }

    @Test
    @DisplayName("CONN-23.5: a work item this collection does not hold is a named refusal")
    void anAbsentWorkItemIsNamed() {
        MsTfsConnector connector = connector(10);

        assertThatThrownBy(() -> connector.listComments("999999"))
                .as("an empty list would read at the core as «this record has no comments»")
                .isInstanceOf(TargetMissingException.class);
        assertThatThrownBy(() -> connector.addComment(
                "999999", new CommentDraft("<div>text</div>", CommentTextFormat.HTML)))
                .isInstanceOf(TargetMissingException.class);
    }

    private List<String> commentRequests() {
        return wireMock.getAllServeEvents().stream()
                .map(event -> event.getRequest().getUrl())
                .filter(url -> url.contains("/comments"))
                .toList();
    }
}
