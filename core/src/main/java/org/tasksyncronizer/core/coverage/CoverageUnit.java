package org.tasksyncronizer.core.coverage;

import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.Objects;
import java.util.UUID;

/**
 * What one enumeration is about: a flow's selection, one of its two sides, and
 * the scope that side is declared under (COV-15).
 *
 * <p>The same addressable level the backfill's cursor, the poll's watermark and
 * the reconciliation pass are keyed by (D78) — and the side is in the key for
 * the reason it is in theirs: a flow reads both of its systems (F17), and
 * coverage is wanted of both. One enumeration reads one side.
 */
public record CoverageUnit(UUID flowId, String selection, SideLabel side, String scope) {

    public CoverageUnit {
        Objects.requireNonNull(flowId, "flowId");
        Objects.requireNonNull(selection, "selection");
        Objects.requireNonNull(side, "side");
        Objects.requireNonNull(scope, "scope");
    }
}
