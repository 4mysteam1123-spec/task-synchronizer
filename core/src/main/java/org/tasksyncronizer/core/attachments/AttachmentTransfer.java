package org.tasksyncronizer.core.attachments;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tasksyncronizer.core.connector.AttachmentContent;
import org.tasksyncronizer.core.connector.AttachmentRef;
import org.tasksyncronizer.core.connector.AttachmentUpload;
import org.tasksyncronizer.core.connector.Connector;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/**
 * One attachment's bytes, moved: downloaded once, spilled onto this node's own
 * disk with the hash taken on the way through, and uploaded from that file if
 * the counterpart does not already hold the content (LINK-29).
 *
 * <p><b>One download, and the spill is what makes it one.</b> The verdict of
 * LINK-10 — «is this content already on the other side» — is reachable only
 * from the hash, and the hash only from the bytes. Two alternatives were
 * weighed and are not a matter of economy. <em>Downloading twice</em>, once for
 * the hash and once for the upload, doubles the traffic on every new attachment
 * — which is the whole volume of a first pass. <em>Uploading first and removing
 * the duplicate afterwards</em> produces a visible artifact in somebody else's
 * system on a path that must be idempotent (D4): a tick interrupted between the
 * upload and the removal leaves the duplicate, and the next tick, seeing two
 * identifiers with one hash, has nothing left to tell its own from a person's.
 *
 * <p>The file is deleted when the transfer ends, <b>including when it ends in a
 * refusal</b>.
 *
 * <p>Nothing here writes a row of the platform's, and nothing here holds the
 * flow's advisory lock: this is the part that runs between the two grabs
 * (ORCH-3, D145).
 */
final class AttachmentTransfer {

    private static final Logger LOG = LoggerFactory.getLogger(AttachmentTransfer.class);

    /** What one transfer ended as. */
    sealed interface Outcome {

        /**
         * The content moved, or was found already present, and here is its hash.
         *
         * @param written what the receiving system issued for the upload, or
         *                {@code null} where nothing was uploaded — the content
         *                was already there, or this call only identified it
         */
        record Carried(String sha256, long sizeBytes, AttachmentRef written) implements Outcome {
        }

        /** The content is larger than this deployment allows onto its disk (LINK-30.1). */
        record TooLarge(long observedSize) implements Outcome {
        }
    }

    private AttachmentTransfer() {
    }

    /**
     * Downloads, hashes, and uploads if the opposite side has nothing with that
     * hash.
     *
     * @param counterpartHashes what the opposite side was known to hold when
     *                          this was read under the lock. Read before the
     *                          window rather than inside it because the carrier
     *                          is a platform table and nothing of the
     *                          platform's is read or written while the lock is
     *                          down
     * @param mayUpload         whether this call may carry as well as identify.
     *                          False where the opposite side still holds
     *                          references nothing has hashed: what it holds is
     *                          then unknown, and an upload decided against an
     *                          incomplete answer would put a second copy of the
     *                          content on a side that already had it — which is
     *                          exactly the case of one file attached
     *                          independently to both records (LINK-10.1). Such
     *                          a call identifies the content and stops; the
     *                          transfer, if it is still owed, is the next
     *                          tick's, by which time both sides are known
     * @param limitBytes        the deployment's limit, or {@code -1} for none —
     *                          in which case nothing is cut off by size at all
     *                          and this node is bounded by the largest single
     *                          file anybody attaches (LINK-30.7)
     */
    static Outcome carry(
            Connector from,
            Connector to,
            String targetEntityId,
            StoredAttachmentRef reference,
            Set<String> counterpartHashes,
            boolean mayUpload,
            long limitBytes) {

        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        Path spilled = temporaryFile();
        try {
            Read read = download(from, reference, spilled, limitBytes);
            if (read instanceof Read.OverLimit overLimit) {
                return new Outcome.TooLarge(overLimit.observedSize());
            }
            Read.Hashed hashed = (Read.Hashed) read;
            if (!mayUpload || counterpartHashes.contains(hashed.sha256())) {
                // Already there — under some other identifier, which is the
                // ordinary case: identity is the content (D17) — or the
                // opposite side is not fully known yet and this call only
                // identifies.
                return new Outcome.Carried(hashed.sha256(), hashed.sizeBytes(), null);
            }
            // A source that can be opened again, never the one stream: the
            // connector's call is retried on a transient failure (D19, D35), and
            // a body already read through would go out truncated on the second
            // attempt and be accepted (AttachmentUpload).
            //
            // The spill is opened inside the connector's call, so a failure to
            // open it comes back wearing whatever that connector made of it —
            // and a connector's classification is about its own system. Kept
            // aside and re-thrown in its own right, so that this node's disk
            // does not reach the caller as a verdict about somebody's API.
            AtomicReference<UncheckedIOException> spillFailure = new AtomicReference<>();
            try {
                AttachmentRef written = to.uploadAttachment(targetEntityId, new AttachmentUpload(
                        reference.fileName(), reference.contentType(), hashed.sizeBytes(),
                        () -> openSpill(spilled, spillFailure)));
                return new Outcome.Carried(hashed.sha256(), hashed.sizeBytes(), written);
            } catch (RuntimeException refusal) {
                UncheckedIOException local = spillFailure.get();
                throw local != null ? local : refusal;
            }
        } finally {
            delete(spilled);
        }
    }

