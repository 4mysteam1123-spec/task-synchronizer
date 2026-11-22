package org.tasksyncronizer.core.connector;

import java.util.Objects;

/**
 * An attachment as listed by the external system, without its bytes.
 *
 * <p>Attachments are their own channel (D16): listing them is cheap and never
 * blocks a field-sync cycle, while fetching content is deliberately a separate
 * call. Identity for matching purposes is the SHA-256 of the content (D17),
 * not the external id — the same file uploaded to both systems has two
 * unrelated external ids and one hash.
 *
 * @param id          the attachment's id in its external system
 * @param fileName    the file name as the external system holds it
 * @param contentType MIME type, or {@code "application/octet-stream"} when the
 *                    external system does not say
 * @param sizeBytes   content length in bytes, {@code -1} when unknown
 * @param sha256      lowercase hex SHA-256 of the content when the external
 *                    system publishes one; {@code null} when it does not, in
 *                    which case the core hashes the downloaded bytes itself
 */
public record AttachmentRef(String id, String fileName, String contentType, long sizeBytes, String sha256) {

    public AttachmentRef {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(fileName, "fileName");
        Objects.requireNonNull(contentType, "contentType");
    }
}
