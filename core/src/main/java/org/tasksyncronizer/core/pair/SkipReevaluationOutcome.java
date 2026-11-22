package org.tasksyncronizer.core.pair;

import org.tasksyncronizer.core.mapping.MappingOutcome;

import java.util.List;
import java.util.Objects;

/**
 * What re-evaluating one suppressed pair answered (D69, D106).
 *
 * <p>The incidents are the reason this is a record rather than a bare
 * {@link EntityPair}. A rule that cannot be evaluated at all does not suppress
 * anything — so a sweep running a broken rule releases every {@code SKIPPED}
 * pair of the flow back to {@code PENDING}, which is correct and is also
 * exactly the moment an operator most needs to be told. Carrying the incidents
 * to the caller is how they reach the platform's incident surface, which is
 * {@code operator-console}'s to build; logging alone would leave the release
 * looking like an ordinary rule edit.
 *
 * @param pair           the pair as it now stands — back in {@code PENDING}, or
 *                       still {@code SKIPPED} and re-stamped with the
 *                       configuration version it was evaluated under
 * @param stillSuppressed whether a rule still matches it
 * @param incidents      the incidents of rules that could not be evaluated at all
 */
public record SkipReevaluationOutcome(
        EntityPair pair, boolean stillSuppressed, List<MappingOutcome.Incident> incidents) {

    public SkipReevaluationOutcome {
        Objects.requireNonNull(pair, "pair");
        incidents = List.copyOf(Objects.requireNonNull(incidents, "incidents"));
    }
}
