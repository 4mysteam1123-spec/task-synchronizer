package org.tasksyncronizer.core.pair;

import org.jooq.DSLContext;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The unresolved deferred operations of a pair — this capability's own view of
 * the {@code pending_operation} table it does not own.
 *
 * <p>The table, its dependency kinds and the mechanics of noticing that a
 * dependency became available belong to links-attachments (F11) and
 * cross-flow-dependencies (D93, D101), neither of which exists yet. This
 * interface exists so the coupling between those rows and pair state can be
 * written, tested and depended on now, and be backed by that table when it
 * lands — rather than a second table being forked here and having to be
 * unforked later.
 *
 * <p>Like every other write in this capability, each method takes the caller's
 * {@link DSLContext}: these rows are written in the same unit of work as the
 * pair transition they cause (D34).
 */
public interface DeferredOperations {

    /**
     * What a deployment has until links-attachments lands: no store at all.
     *
     * <p>Every method raises rather than answering emptily. A store that
     * quietly recorded nothing would make {@link PairLifecycle#defer} a no-op —
     * the pair would carry on as if its dependency were satisfied and write a
     * broken link, which is precisely what F11 defers to avoid. Raising instead
     * means the first capability to need a deferral finds out at once that the
     * table it depends on is not deployed.
     */
    static DeferredOperations unavailable() {
        return new DeferredOperations() {

            @Override
            public DeferredOperation record(
                    DSLContext dsl, UUID pairId, String dependency, Instant recordedAt) {
                throw unsupported();
            }

            @Override
            public void markResolved(DSLContext dsl, UUID operationId, Instant resolvedAt) {
                throw unsupported();
            }

            @Override
            public List<DeferredOperation> unresolvedFor(DSLContext dsl, UUID pairId) {
                throw unsupported();
            }

            @Override
            public Map<UUID, Instant> oldestUnresolvedByPair(DSLContext dsl, UUID flowId) {
                throw unsupported();
            }

            @Override
            public Map<UUID, Instant> oldestUnresolvedFor(DSLContext dsl, Collection<UUID> pairIds) {
                throw unsupported();
            }

            @Override
            public void closeAsAbandoned(DSLContext dsl, UUID pairId, Instant abandonedAt) {
                throw unsupported();
            }

            private UnsupportedOperationException unsupported() {
                return new UnsupportedOperationException(
                        "no deferred-operation store is deployed: pending_operation belongs to"
                                + " links-attachments, which has not landed, so no pair can be"
                                + " deferred yet");
            }
        };
    }

    /**
     * Records that {@code pairId} is waiting on {@code dependency}.
     *
     * <p>Called through {@link PairLifecycle#defer}, never directly: whether a
     * pair may take on a dependency at all depends on the state it is in
     * (D12), and that is the state machine's answer to give.
     */
    DeferredOperation record(DSLContext dsl, UUID pairId, String dependency, Instant recordedAt);

    /**
     * Marks one operation as resolved — the dependency appeared.
     *
     * <p>This is the write a dependency's owner performs, possibly from
     * another flow's job. It touches no {@code entity_pair} row on purpose:
     * that job holds the wrong flow's lock, so the pair's own flow applies the
     * consequence on its next tick (D28, D34).
     */
    void markResolved(DSLContext dsl, UUID operationId, Instant resolvedAt);

    /** What {@code pairId} is still waiting on, oldest first. */
    List<DeferredOperation> unresolvedFor(DSLContext dsl, UUID pairId);

    /**
     * For every pair of this flow that is still waiting on something, when the
     * oldest of its waits was recorded.
     *
     * <p>The whole-flow form of {@link #unresolvedFor}, and what both sweeps
     * over a flow's deferred pairs use. Asked per pair, those sweeps are an
     * N+1 taken while the flow's advisory lock is held, and a backfill runs
     * them on every batch against a population of deferred pairs that grows
     * with the load — so the cost is worst exactly where the load is busiest.
     *
     * <p>A pair with nothing left unresolved is simply absent, which is the
     * answer resumption acts on; the timestamp is what expiry compares against
     * the TTL (D30).
     */
    Map<UUID, Instant> oldestUnresolvedByPair(DSLContext dsl, UUID flowId);

    /**
     * The same answer for a named handful of pairs, and the form anything
     * reading a <em>page</em> of pairs asks for.
     *
     * <p>The whole-flow form above is right for the sweeps, which act on every
     * deferred pair of the flow. It is wrong for a screen: there the pairs are
     * bounded by a page and known before the question is asked, so aggregating
     * the flow's whole unresolved population reads rows nobody will look at —
     * and grows with the backfill, which is when the screen is opened. This
     * form is not an N+1 either: one statement, and its predicate is the
     * leading column of the partial index the table already carries.
     *
     * <p>A pair with nothing left unresolved is absent from the answer, exactly
     * as above; an empty argument is an empty answer and no statement at all.
     */
    Map<UUID, Instant> oldestUnresolvedFor(DSLContext dsl, Collection<UUID> pairIds);

    /**
     * Closes every unresolved operation of {@code pairId} as abandoned, which
     * is what TTL expiry does (D30).
     *
     * <p>Abandoned is not resolved. Exiting {@code DEFERRED} follows
     * dependencies that <em>appeared</em>; if closing a pair's rows on expiry
     * read as "nothing left to wait for", expiry would resume the pair instead
     * of moving it to {@code ERROR}. The two verdicts differ in why the wait
     * ended, not only in when.
     */
    void closeAsAbandoned(DSLContext dsl, UUID pairId, Instant abandonedAt);
}
