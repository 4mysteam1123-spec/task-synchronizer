package org.tasksyncronizer.core.conflictconsole;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A flow's journal of destroyed values over a period, grouped by field (OCC-1).
 *
 * @param since     the period's start; the period runs to now
 * @param totalRows every row of the period, counted by the database
 * @param truncated whether the page left rows of the period out — said rather
 *                  than left to be inferred, because a list that stops reads as
 *                  a list that is complete
 * @param fields    the fields the period touched, the one with most rows first
 */
public record FlowDiscards(
        UUID flowId, Instant since, long totalRows, boolean truncated, List<FieldDiscards> fields) {

    public FlowDiscards {
        fields = List.copyOf(fields);
    }
}
