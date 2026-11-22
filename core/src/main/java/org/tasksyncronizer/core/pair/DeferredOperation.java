package org.tasksyncronizer.core.pair;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One dependency a pair is waiting on, as this capability needs to see it.
 *
 * <p>A narrow view of a {@code pending_operation} row, which belongs to
 * links-attachments (and to cross-flow-dependencies for its two kinds). What
 * a dependency <em>is</em>, how it is discovered and how it is honored are
 * theirs; the coupling to pair state is this capability's, and it needs only
 * an identity, the pair, and when the wait started.
 *
 * @param id         the operation's identity, what its owner resolves it by
 * @param pairId     the pair whose state this wait is coupled to
 * @param dependency what is being waited on, for diagnostics only — this
 *                   capability never interprets it
 * @param recordedAt when the wait started, which is what the TTL of D30 is
 *                   reckoned from
 */
public record DeferredOperation(UUID id, UUID pairId, String dependency, Instant recordedAt) {

    public DeferredOperation {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(pairId, "pairId");
        Objects.requireNonNull(dependency, "dependency");
        Objects.requireNonNull(recordedAt, "recordedAt");
    }
}
