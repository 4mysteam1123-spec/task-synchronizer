package org.tasksyncronizer.core.pair;

import org.tasksyncronizer.core.flowconfig.Direction;
import org.tasksyncronizer.core.mapping.MappingOutcome;

import java.util.List;
import java.util.Objects;

/**
 * What a skip decision meant for one directional operation on one pair (D106).
 *
 * @param suppressed whether this operation is skipped for this record
 * @param direction  the direction the decision was asked for — only operations
 *                   in it are affected, and processing in the opposite one on
 *                   an already-existing pair continues unaffected
 * @param incidents  the incidents of rules that could not be evaluated at all,
 *                   carried on so the platform's incident surface receives them
 */
public record SkipGateOutcome(
        boolean suppressed, Direction direction, List<MappingOutcome.Incident> incidents) {

    public SkipGateOutcome {
        Objects.requireNonNull(direction, "direction");
        incidents = List.copyOf(Objects.requireNonNull(incidents, "incidents"));
    }

    /**
     * Whether the pair's persisted snapshot may advance for {@link #direction}.
     *
     * <p>A suppressed operation must not advance it. What was not propagated
     * therefore stays an outstanding change: every later cycle re-detects it
     * and re-offers it, and it reaches the counterpart on the first cycle on
     * which the rule no longer matches — with no operator action and no state
     * transition. That is what closes the half of
     * {@code docs/sync-platform-mapping-examples.md} §9.7 that
     * {@code SKIPPED -> PENDING} does not reach: an update suppressed on a pair
     * that is already {@code SYNCED}, for which no {@code SYNCED -> SKIPPED}
     * transition exists.
     *
     * <p>Advancing it anyway would record as applied a change that never left
     * the platform, and the two sides would stay divergent until the record
     * happened to be edited again. Advancing the snapshot is change-detection's
     * to implement; this is the constraint it implements it under.
     */
    public boolean mayAdvanceSnapshot() {
        return !suppressed;
    }
}
