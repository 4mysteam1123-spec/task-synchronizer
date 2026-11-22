package org.tasksyncronizer.core.revisionreplay;

import org.jooq.DSLContext;
import org.tasksyncronizer.core.canon.RebaseHold;
import org.tasksyncronizer.core.operatorconsole.IncidentClassifier;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;

import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * The pairs of one flow whose per-revision replay is stopped and undecided
 * (RR-9, D116).
 *
 * <p>Two conditions and both of them necessary. The incident has to be
 * <em>open</em>, because a closed one is a pair that went through; and no
 * {@code resolution} applied since the cause last fired may name it, because a
 * decision is what puts the pair back in the pass's hands — whether it resumes
 * the replay ({@code RETRY_CAUSE}) or steps over one revision
 * ({@code SKIP_REVISION}, D115).
 *
 * <p><b>Applied, and not merely accepted.</b> An accepted decision is an
 * intention; what moves the pair is the tick that applies it under the flow's
 * lock (OPS-8), and a stopped flow has no ticks. Until then the remainder is
 * still unplayed and the pair still has to be left alone. <b>And since the
 * cause last fired</b>, because {@code raise} reuses one open row for a repeat
 * of the same cause (OPS-4): a replay that blocks again after a
 * {@code RETRY_CAUSE} would otherwise carry an old decision for ever and never
 * be held again.
 *
 * <p><b>The query is the incident store's and the question is this
 * capability's.</b> Nothing here reaches {@code sync_incident}: there is one
 * class that does (OPS-6.3), and a second reader of that table would be a second
 * answer to "what is open" waiting to disagree with the first. What is here is
 * the classifier this capability raises and the shape rebasing asks its answer
 * in.
 *
 * <p><b>A read and nothing else.</b> What is done with the answer belongs to
 * whoever runs the pass, and the size of the set is the number such a pass
 * publishes as the pairs it did not cover.
 */
public final class BlockedReplays {

    private final SyncIncidentRepository incidents;

    public BlockedReplays(SyncIncidentRepository incidents) {
        this.incidents = Objects.requireNonNull(incidents, "incidents");
    }

    /**
     * The pairs of {@code flowId} a rebasing pass must leave alone.
     *
     * <p>Read once per pass rather than once per pair: a pass walks a flow's
     * pairs under that flow's advisory lock (D34), and a query per pair would be
     * one round trip per record to be told, for almost all of them, that nothing
     * holds them.
     */
    public Set<UUID> of(DSLContext dsl, UUID flowId) {
        return new LinkedHashSet<>(incidents.pairsWithAnUndecidedIncident(
                dsl, flowId, IncidentClassifier.REVISION_REPLAY_BLOCKED));
    }

    /** The same answer in the shape rebasing asks for it (D116). */
    public RebaseHold holdFor(DSLContext dsl, UUID flowId) {
        return RebaseHold.of(of(dsl, flowId));
    }

    /**
     * Whether this one pair's replay is already stopped and undecided — asked
     * where a stop is about to be <em>counted</em> (RR-6.1, D113).
     *
     * <p><b>Because a stopped batch is one event, and a stuck pair meets its
     * stop again on every tick.</b> {@code CarriedPair} keeps a pair in
     * {@code NEEDS_ATTENTION} out of the applying half altogether, so there the
     * batch is stopped once and counted once; a {@code DEFERRED} pair is not
     * moved by a stop (APL-10.3) and goes on being admitted, its source goes on
     * standing apart from the checkpoint, and the same batch is re-read and
     * re-stopped every cycle. Counted per entry, one stuck pair writes a
     * "conflict" a minute for as long as the record keeps being delivered —
     * which is the signal D73 exists to give, drowned by the pair it is about.
     * {@code sync_incident} survives this on its own (one row per cause and
     * pair, with a firing counter); {@code discarded_value} has no such shape,
     * because its address carries the moment (CR-8).
     *
     * <p>Asked <b>before</b> the stop is filed, since filing it is what makes
     * the answer true. A decision applied since the cause last fired makes the
     * pair undecided again — so a {@code RETRY_CAUSE} followed by a batch that
     * stops again is counted again, which is a second stopped batch and not the
     * same one met twice.
     */
    public boolean holds(DSLContext dsl, UUID flowId, UUID pairId) {
        Objects.requireNonNull(pairId, "pairId");
        return of(dsl, flowId).contains(pairId);
    }
}
