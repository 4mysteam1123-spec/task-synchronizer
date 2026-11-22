package org.tasksyncronizer.connectors.mstfs;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.AttachmentContent;
import org.tasksyncronizer.core.connector.AttachmentRef;
import org.tasksyncronizer.core.connector.AttachmentUpload;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Attachments, which are implemented because TFS serves them — raising would
 * claim the external system cannot carry an attachment, which is a different
 * statement and an untrue one (F9, §12, D-T11, TFS-14).
 *
 * <p><b>Two methods, not four</b> (CONN-24). Listing left the surface because
 * the core reads an attachment reference out of the work item's relations
 * through the flow's own mapping (LINK-27), and removal left because nothing
 * calls it: the transfer takes nothing out of the collection (LINK-19). The
 * tests that covered those two went with them rather than being kept green
 * against private helpers — knowledge of the shape stays in {@code recorded/}
 * and in the README, which is where a change that brings removal back will
 * look.
 */
class MsTfsAttachmentTest extends MsTfsTestBase {

    private static final Instant NOON = Instant.parse("2026-08-20T12:00:00Z");

    @Test
    @DisplayName("CONN-24.1: content is addressed by the attachment's own id, with no work item")
    void downloadsByTheAttachmentIdAlone() throws Exception {
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "a bug"));
        tfs.putAttachmentContent("a-1", "the bytes".getBytes(StandardCharsets.UTF_8));
        tfs.attach(id, "a-1", "evidence.log", 9);

        try (AttachmentContent content = connector(10).downloadAttachment("a-1")) {
            assertThat(new String(content.stream().readAllBytes(), StandardCharsets.UTF_8))
                    .isEqualTo("the bytes");
        }
    }

    @Test
    @DisplayName("TFS-14: upload is two steps — the bytes, then the relation that attaches them")
    void uploadsInTwoSteps() throws Exception {
        int id = tfs.seed(PROJECT, "Bug", NOON, Map.of("System.Title", "a bug"));
        var connector = connector(10);

        AttachmentRef uploaded = connector.uploadAttachment(String.valueOf(id), new AttachmentUpload(
                "report.txt", "text/plain", 5,
                () -> new ByteArrayInputStream("hello".getBytes(StandardCharsets.UTF_8))));

        assertThat(uploaded.fileName()).isEqualTo("report.txt");
        try (AttachmentContent content = connector.downloadAttachment(uploaded.id())) {
            assertThat(new String(content.stream().readAllBytes(), StandardCharsets.UTF_8))
                    .as("the id an upload returns is what addresses the download (CONN-24.1)")
                    .isEqualTo("hello");
        }
    }
}