    /** What the read of one attachment ended as, before anything is uploaded. */
    private sealed interface Read {

        record Hashed(String sha256, long sizeBytes) implements Read {
        }

        /**
         * The limit stopped the read, and here is what was observed of the size.
         *
         * <p><b>Never the size of what is on the disk</b>, which is by
         * construction no larger than the limit: recorded as the closure's
         * observed size, that value is admitted by the very limit that closed
         * the row, {@code reopenWithinLimit} brings the row back on the next
         * tick, and the file is downloaded and closed again for ever — a loop
         * that spends the tick's budget and raises the same cause over and over
         * (LINK-30.6). So it is the declared length where the side declares
         * one, and otherwise the count read <em>past</em> the limit, which is a
         * lower bound: a limit raised above that bound costs at most one more
         * read, which either fits or closes the row at a bound higher again.
         */
        record OverLimit(long observedSize) implements Read {
        }
    }

    /**
     * Reads the content through to the disk, hashing as it goes, and stops at
     * the limit.
     *
     * <p><b>The limit is checked against what lands on the disk</b>, not
     * against what is read: a declared length is verified when the side
     * declares one, and where it does not the read is cut off at the limit and
     * what got there is deleted. «Do not download at all» is unachievable and
     * was measured to be: sferaTasks reports an attachment's metadata size in
     * kilobytes — {@code 0} for a 25-byte file — and reports the real length as
     * {@code Content-Length}, with the body and only with it.
     *
     * @return the hash and the length, or what was observed of the size when the
     *         limit stopped it
     */
    private static Read download(
            Connector from, StoredAttachmentRef reference, Path spilled, long limitBytes) {

        try (AttachmentContent content = from.downloadAttachment(reference.externalId())) {
            if (limitBytes >= 0 && content.sizeBytes() > limitBytes) {
                // Declared and already too big: nothing is read at all, and the
                // declared length is the exact size to close the row at.
                return new Read.OverLimit(content.sizeBytes());
            }
            MessageDigest digest = sha256();
            long read = 0;
            byte[] buffer = new byte[64 * 1024];
            try (OutputStream out = Files.newOutputStream(spilled)) {
                int chunk;
                while ((chunk = content.stream().read(buffer)) >= 0) {
                    read += chunk;
                    if (limitBytes >= 0 && read > limitBytes) {
                        // What was counted, not what got written: the chunk that
                        // crossed the limit is not on the disk, and the count is
                        // the one number here that is strictly over the limit.
                        return new Read.OverLimit(read);
                    }
                    digest.update(buffer, 0, chunk);
                    out.write(buffer, 0, chunk);
                }
            }
            return new Read.Hashed(HexFormat.of().formatHex(digest.digest()), read);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            // AttachmentContent.close() is declared to throw.
            throw new IllegalStateException("closing an attachment stream failed", e);
        }
    }

    private static InputStream openSpill(Path spilled, AtomicReference<UncheckedIOException> failure) {
        try {
            return Files.newInputStream(spilled);
        } catch (IOException e) {
            // This node's own disk, not anybody's system: recorded so the caller
            // can tell it from a receiving system's refusal and leave no verdict
            // about a system that was never asked.
            UncheckedIOException local = new UncheckedIOException(e);
            failure.set(local);
            throw local;
        }
    }

    private static Path temporaryFile() {
        try {
            return Files.createTempFile("tasksync-attachment-", ".bin");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void delete(Path spilled) {
        try {
            Files.deleteIfExists(spilled);
        } catch (IOException e) {
            // Said rather than raised: the transfer's own outcome is the one
            // worth reporting, and a node whose temporary directory refuses a
            // delete has a problem this message names.
            LOG.warn("Could not delete the spilled attachment at {}: {}",
                    spilled, e.getClass().getSimpleName());
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required of every JDK", e);
        }
    }
}
