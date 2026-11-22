package org.tasksyncronizer.core.conflictresolution;

import org.jooq.DSLContext;
import org.jooq.Record3;
import org.jooq.impl.DSL;
import org.slf4j.Logger;

import java.util.Collection;
import java.util.Objects;
import java.util.UUID;

import static org.tasksyncronizer.core.jooq.tables.DiscardedValue.DISCARDED_VALUE;
import static org.tasksyncronizer.core.jooq.tables.Flow.FLOW;

/**
 * The one {@code WARN} the frequency of master resolutions gets (OCC-2, D73, N9).
 *
 * <p><b>Written by the tick that confirmed an event, and only when the field's
 * count over the window is then above the declared threshold.</b> The view is
 * computed on read and logs nothing, and a crossing noticed only by whoever opens
 * the screen is not an alert. A line per event above the threshold is bounded by
 * the number of events and needs no "already warned" state; a line on every tick
 * while it stays above would break the rule that a quiet tick writes nothing above
 * {@code DEBUG}.
 *
 * <p><b>The count is the database's</b> — {@code master_field_events}, the same
 * function {@code v_flow_health} reads — so the line and the column cannot name
 * two numbers for one field. No incident, no stop, no metric (nothing would
 * collect one), and no value: the line names the flow, the field, the count and
 * the threshold.
 */
final class MasterAlertWarning {

    private MasterAlertWarning() {
    }

    /** After events of these fields of one flow were confirmed. */
    static void afterConfirmed(DSLContext dsl, Logger log, UUID flowId, Collection<String> fields) {
        Objects.requireNonNull(dsl, "dsl");
        for (String field : fields) {
            Record3<Long, Integer, String> row = dsl.fetchOne(DSL.select(
                            DSL.field("master_field_events({0}, {1})", Long.class,
                                    DSL.val(flowId), DSL.val(field)),
                            DSL.field("master_alert_events_per_field({0})", Integer.class, FLOW.CONFIG),
                            DSL.field("{0} -> 'master' -> 'alert' ->> 'window'", String.class, FLOW.CONFIG))
                    .from(FLOW)
                    .where(FLOW.ID.eq(flowId)));
            if (row == null || row.value2() == null || row.value1() == null
                    || row.value1() <= row.value2()) {
                continue;
            }
            log.warn("Master's word has outweighed edits of field '{}' {} times within {} in flow {},"
                            + " above the declared threshold of {} per field (OCC-2, D73). The flow"
                            + " keeps running; the two systems' people disagree about this field.",
                    field, row.value1(), row.value3(), flowId, row.value2());
        }
    }

    /** After a link pass confirmed a master's win on these fields of one pair. */
    static void afterConfirmedOnPair(DSLContext dsl, Logger log, UUID pairId, Collection<String> fields) {
        UUID flowId = dsl.select(DISCARDED_VALUE.FLOW_ID)
                .from(DISCARDED_VALUE)
                .where(DISCARDED_VALUE.PAIR_ID.eq(pairId))
                .limit(1)
                .fetchOne(DISCARDED_VALUE.FLOW_ID);
        if (flowId != null) {
            afterConfirmed(dsl, log, flowId, fields);
        }
    }
}
