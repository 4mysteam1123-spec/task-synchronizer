package org.tasksyncronizer.connectors.sferatasks;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.CommentDraft;
import org.tasksyncronizer.core.connector.CommentPresence;
import org.tasksyncronizer.core.connector.CommentTextFormat;
import org.tasksyncronizer.core.connector.ExternalComment;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.Page;
import org.tasksyncronizer.core.connector.TargetMissingException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Comments in sferaTasks (CMT-6), against the shapes a running instance
 * answered with on 2026-09-16 ({@code recorded/comments/}).
 *
 * <p>The archived design of {@code sfera-tasks-real-api} (D-SF8) said this
 * system had no comment endpoint. It has no operation <em>named</em> for
 * comments; the generic attribute operations serve them in full, and the
 * module's README now says so.
 *
 * <p>What is pinned here is what does not follow from the shape of the API:
 * <b>adding is always appending</b> and a comment has <b>no identity by
 * content</b> (the same text twice is two comments), <b>the paged projection
 * carries no {@code comments} key at all</b> while a single read does, and
 * <b>{@code author} and {@code createDate} in a request are ignored</b>.
 */
class SferaTasksCommentTest extends SferaTasksTestBase {

    private static final Instant NOON = Instant.parse("2026-09-16T12:00:00Z");

    @Test
    @DisplayName("SFERA-21: comments are read through the attribute, as the instance serves them")
    void readsCommentsThroughTheAttribute() {
        stub.seed("PPTS-1", NOON, Map.of("name", "a task"));
        stub.withComment("PPTS-1", "первый", "ivanov");
        stub.withComment("PPTS-1", "второй", "petrov");

        List<ExternalComment> comments = connector(10).listComments("PPTS-1");

        assertThat(comments).extracting(ExternalComment::text).containsExactly("первый", "второй");
        assertThat(comments).extracting(ExternalComment::textFormat)
                .as("sferaTasks stores the text verbatim and says nothing about its markup")
                .containsOnly(CommentTextFormat.PLAIN);
        assertThat(comments).extracting(ExternalComment::authorLabel)
                .as("author is a login string here, not an object — unlike an attachment's createdBy")
                .containsExactly("ivanov", "petrov");
        assertThat(comments.get(0).id()).isNotBlank();
    }

    @Test
    @DisplayName("SFERA-21: a written comment comes back as the element the write produced")
    void writesOneCommentAndNamesIt() {
        stub.seed("PPTS-1", NOON, Map.of("name", "a task"));
        SferaTasksConnector connector = connector(10);

        ExternalComment written = connector.addComment(
                "PPTS-1", new CommentDraft("перенесённый текст", CommentTextFormat.PLAIN));

        assertThat(written.text()).isEqualTo("перенесённый текст");
        assertThat(written.id()).isNotBlank();
        assertThat(connector.listComments("PPTS-1")).extracting(ExternalComment::id)
                .containsExactly(written.id());
    }

    /**
     * Measured: {@code add-onto-two-appends-200.json}. Unlike attachments,
     * where one element onto an entity holding two <em>replaces</em> them, a
     * comment patch always appends — so the connector sends the one new
     * element and never the set.
     */
    @Test
    @DisplayName("SFERA-21.3: adding appends, whatever the record already holds")
    void addingAppendsRatherThanReplacing() {
        stub.seed("PPTS-1", NOON, Map.of("name", "a task"));
        stub.withComment("PPTS-1", "первый", "ivanov");
        stub.withComment("PPTS-1", "второй", "petrov");
        SferaTasksConnector connector = connector(10);

        connector.addComment("PPTS-1", new CommentDraft("третий", CommentTextFormat.PLAIN));

        assertThat(connector.listComments("PPTS-1")).extracting(ExternalComment::text)
                .containsExactly("первый", "второй", "третий");
    }

    /**
     * Measured: {@code add-same-text-again-200.json}. This is why identity is a
     * row of the carrier and never a hash of the text (CMT-2).
     */
    @Test
    @DisplayName("CMT-1.2: the same text written twice is two comments")
    void theSameTextTwiceIsTwoComments() {
        stub.seed("PPTS-1", NOON, Map.of("name", "a task"));
        SferaTasksConnector connector = connector(10);

        ExternalComment first = connector.addComment(
                "PPTS-1", new CommentDraft("+1", CommentTextFormat.PLAIN));
        ExternalComment second = connector.addComment(
                "PPTS-1", new CommentDraft("+1", CommentTextFormat.PLAIN));

        assertThat(second.id()).isNotEqualTo(first.id());
        assertThat(connector.listComments("PPTS-1")).hasSize(2);
    }

