package org.tasksyncronizer.core.conflictdecisions;

import org.jooq.DSLContext;
import org.tasksyncronizer.core.changeapplication.DiscardedValue;
import org.tasksyncronizer.core.changeapplication.OperatorDecision;
import org.tasksyncronizer.core.changeapplication.OperatorDecisions;
import org.tasksyncronizer.core.conflictresolution.DiscardedValueRepository;
import org.tasksyncronizer.core.operatorconsole.DecisionOutcome;
import org.tasksyncronizer.core.operatorconsole.Resolution;
import org.tasksyncronizer.core.operatorconsole.ResolutionRepository;

import java.time.Clock;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * {@link OperatorDecisions} over {@code resolution} and {@code discarded_value}
 * (DEC-1, DEC-7, DEC-8).
 *
 * <p>Every write goes through the {@link DSLContext} the applying half hands
 * it, which is the connection holding the flow's advisory lock (D34): the
 * outcome of a decision is written by the tick that carried it out, never by the
 * surface that accepted it.
 *
 * <p>The journal is the one {@code conflict-resolution} keeps — one table, one
 * writer — with kinds of its own, so that the count of master resolutions
 * (D73) never reads a person's decision as the rule outweighing somebody (D153).
 */
public final class StoredOperatorDecisions implements OperatorDecisions {

    private final ResolutionRepository resolutions;
    private final DiscardedValueRepository journal;
    private final Clock clock;

    public StoredOperatorDecisions(ResolutionRepository resolutions, DiscardedValueRepository journal, Clock clock) {
        this.resolutions = Objects.requireNonNull(resolutions, "resolutions");
        this.journal = Objects.requireNonNull(journal, "journal");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public List<OperatorDecision> openFor(DSLContext dsl, UUID pairId) {
        return resolutions.openOnPair(dsl, pairId).stream()
                .map(StoredOperatorDecisions::toDecision)
                .toList();
    }

    @Override
    public void applied(DSLContext dsl, UUID decisionId) {
        resolutions.settle(dsl, decisionId, DecisionOutcome.APPLIED, null, clock.instant());
    }

    @Override
    public void notApplied(DSLContext dsl, UUID decisionId, boolean stale, String reason) {
        resolutions.settle(dsl, decisionId, stale ? DecisionOutcome.STALE : DecisionOutcome.REFUSED,
                reason, clock.instant());
    }

    @Override
    public void recordDiscarded(DSLContext dsl, DiscardedValue discarded) {
        journal.record(dsl, discarded);
    }

    @Override
    public void confirmDiscarded(DSLContext unit, Collection<DiscardedValue> discarded) {
        journal.confirm(unit, discarded);
    }

    private static OperatorDecision toDecision(Resolution resolution) {
        Resolution.ShownField shown = resolution.shownField();
        return new OperatorDecision(resolution.id(),
                OperatorDecision.Form.valueOf(resolution.action().name()),
                resolution.canonField(), resolution.side(),
                shown.snapshot(), shown.a(), shown.b(), resolution.survivorHash());
    }
}
