package org.tasksyncronizer.core.conflictresolution;

import java.time.Duration;
import java.util.Objects;

/**
 * The threshold at which master's word outweighing edits of one field becomes a
 * signal (N9, D73, OCC-2): {@code master.alert}.
 *
 * <p><b>Per field, and over a window.</b> The organisational problem D73 means is
 * nearly always one field the two sides agreed on differently, so a sum over the
 * flow would dilute it across every field; and a count over the flow's life only
 * grows, so a threshold on it would be crossed once and for ever.
 *
 * <p>Read by {@code v_flow_health} straight off the document and by the tick that
 * confirms an event, which writes one {@code WARN} when the field's count over
 * the window is above it. It never raises an incident and never stops a flow:
 * D73 calls the growth an organisational problem, not a defect of a record.
 *
 * @param eventsPerField how many events of one field over the window are still
 *                       normal; one more is above the threshold
 */
public record MasterAlert(int eventsPerField, Duration window) {

    public MasterAlert {
        Objects.requireNonNull(window, "window");
    }
}
