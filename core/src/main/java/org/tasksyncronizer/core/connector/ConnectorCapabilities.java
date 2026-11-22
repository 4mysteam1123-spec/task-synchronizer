package org.tasksyncronizer.core.connector;

import java.util.Objects;

/**
 * What a connector can and cannot do, declared rather than discovered by the
 * core failing against it (D8).
 *
 * <p>Every flag defaults to the conservative answer, so a connector that
 * forgets to declare one gets the behavior that is safe for <em>any</em>
 * external system rather than the behavior that happens to suit the one its
 * author had in mind.
 *
 * @param partialUpdate              D108 — see {@link PartialUpdateSupport}
 * @param supportsIdCursorPagination D119 — the connector guarantees pages
 *                                   ordered by {@code updated_at} with a
 *                                   deterministic {@code id} tiebreak, so the
 *                                   core's composite cursor cannot skip a
 *                                   record at a page boundary. Pagination
 *                                   mechanics themselves belong to
 *                                   change-detection; this contract only
 *                                   carries the declaration.
 * @param supportsRevisions          D83 — the connector additionally offers
 *                                   revision history. The revision methods
 *                                   themselves are out of this capability's
 *                                   scope; the flag exists so a connector can
 *                                   declare it without the descriptor shape
 *                                   changing later.
 * @param supportsDeletion           F9, §12 — whether the external system
 *                                   offers deletion at all. The one flag that
 *                                   defaults to the permissive answer, because
 *                                   {@code delete} is a <em>required</em>
 *                                   method of the D8 surface rather than an
 *                                   optional extra: this records an exception
 *                                   to the contract, and defaulting it to
 *                                   {@code false} would silently exempt every
 *                                   connector from D4's idempotent delete. A
 *                                   connector declaring {@code false} raises
 *                                   from {@link Connector#delete} naming the
 *                                   limitation, and never reports a deletion
 *                                   that did not happen.
 * @param commentTextFormat          CMT-6 — the markup this system stores
 *                                   comment text in, read by the core to
 *                                   decide what to <em>write</em> (a comment
 *                                   that is read carries its own format on
 *                                   {@link ExternalComment}). Declared rather
 *                                   than discovered, like everything else
 *                                   here, and the connector translates nothing
 *                                   (D104).
 *                                   <p>Defaults to {@link
 *                                   CommentTextFormat#HTML}, which is the
 *                                   conservative answer here even though it
 *                                   looks like the fancy one: the two mistakes
 *                                   are not symmetric. Escaped HTML written
 *                                   into a system that stores text verbatim
 *                                   shows up as visible tags — ugly, and
 *                                   nothing lost. Raw text written into a
 *                                   system that reads it as markup loses
 *                                   everything from the first {@code <},
 *                                   silently, answering {@code 200} — measured
 *                                   against TFS. A connector that forgets to
 *                                   declare gets the mistake somebody notices.
 */
public record ConnectorCapabilities(
        PartialUpdateSupport partialUpdate,
        boolean supportsIdCursorPagination,
        boolean supportsRevisions,
        boolean supportsDeletion,
        CommentTextFormat commentTextFormat) {

    public ConnectorCapabilities {
        Objects.requireNonNull(partialUpdate, "partialUpdate");
        Objects.requireNonNull(commentTextFormat, "commentTextFormat");
    }

    /** D108's flag, in the boolean form the requirement states it in. */
    public boolean supportsPartialUpdate() {
        return partialUpdate instanceof PartialUpdateSupport.Supported;
    }

    /**
     * @return {@code true} if this connector must read before writing and has
     * no optimistic-concurrency primitive to detect a third-party write landing
     * in between — the case requirements doc §12 requires be documented per
     * connector rather than silently accepted (D108).
     */
    public boolean hasUnguardedWriteRaceWindow() {
        return switch (partialUpdate) {
            case PartialUpdateSupport.Supported ignored -> false;
            case PartialUpdateSupport.Unsupported unsupported ->
                    unsupported.concurrencyControl() == OptimisticConcurrency.NONE;
        };
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {

        private PartialUpdateSupport partialUpdate =
                PartialUpdateSupport.unsupported(OptimisticConcurrency.NONE);
        private boolean supportsIdCursorPagination;
        private boolean supportsRevisions;
        private boolean supportsDeletion = true;
        private CommentTextFormat commentTextFormat = CommentTextFormat.HTML;

        private Builder() {
        }

        public Builder partialUpdate(PartialUpdateSupport partialUpdate) {
            this.partialUpdate = partialUpdate;
            return this;
        }

        public Builder supportsIdCursorPagination(boolean supportsIdCursorPagination) {
            this.supportsIdCursorPagination = supportsIdCursorPagination;
            return this;
        }

        public Builder supportsRevisions(boolean supportsRevisions) {
            this.supportsRevisions = supportsRevisions;
            return this;
        }

        public Builder supportsDeletion(boolean supportsDeletion) {
            this.supportsDeletion = supportsDeletion;
            return this;
        }

        public Builder commentTextFormat(CommentTextFormat commentTextFormat) {
            this.commentTextFormat = commentTextFormat;
            return this;
        }

        public ConnectorCapabilities build() {
            return new ConnectorCapabilities(
                    partialUpdate, supportsIdCursorPagination, supportsRevisions, supportsDeletion,
                    commentTextFormat);
        }
    }
}
