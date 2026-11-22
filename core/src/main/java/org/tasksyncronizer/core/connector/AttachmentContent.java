package org.tasksyncronizer.core.connector;

import java.io.InputStream;
import java.util.Objects;

/**
 * An attachment's bytes, streamed rather than buffered: the platform stores no
 * content anywhere (D144), and the transfer spills what it reads onto the
 * node's own disk for exactly as long as one transfer takes (LINK-29).
 *
 * <p><b>The reference is not part of this any more.</b> Listing attachments
 * left the D8 surface (CONN-24), so what a transfer knows about a reference —
 * its file name and content type, which are what the counterpart will be
 * created under — comes from the flow's own {@code kind: attachmentRef} mapping
 * (LINK-34), not from a second answer handed back by the download.
 *
 * <p>What the download does add is {@code sizeBytes}: the length the transport
 * declared with the body, {@code -1} when it declared none. It is the one place
 * a declared size is available at all on one of the two systems here —
 * sferaTasks reports an attachment's metadata size in <em>kilobytes</em> and
 * {@code 0} for a 25-byte file, so the platform's own reading is the only
 * honest number — and it is what lets the size limit refuse a file before its
 * bytes reach the disk rather than after (LINK-30.1).
 *
 * <p>The caller owns the stream and must close it.
 *
 * @param sizeBytes the length the side declared with the body, or {@code -1}
 * @param stream    the bytes
 */
public record AttachmentContent(long sizeBytes, InputStream stream) implements AutoCloseable {

    public AttachmentContent {
        Objects.requireNonNull(stream, "stream");
    }

    /** Content whose length the side did not declare. */
    public static AttachmentContent ofUndeclaredLength(InputStream stream) {
        return new AttachmentContent(-1, stream);
    }

    @Override
    public void close() throws Exception {
        stream.close();
    }
}
