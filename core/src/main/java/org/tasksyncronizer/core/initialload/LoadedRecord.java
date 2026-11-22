package org.tasksyncronizer.core.initialload;

import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.Objects;
import java.util.UUID;

/**
 * One record the backfill read, with the three facts that locate it: whose flow
 * it belongs to, which selection it is, and which side of that flow it came
 * from.
 *
 * <p>The side travels with the record because everything downstream of here is
 * directional — a record read from the external side is matched against the own
 * side and vice versa — and re-deriving it from the flow's own-system
 * designation at each step is how two steps end up disagreeing (D79, D106).
 */
public record LoadedRecord(UUID flowId, String selection, SideLabel side, ExternalEntity entity) {

    public LoadedRecord {
        Objects.requireNonNull(flowId, "flowId");
        Objects.requireNonNull(selection, "selection");
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(entity, "entity");
    }
}
