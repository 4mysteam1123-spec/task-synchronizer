package org.tasksyncronizer.core.operatorconsole;

import org.jooq.DSLContext;
import org.tasksyncronizer.core.pair.EntityPair;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairState;

import java.time.Clock;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * {@link IncidentClosing} over the pairs themselves: what was stuck when the job
 * began, and which of those the job moved into a healthy state.
 *
 * <p>The set of pairs with open incidents is read once, at the start. In a
 * healthy flow it is empty, and then the whole of this costs one indexed query
 * that returns nothing and no second statement at all — which is why closing is
 * shaped as a session rather than as a lookup per processed record.
 */
public final class PairIncidentClosing implements IncidentClosing {

    /**
     * The states that mean the pair is not stuck.
     *
     * <p>{@code SKIPPED} counts: a pair whose creation a rule now suppresses has
     * been dealt with — the incident was about a creation no longer being
     * attempted. {@code PENDING} and {@code DEFERRED} do not: the first is work
     * not yet done, the second work waiting on something else.
     */
    private static final Set<PairState> WENT_THROUGH =
            EnumSet.of(PairState.SYNCED, PairState.SKIPPED, PairState.DELETED);

    private final SyncIncidentRepository incidents;
    private final EntityPairRepository pairs;
    private final Clock clock;

    public PairIncidentClosing(
            SyncIncidentRepository incidents, EntityPairRepository pairs, Clock clock) {
        this.incidents = Objects.requireNonNull(incidents, "incidents");
        this.pairs = Objects.requireNonNull(pairs, "pairs");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Session open(DSLContext dsl, UUID flowId) {
        Objects.requireNonNull(dsl, "dsl");
        List<UUID> stuckAtStart = incidents.pairsWithOpenIncidents(dsl, flowId);
        Instant startedAt = clock.instant();
        return context -> close(context, flowId, stuckAtStart, startedAt);
    }

    /**
     * <p>"This job" is what {@code state_entered_at} answers: a pair that
     * reached {@code SYNCED} an hour ago was not put there by this execution,
     * and closing on it would report an incident dealt with on the strength of
     * somebody else's work while its cause may still be live. A successful
     * update of an already-synchronized pair moves that timestamp too —
     * {@code SYNCED -> SYNCED} is a transition and writes it — so a pair that
     * went through without changing state is covered by the same test.
     *
     * <p>Flow-level incidents (OPS-3) are untouched: they name no pair, so no
     * pair's success is evidence about them.
     */
    private void close(
            DSLContext dsl, UUID flowId, List<UUID> stuckAtStart, Instant startedAt) {

        Objects.requireNonNull(dsl, "dsl");
        if (stuckAtStart.isEmpty()) {
            return;
        }
        List<UUID> wentThrough = pairs.findAllById(dsl, stuckAtStart).stream()
                .filter(pair -> WENT_THROUGH.contains(pair.state()))
                .filter(pair -> !pair.stateEnteredAt().isBefore(startedAt))
                .map(EntityPair::id)
                .toList();
        incidents.closeFor(dsl, flowId, wentThrough, startedAt, clock.instant());
    }
}
