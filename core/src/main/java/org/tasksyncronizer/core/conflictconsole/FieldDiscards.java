package org.tasksyncronizer.core.conflictconsole;

import java.util.List;

/**
 * One field's share of a flow's journal over a period (OCC-1).
 *
 * @param rows    how many rows the field has over the whole period — counted by
 *                the database, confirmed or not, and never the length of
 *                {@code entries}, which is cut by the page
 * @param entries the field's rows that fell on the page, newest first
 */
public record FieldDiscards(String canonField, long rows, List<DiscardedEntry> entries) {

    public FieldDiscards {
        entries = List.copyOf(entries);
    }
}
