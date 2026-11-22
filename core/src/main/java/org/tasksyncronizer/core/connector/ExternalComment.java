package org.tasksyncronizer.core.connector;

import java.time.Instant;
import java.util.Objects;

/**
 * One comment as an external system holds it (CMT-6).
 *
 * <p>A typed record rather than the system's own JSON, and that is a
 * <em>structural</em> extraction and not a canonization (D104): a connector
 * knows where in its answer the author's label sits and what markup its system
 * keeps text in, and it resolves, maps and translates nothing.
 *
 * @param id         what this side addresses the comment by, stable across
 *                   reads. It is the platform's identity for the comment
 *                   (CMT-2) — a content hash is not one, because two people
 *                   legitimately write «+1» and collapsing them loses one
 * @param text       the comment's text as the system holds it, in
 *                   {@code textFormat}
 * @param textFormat the markup that text is in
 * @param authorLabel what the system calls the author, verbatim, for the
 *                   attribution header and for nothing else (CMT-5). Never
 *                   resolved through the identity registry: a signature is
 *                   written for a person to read, and an unmapped commenter may
 *                   not stop a comment's text from travelling. Never a mark of
 *                   provenance either (D1) — both systems sign what the
 *                   platform writes with the integration account, so the
 *                   author of a copy says nothing about where it came from
 * @param createdAt  when the system says it was written — which orders the
 *                   transfer (CMT-8) and is what the header renders
 */
public record ExternalComment(
        String id,
        String text,
        CommentTextFormat textFormat,
        String authorLabel,
        Instant createdAt) {

    public ExternalComment {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(textFormat, "textFormat");
        if (id.isBlank()) {
            throw new IllegalArgumentException(
                    "a comment with no identifier cannot be told from another on the next read,"
                            + " and the carrier's row is that identifier (CMT-2)");
        }
    }
}
