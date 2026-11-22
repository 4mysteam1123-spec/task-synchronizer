package org.tasksyncronizer.core.initialload;

import org.tasksyncronizer.core.connector.PageCursor;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * How far one side's pass over one selection has got, for one scope of one
 * flow (D36, D78).
 *
 * <p>The presence of a {@code LoadProgress} at all means the load has started;
 * an empty {@link #cursor()} means it has drained its last page, not that it
 * has yet to take its first.
 *
 * @param scopeDescriptor the canonical form of the scope this cursor was
 *                        minted under ({@code ScopeDescriptor.fingerprint()}).
 *                        A cursor means nothing against a differently filtered
 *                        listing, and the scope is editable, so the row has to
 *                        say which one produced it.
 * @param cursor the connector's own pagination token, held opaquely (D119)
 */
public record LoadProgress(
        UUID flowId,
        String selection,
        SideLabel side,
        String scope,
        String scopeDescriptor,
        Optional<PageCursor> cursor) {

    public LoadProgress {
        Objects.requireNonNull(flowId, "flowId");
        Objects.requireNonNull(selection, "selection");
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(scopeDescriptor, "scopeDescriptor");
        Objects.requireNonNull(cursor, "cursor");
    }
}
