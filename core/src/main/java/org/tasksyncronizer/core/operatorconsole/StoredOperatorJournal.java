package org.tasksyncronizer.core.operatorconsole;

import org.jooq.DSLContext;
import org.jooq.Record;

import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import static org.tasksyncronizer.core.jooq.tables.OperatorJournal.OPERATOR_JOURNAL;

/** {@link OperatorJournal} over {@code operator_journal}. */
public final class StoredOperatorJournal implements OperatorJournal {

    private final Clock clock;

    public StoredOperatorJournal(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public void record(
            DSLContext dsl, UUID flowId, JournalAction action, String actor, String reason) {

        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(action, "action");
        dsl.insertInto(OPERATOR_JOURNAL)
                .set(OPERATOR_JOURNAL.ID, UUID.randomUUID())
                .set(OPERATOR_JOURNAL.FLOW_ID, flowId)
                .set(OPERATOR_JOURNAL.AT, clock.instant().atOffset(ZoneOffset.UTC))
                .set(OPERATOR_JOURNAL.ACTION, action.name())
                .set(OPERATOR_JOURNAL.ACTOR, actor)
                .set(OPERATOR_JOURNAL.REASON, reason)
                .execute();
    }

    @Override
    public List<JournalEntry> of(DSLContext dsl, UUID flowId, int limit) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.select(OPERATOR_JOURNAL.fields())
                .from(OPERATOR_JOURNAL)
                .where(OPERATOR_JOURNAL.FLOW_ID.eq(flowId))
                .orderBy(OPERATOR_JOURNAL.AT.desc(), OPERATOR_JOURNAL.ID.desc())
                .limit(limit)
                .fetch(StoredOperatorJournal::toEntry);
    }

    private static JournalEntry toEntry(Record row) {
        return new JournalEntry(
                row.get(OPERATOR_JOURNAL.ID),
                row.get(OPERATOR_JOURNAL.FLOW_ID),
                row.get(OPERATOR_JOURNAL.AT).toInstant(),
                JournalAction.valueOf(row.get(OPERATOR_JOURNAL.ACTION)),
                row.get(OPERATOR_JOURNAL.ACTOR),
                row.get(OPERATOR_JOURNAL.REASON));
    }
}
