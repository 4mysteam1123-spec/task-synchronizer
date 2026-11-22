package org.tasksyncronizer.core.pair;

import org.jooq.DSLContext;
import org.jooq.Record;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static org.tasksyncronizer.core.jooq.Tables.FORMER_EXTERNAL_ID;

/**
 * The journal of former numbers (V42, RST-6): appended to by the rebinding and
 * read by whoever has to know that a pair once named another record.
 *
 * <p><b>Only appended to.</b> There is no update and no delete here, and there
 * must not be one: a restore of the same pair twice adds a row rather than
 * overwriting the first, because the former number is the only thing an
 * operator knows about a record that is gone (RST-6.1), and the pair's cleanup
 * does not take the rows with it (RST-6.2).
 *
 * <p>Every method takes the caller's context: the append is part of the
 * rebinding's unit of work, on the connection holding the flow's lock (D34).
 */
public final class FormerExternalIdRepository {

    /** Appends one row. Package-private: only the rebinding writes the journal. */
    void record(DSLContext dsl, FormerExternalId row) {
        Objects.requireNonNull(dsl, "dsl");
        dsl.insertInto(FORMER_EXTERNAL_ID)
                .set(FORMER_EXTERNAL_ID.ID, UUID.randomUUID())
                .set(FORMER_EXTERNAL_ID.FLOW_ID, row.flowId())
                .set(FORMER_EXTERNAL_ID.SELECTION, row.selection())
                .set(FORMER_EXTERNAL_ID.PAIR_ID, row.pairId())
                .set(FORMER_EXTERNAL_ID.SIDE, row.side().name())
                .set(FORMER_EXTERNAL_ID.EXTERNAL_ID, row.externalId())
                .set(FORMER_EXTERNAL_ID.AT, row.at().atOffset(ZoneOffset.UTC))
                .set(FORMER_EXTERNAL_ID.REASON, row.reason().name())
                .execute();
    }

    /** Every former number of one pair, oldest first — what its card lists (INSP-17). */
    public List<FormerExternalId> ofPair(DSLContext dsl, UUID pairId) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.selectFrom(FORMER_EXTERNAL_ID)
                .where(FORMER_EXTERNAL_ID.PAIR_ID.eq(pairId))
                .orderBy(FORMER_EXTERNAL_ID.AT, FORMER_EXTERNAL_ID.ID)
                .fetch(FormerExternalIdRepository::toRow);
    }

    /**
     * The most recent rebinding of {@code side} of this pair, if there ever was
     * one.
     *
     * <p>What tells the creation path that a pair waiting in {@code PENDING}
     * without a number on {@code side} is to be <em>re</em>-created (IL-23,
     * RST-9.1): a pair loses a number on a side only by being rebound, so a
     * reservation naming nothing there with a row here is a restore, and one
     * without a row is an ordinary creation. Read off the journal rather than a
     * column on the pair, which would be a second statement of the same fact.
     */
    public Optional<FormerExternalId> latestOf(DSLContext dsl, UUID pairId, SideLabel side) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.selectFrom(FORMER_EXTERNAL_ID)
                .where(FORMER_EXTERNAL_ID.PAIR_ID.eq(pairId))
                .and(FORMER_EXTERNAL_ID.SIDE.eq(side.name()))
                .orderBy(FORMER_EXTERNAL_ID.AT.desc(), FORMER_EXTERNAL_ID.ID.desc())
                .limit(1)
                .fetchOptional(FormerExternalIdRepository::toRow);
    }

    /**
     * The rows naming {@code externalId} as a former number, across the whole
     * deployment — the search by a number a record no longer has (INSP-17).
     */
    public List<FormerExternalId> naming(DSLContext dsl, String externalId) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.selectFrom(FORMER_EXTERNAL_ID)
                .where(FORMER_EXTERNAL_ID.EXTERNAL_ID.eq(externalId))
                .orderBy(FORMER_EXTERNAL_ID.AT, FORMER_EXTERNAL_ID.ID)
                .fetch(FormerExternalIdRepository::toRow);
    }

    private static FormerExternalId toRow(Record record) {
        return new FormerExternalId(
                record.get(FORMER_EXTERNAL_ID.FLOW_ID),
                record.get(FORMER_EXTERNAL_ID.SELECTION),
                record.get(FORMER_EXTERNAL_ID.PAIR_ID),
                SideLabel.valueOf(record.get(FORMER_EXTERNAL_ID.SIDE)),
                record.get(FORMER_EXTERNAL_ID.EXTERNAL_ID),
                record.get(FORMER_EXTERNAL_ID.AT).toInstant(),
                RestoreReason.valueOf(record.get(FORMER_EXTERNAL_ID.REASON)));
    }
}
