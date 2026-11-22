package org.tasksyncronizer.core.mapping;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

/**
 * Where a {@code kind: crossFlowLookup} field reads from, and how it joins
 * (D92, D94, D101).
 *
 * <p>One direction only: a value crosses from the source flow into this one and
 * never back. The recalculation interval is declared here but honoured by
 * cross-flow-dependencies' tick (D102), which is why nothing in this capability
 * schedules anything.
 */
public record LookupSource(
        String flow, String selection, String path, MappingExpression joinBy, Duration recalcInterval) {

    public LookupSource {
        Objects.requireNonNull(flow, "flow");
        Objects.requireNonNull(selection, "selection");
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(joinBy, "joinBy");
    }

    public Optional<Duration> recalcIntervalIfDeclared() {
        return Optional.ofNullable(recalcInterval);
    }
}
