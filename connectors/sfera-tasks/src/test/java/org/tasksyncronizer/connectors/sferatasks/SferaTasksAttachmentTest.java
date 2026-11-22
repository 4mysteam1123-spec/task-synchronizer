package org.tasksyncronizer.connectors.sferatasks;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.AttachmentContent;
import org.tasksyncronizer.core.connector.AttachmentRef;
import org.tasksyncronizer.core.connector.AttachmentUpload;
import org.tasksyncronizer.core.connector.ExternalApiGuard;
import org.tasksyncronizer.core.connector.ExternalApiGuardSettings;
import org.tasksyncronizer.core.connector.TargetMissingException;

import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Attachments in sferaTasks, which the connector carries — and which this
 * module said for three weeks that it could not (SFERA-20).
 *
 * <p>The way the earlier claim arose matters more than the claim: the published
 * document groups these operations under the tag {@code attachments-controller}
 * while the tag {@code Attachments} holds one operation, {@code
 * file-max-count}. A search that found the second concluded there was no
 * channel. Both instances report {@code version: 0.1.0}, so this was never a
 * difference between versions.
 *
 * <p>The measured properties pinned here are the ones that do not follow from
 * the shape of the API ({@code recorded/attachments/}): a <b>fresh {@code
 * storageId} on every upload</b> (so identity can only be the content hash,
 * D17), an <b>attach that has to carry the upload's metadata</b> and <b>is not
 * reliably appended</b> — one element onto an entity holding two replaces them
 * — and a <b>{@code storageId} the system does not hold is accepted by the
 * attach with 200</b>, the breakage showing up only on the download.
 */
class SferaTasksAttachmentTest extends SferaTasksTestBase {

    private static final Instant NOON = Instant.parse("2026-09-15T12:00:00Z");

    @Test
    @DisplayName("SFERA-20.1: the bytes go up and come back, and the entity names them once")
    void carriesBytesThereAndBack() throws Exception {
        stub.seed("PPTS-1", NOON, Map.of("name", "a task"));
        SferaTasksConnector connector = connector(10);

        AttachmentRef uploaded = connector.uploadAttachment("PPTS-1", new AttachmentUpload(
                "report.txt", "text/plain", 5,
                () -> new ByteArrayInputStream("hello".getBytes(StandardCharsets.UTF_8))));

        try (AttachmentContent content = connector.downloadAttachment(uploaded.id())) {
            assertThat(new String(content.stream().readAllBytes(), StandardCharsets.UTF_8))
                    .isEqualTo("hello");
        }
        JsonNode attachments = stub.entity("PPTS-1").orElseThrow().path("attachments");
        assertThat(attachments).hasSize(1);
        assertThat(attachments.get(0).path("storageId").asText()).isEqualTo(uploaded.id());
    }

    @Test
    @DisplayName("SFERA-20.2: a size reported in kilobytes is not passed off as bytes")
    void reportsAnUnknownSizeRatherThanARoundedOne() {
        stub.seed("PPTS-1", NOON, Map.of("name", "a task"));

        AttachmentRef uploaded = connector(10).uploadAttachment("PPTS-1", new AttachmentUpload(
                "tiny.txt", "text/plain", 25,
                () -> new ByteArrayInputStream("a twenty five byte payload".getBytes(StandardCharsets.UTF_8))));

        assertThat(uploaded.sizeBytes())
                .as("sferaTasks reports metadata size in kilobytes — 0 for a 25-byte file — so a"
                        + " converted number would be a measurement the system never made (CONN-24.2)")
                .isEqualTo(-1);
    }

    @Test
    @DisplayName("SFERA-20.3: the same bytes uploaded twice get two identifiers")
    void issuesAFreshIdentifierPerUpload() {
        stub.seed("PPTS-1", NOON, Map.of("name", "a task"));
        SferaTasksConnector connector = connector(10);

        AttachmentRef first = connector.uploadAttachment("PPTS-1", upload("same.txt", "same bytes"));
        AttachmentRef second = connector.uploadAttachment("PPTS-1", upload("same.txt", "same bytes"));

        assertThat(first.id())
                .as("deduplication by external identifier is impossible here, which is what D17 rests on")
                .isNotEqualTo(second.id());
        assertThat(stub.entity("PPTS-1").orElseThrow().path("attachments"))
                .as("the second attach carries the first attachment too, so both remain")
                .hasSize(2);
    }

    @Test
    @DisplayName("SFERA-20.5: an upload onto an entity already holding attachments keeps every one of them")
    void keepsTheAttachmentsTheEntityAlreadyHolds() {
        stub.seed("PPTS-1", NOON, Map.of("name", "a task"));
        SferaTasksConnector connector = connector(10);

        AttachmentRef first = connector.uploadAttachment("PPTS-1", upload("one.txt", "one"));
        AttachmentRef second = connector.uploadAttachment("PPTS-1", upload("two.txt", "two"));
        AttachmentRef third = connector.uploadAttachment("PPTS-1", upload("three.txt", "three"));

        List<String> held = new ArrayList<>();
        stub.entity("PPTS-1").orElseThrow().path("attachments")
                .forEach(element -> held.add(element.path("storageId").asText()));
        assertThat(held)
                .as("one element sent onto an entity holding two replaces them"
                        + " (recorded/attachments/attach-single-onto-two-replaces-200.json), so the attach"
                        + " sends the set the entity holds plus the new one — the one form recorded to"
                        + " leave exactly what was sent")
                .containsExactly(first.id(), second.id(), third.id());
    }

