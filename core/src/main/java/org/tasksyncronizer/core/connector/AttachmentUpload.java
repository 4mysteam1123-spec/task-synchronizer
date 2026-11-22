package org.tasksyncronizer.core.connector;

import java.io.InputStream;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * An attachment to push to an external system.
 *
 * <p><b>The bytes are a source that can be opened again, not a stream handed
 * over once</b>, and that is a correctness requirement rather than convenience.
 * Every call a connector makes runs under D19's protections and is retried on a
 * transient failure (D35), and a body built out of a one-shot stream is
 * <em>exhausted</em> by the attempt that failed: the JDK's own
 * {@code BodyPublishers.ofInputStream} asks its supplier once per attempt, so a
 * network failure in the middle of a POST is followed by a second POST carrying
 * the multipart preamble, no content at all and the epilogue. The receiving
 * system accepts that with {@code 200} and issues a fresh identifier, the
 * platform stamps that identifier with the hash of the <em>whole</em> file, and
 * the anti-join counts a truncated copy as carried for ever — a silent
 * corruption nothing later would report.
 *
 * @param fileName    the name to create it under
 * @param contentType MIME type to declare
 * @param sizeBytes   content length, {@code -1} when not known ahead of the
 *                    stream — some APIs require it up front, so a connector
 *                    targeting one of those may reject {@code -1}
 * @param content     opens the bytes; a connector calls it once per attempt and
 *                    closes each stream it opened
 */
public record AttachmentUpload(
        String fileName, String contentType, long sizeBytes, Supplier<InputStream> content) {

    public AttachmentUpload {
        Objects.requireNonNull(fileName, "fileName");
        Objects.requireNonNull(contentType, "contentType");
        Objects.requireNonNull(content, "content");
    }

    /** One stream over the bytes, for a connector making one attempt. */
    public InputStream open() {
        return Objects.requireNonNull(content.get(), "content stream");
    }
}