    @Test
    @DisplayName("SFERA-21.1: the paged projection carries no comments, so presence is not answered from it")
    void theListingProjectionSaysNothingAboutComments() {
        stub.seed("PPTS-1", NOON, Map.of("name", "a task"));
        stub.withComment("PPTS-1", "первый", "ivanov");
        SferaTasksConnector connector = connector(10);

        Page<ExternalEntity> page = connector.listChanged(WHOLE_SELECTION, Instant.EPOCH, Optional.empty());
        ExternalEntity listed = page.items().get(0);

        assertThat(listed.nativePayload().has("comments"))
                .as("measured: the listing carries `attachments` and no `comments` key at all")
                .isFalse();
        assertThat(connector.commentPresence(listed))
                .as("NONE here would take every record of this side out of the comment job for good")
                .isEqualTo(CommentPresence.UNKNOWN);
    }

    @Test
    @DisplayName("SFERA-21.2: a single read does carry them, and answers presence without a second call")
    void aSingleReadAnswersPresence() {
        stub.seed("PPTS-1", NOON, Map.of("name", "a task"));
        stub.seed("PPTS-2", NOON, Map.of("name", "another task"));
        stub.withComment("PPTS-1", "первый", "ivanov");
        SferaTasksConnector connector = connector(10);

        assertThat(connector.commentPresence(connector.get("PPTS-1").orElseThrow()))
                .isEqualTo(CommentPresence.PRESENT);
        assertThat(connector.commentPresence(connector.get("PPTS-2").orElseThrow()))
                .isEqualTo(CommentPresence.NONE);
    }

    @Test
    @DisplayName("SFERA-21.5: a record this system does not hold is a named refusal, not an empty list")
    void readingCommentsOfAnAbsentRecordIsNamed() {
        SferaTasksConnector connector = connector(10);

        assertThatThrownBy(() -> connector.listComments("PPTS-404"))
                .as("an empty list would read at the core as «this record has no comments»")
                .isInstanceOf(TargetMissingException.class)
                // The read's path ends in `/attributes/comments`, so a signal
                // named after the path's last segment names a record called
                // «comments» — which no reader of CONN-23 could reconcile.
                .extracting(refusal -> ((TargetMissingException) refusal).id())
                .as("the signal names the record the call was about, not the attribute it read")
                .isEqualTo("PPTS-404");
        assertThatThrownBy(() -> connector.addComment(
                "PPTS-404", new CommentDraft("text", CommentTextFormat.PLAIN)))
                .isInstanceOf(TargetMissingException.class)
                .extracting(refusal -> ((TargetMissingException) refusal).id())
                .isEqualTo("PPTS-404");
    }

    /**
     * Measured: an empty {@code comments} list clears nothing and still moves
     * {@code updateDate} ({@code add-empty-list-clears-nothing-200.json}). A
     * connector that sent one would make the record look edited to every poll
     * of every flow reading this side.
     */
    @Test
    @DisplayName("SFERA-21.4: the write carries exactly one element, never an empty list")
    void theWriteCarriesOneElement() {
        stub.seed("PPTS-1", NOON, Map.of("name", "a task"));

        connector(10).addComment("PPTS-1", new CommentDraft("текст", CommentTextFormat.PLAIN));

        JsonNode sent = wireMock.getAllServeEvents().stream()
                .map(event -> event.getRequest())
                .filter(request -> "PATCH".equals(request.getMethod().getName()))
                .map(request -> body(request.getBodyAsString()))
                .findFirst()
                .orElseThrow();
        assertThat(sent.path("comments")).hasSize(1);
        assertThat(sent.path("comments").get(0).path("text").asText()).isEqualTo("текст");
        assertThat(sent.path("comments").get(0).has("author"))
                .as("author and createDate are ignored by the instance, so sending them would be a"
                        + " connector claiming an authorship the system discards (CMT-5)")
                .isFalse();
    }

    private static JsonNode body(String raw) {
        try {
            return MAPPER.readTree(raw);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }
}