    @Test
    @DisplayName("SFERA-20.5: the attach carries the upload's metadata, read the entity's set right before it")
    void attachesTheWholeSetWithTheUploadsMetadata() {
        stub.seed("PPTS-1", NOON, Map.of("name", "a task"));

        connector(10).uploadAttachment("PPTS-1", upload("one.txt", "one"));

        List<String> issued = requestsIssued().stream()
                .map(request -> request.getMethod().getName() + " " + request.getUrl())
                .toList();
        assertThat(issued)
                .as("upload first, then read, then attach: the read sits as close to the write as it"
                        + " can, and an upload of minutes is not inside the window a concurrent edit"
                        + " of the entity's attachments can fall into")
                .containsExactly(
                        "POST /api/v1/attachments/upload",
                        "GET /api/v1/entities/PPTS-1",
                        "PATCH /api/v1/entities/PPTS-1");
        assertThat(requestsIssued())
                .filteredOn(request -> request.getMethod().getName().equals("PATCH"))
                .singleElement()
                .satisfies(request -> {
                    JsonNode element = MAPPER.readTree(request.getBodyAsString()).path("attachments").path(0);
                    assertThat(List.of("name", "fileType", "size", "storageId"))
                            .as("a storageId alone is refused: name and size are NOT NULL"
                                    + " (recorded/attachments/attach-storage-id-only-400.json)")
                            .allSatisfy(key -> assertThat(element.has(key)).as(key).isTrue());
                });
    }

    @Test
    @DisplayName("CONN-23: an upload onto an entity sferaTasks no longer holds names the missing target")
    void refusesAnUploadOntoAMissingEntity() {
        assertThatThrownBy(() -> connector(10).uploadAttachment("PPTS-404", upload("one.txt", "one")))
                .isInstanceOf(TargetMissingException.class);
    }

    @Test
    @DisplayName("SFERA-20.4: content that is not there is a refusal, never an empty answer")
    void refusesRatherThanAnsweringEmptily() {
        stub.seed("PPTS-1", NOON, Map.of("name", "a task"));

        assertThatThrownBy(() -> connector(10).downloadAttachment("00000000-0000-0000-0000-000000000000"))
                .as("an empty answer would read at the core as 'this attachment has no bytes', and"
                        + " the transfer would record it as carried (CONN-24.3)")
                .isInstanceOf(TargetMissingException.class);
    }

    @Test
    @DisplayName("CONN-24/D35: a retried upload sends the whole file, not what was left of it")
    void aRetriedUploadCarriesTheWholeFile() {
        stub.seed("PPTS-1", NOON, Map.of("name", "a task"));
        // The first POST to the blob endpoint fails the way a gateway does, so
        // the guard replays the request — which is the ordinary protection every
        // call of every connector runs under (D19, D35), not a corner.
        wireMock.stubFor(post(urlPathEqualTo("/api/v1/attachments/upload"))
                .inScenario("an upload that has to be repeated")
                .whenScenarioStateIs(STARTED)
                .willReturn(aResponse().withStatus(503))
                .willSetStateTo("the gateway recovered"));
        SferaTasksConnector connector = new SferaTasksConnector(
                settings(),
                ExternalApiGuard.of("sfera-tasks-retrying", ExternalApiGuardSettings.builder()
                        .requestsPerPeriod(Integer.MAX_VALUE)
                        .maxAttempts(2)
                        .initialBackoff(Duration.ofMillis(1))
                        .circuitBreakerWindow(1_000)
                        .failureRateThresholdPercent(100)
                        .build()),
                10);

        AttachmentRef uploaded = connector.uploadAttachment("PPTS-1", upload("report.txt", "hello"));

        try (AttachmentContent content = connector.downloadAttachment(uploaded.id())) {
            assertThat(new String(content.stream().readAllBytes(), StandardCharsets.UTF_8))
                    .as("the body is opened per attempt: handed the one stream, the second attempt"
                            + " sends the preamble, no content and the epilogue — sferaTasks answers"
                            + " 200 with a fresh storageId, and the platform stamps that reference"
                            + " with the hash of the whole file, so the anti-join counts a truncated"
                            + " copy as carried for ever")
                    .isEqualTo("hello");
        } catch (Exception e) {
            throw new AssertionError("downloading the attachment just uploaded failed", e);
        }
    }

    private static AttachmentUpload upload(String fileName, String content) {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        return new AttachmentUpload(fileName, "text/plain", bytes.length, () -> new ByteArrayInputStream(bytes));
    }

    /** The requests issued, oldest first. */
    private List<LoggedRequest> requestsIssued() {
        List<LoggedRequest> chronological = new ArrayList<>(
                wireMock.getAllServeEvents().stream().map(ServeEvent::getRequest).toList());
        Collections.reverse(chronological);
        return chronological;
    }
}
