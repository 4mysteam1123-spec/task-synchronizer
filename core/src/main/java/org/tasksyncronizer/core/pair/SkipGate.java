package org.tasksyncronizer.core.pair;

import org.jooq.DSLContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tasksyncronizer.core.flowconfig.Direction;
import org.tasksyncronizer.core.mapping.SkipDecision;

import java.util.Objects;
import java.util.UUID;

/**
 * Where a directional skip decision is acted on: the moment an entity would be
 * created or written (D106, F4).
 *
 * <p>mapping-config evaluates the rules and answers whether an operation is
 * suppressed for a record in a direction; it has no write path to act on that
 * answer. This is that path. The split is deliberate — a mapping rule is
 * configuration interpreted into a decision, never control flow.
 *
 * <p>Suppression moves a pair's state in exactly one case: a {@code PENDING}
 * pair whose <em>creation</em> is what the rule suppresses goes to
 * {@code SKIPPED}. Suppressing a write on a pair that already exists is not an
 * event of the state machine at all — there is no {@code SYNCED -> SKIPPED}
 * transition — and what carries that case instead is
 * {@link SkipGateOutcome#mayAdvanceSnapshot()}.
 */
public final class SkipGate {

    private static final Logger LOG = LoggerFactory.getLogger(SkipGate.class);

    private final PairLifecycle lifecycle;

    public SkipGate(PairLifecycle lifecycle) {
        this.lifecycle = Objects.requireNonNull(lifecycle, "lifecycle");
    }

    /**
     * Applies {@code decision} to an operation on {@code pair} in
     * {@code direction}.
     *
     * @param configVersion the flow's configuration version the deciding tick
     *                      is running under, recorded on a pair that is
     *                      suppressed so a later tick running a different one
     *                      re-evaluates it (D69)
     */
    public SkipGateOutcome act(
            DSLContext dsl, EntityPair pair, Direction direction,
            SkipDecision decision, long configVersion) {

        Objects.requireNonNull(pair, "pair");
        Objects.requireNonNull(direction, "direction");
        Objects.requireNonNull(decision, "decision");
        report(pair.id(), decision);

        if (decision.suppressed() && pair.state() == PairState.PENDING) {
            lifecycle.skip(dsl, pair.id(), configVersion);
        }
        return new SkipGateOutcome(decision.suppressed(), direction, decision.incidents());
    }

    /**
     * Re-evaluates a suppressed pair against {@code decision}: back to
     * {@code PENDING}, carrying the permit to create its counterpart, as soon
     * as no rule matches it any more, with no operator action (D12, as amended
     * in requirements v2.10; PAIR-7, PAIR-25).
     *
     * <p>A pair that is still suppressed does not simply stay put: it records
     * the version it has now been evaluated under, so the D69 sweep of
     * {@link PairLifecycle#skippedPairsToReevaluate} offers it once per
     * configuration change rather than on every tick for ever.
     *
     * <p>{@code pair} is read as it was when the sweep collected it. A sweep
     * typically collects {@link PairLifecycle#skippedPairsToReevaluate} up
     * front, so a pair that left {@code SKIPPED} earlier in the same tick makes
     * this raise rather than quietly re-suppress a pair that has moved on. A
     * caller that can move its own pairs mid-sweep therefore re-reads before
     * calling, or tolerates the raise for that pair without abandoning the
     * tick.
     *
     * @param configVersion the configuration version this evaluation was made
     *                      under — the version the tick is running, never the
     *                      version some save event produced
     * @throws IllegalStateException if the pair is no longer {@code SKIPPED}
     * @throws IllegalPairTransitionException if it is no longer {@code SKIPPED}
     *         and its current state has no path back to {@code PENDING}
     */
    public SkipReevaluationOutcome reevaluate(
            DSLContext dsl, EntityPair pair, SkipDecision decision, long configVersion) {

        Objects.requireNonNull(pair, "pair");
        Objects.requireNonNull(decision, "decision");
        report(pair.id(), decision);

        EntityPair after = decision.suppressed()
                ? lifecycle.recordSkipEvaluatedUnder(dsl, pair.id(), configVersion)
                : lifecycle.releaseFromSkip(dsl, pair.id());
        return new SkipReevaluationOutcome(after, decision.suppressed(), decision.incidents());
    }

    /**
     * A rule nobody could evaluate is not the same news as a rule that did not
     * match: the record flows on either way, but in the second case the
     * analyst's rule is silently not in force. Logged and carried on the
     * outcome — the {@code sync_incident} record, its classifier and its
     * alerting are operator-console's, and inventing a second incident store
     * here would have to be uninvented once that lands.
     */
    private static void report(UUID pairId, SkipDecision decision) {
        decision.incidents().forEach(incident ->
                LOG.warn("Skip rule not in force for pair {}: {} — {}",
                        pairId, incident.code(), incident.detail()));
        reportSuppression(pairId, decision);
    }

    /**
     * Which rule suppressed the record, at DEBUG.
     *
     * <p>{@link SkipDecision} already argues for this from the other end: it
     * carries a verdict per rule precisely because "the rule works" and "the
     * rule is inverted" read the same when nothing travels and nothing is
     * raised. That argument was answered only by the dry run — an action
     * somebody has to think to take, against one record they have to choose —
     * while the tick that suppressed a record in production said nothing at
     * all. It is the commonest question an analyst brings to this platform, and
     * the log is where they look first.
     *
     * <p>DEBUG rather than INFO because a flow whose rules suppress most of a
     * selection is the ordinary use of the feature, not an incident: one line
     * per suppressed record per cycle is a trace to turn on, not a thing to
     * carry in a quiet log. By position, because a rule has no name in the
     * document.
     */
    private static void reportSuppression(UUID pairId, SkipDecision decision) {
        if (!decision.suppressed() || !LOG.isDebugEnabled()) {
            return;
        }
        decision.verdicts().stream()
                .filter(verdict -> verdict.verdict() == SkipDecision.Verdict.MATCHED)
                .forEach(verdict -> LOG.debug(
                        "Pair {}: rule {} of skipRules matched, so this operation is suppressed",
                        pairId, verdict.rule()));
    }
}
