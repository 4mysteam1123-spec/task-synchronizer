package org.tasksyncronizer.core.attachments;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * One attachment as the flow's own mapping produced it: flat values and nothing
 * else (LINK-34).
 *
 * <p>This is the whole of what the platform learns about an attachment from the
 * field channel, and it arrives in the ordinary paged read a tick performs
 * anyway — which is what makes the byte channel cheap and why listing
 * attachments left the connector surface (LINK-27, CONN-24).
 *
 * <p><b>The mapping has to project.</b> Both systems' native elements carry
 * nested structure — sferaTasks' {@code attachments} element carries a {@code
 * createdBy} object, a TFS relation carries {@code attributes} — so a {@code
 * read} expression written as «the whole element» raises {@code
 * ATTACHMENT_CONTENT_INLINE} on <em>every</em> record that has an attachment,
 * and a flow that looks configured carries nothing.
 *
 * @param externalId  what the side addresses the content by, and what the
 *                    download takes (CONN-24). The one property without which
 *                    there is nothing to carry
 * @param fileName    what the counterpart will be created under; defaulted
 *                    rather than refused when the projection carries none — a
 *                    system that does not report a name is an ordinary case,
 *                    not a broken mapping (LINK-34.2)
 * @param contentType the same, defaulted to {@code application/octet-stream}
 * @param sizeBytes   what the side declared, in bytes, or {@code -1}. Never a
 *                    figure converted from another unit: sferaTasks reports
 *                    kilobytes and {@code 0} for a 25-byte file (CONN-24.2)
 */
public record AttachmentReference(String externalId, String fileName, String contentType, long sizeBytes) {

    /** What a projection that carries no type gets (LINK-34.2). */
    public static final String DEFAULT_CONTENT_TYPE = "application/octet-stream";

    /** What a projection that carries no name gets. */
    public static final String DEFAULT_FILE_NAME = "attachment";

    public AttachmentReference {
        Objects.requireNonNull(externalId, "externalId");
        Objects.requireNonNull(fileName, "fileName");
        Objects.requireNonNull(contentType, "contentType");
    }

    /**
     * The references in one canonical field's value, which is an array of flat
     * objects (or one such object, for a record carrying a single attachment).
     *
     * <p>Anything that is not an object with an {@code id} is passed over
     * rather than refused: the flow's mapping produced it, the canonization
     * already had its say about nested content, and a second verdict here would
     * fail the whole record over one element of one field.
     */
    public static List<AttachmentReference> in(JsonNode value) {
        List<AttachmentReference> references = new ArrayList<>();
        if (value == null || value.isNull()) {
            return references;
        }
        for (JsonNode element : value.isArray() ? value : List.of(value)) {
            of(element).ifPresent(references::add);
        }
        return references;
    }

    private static java.util.Optional<AttachmentReference> of(JsonNode element) {
        if (!element.isObject()) {
            return java.util.Optional.empty();
        }
        JsonNode id = element.path("id");
        if (!id.isValueNode() || id.asText().isBlank()) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(new AttachmentReference(
                id.asText(),
                text(element, "fileName", DEFAULT_FILE_NAME),
                text(element, "contentType", DEFAULT_CONTENT_TYPE),
                element.path("sizeBytes").isNumber() ? element.path("sizeBytes").asLong() : -1));
    }

    private static String text(JsonNode element, String property, String fallback) {
        JsonNode value = element.path(property);
        return value.isValueNode() && !value.asText().isBlank() ? value.asText() : fallback;
    }
}
