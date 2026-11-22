package org.tasksyncronizer.core.conflictresolution;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.jooq.impl.DSL;
import org.tasksyncronizer.core.changeapplication.DiscardedValue;

import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.Objects;
import java.util.UUID;

import static org.tasksyncronizer.core.jooq.tables.DiscardedValue.DISCARDED_VALUE;

/**
 * The one writer of the journal of what a declared master destroyed (D52,
 * CR-8).
 *
 * <p><b>One writer, and the surface that shows it is not a second one.</b>
 * The console that displays a discarded value belongs to
 * {@code conflict-console}; the line is the one {@code operator-console} drew
 * for incidents — the producer puts the store in and keeps it, the surface reads
 * it ({@code DiscardedValueRead}, OCC-1).
 *
 * <p><b>A writer and nothing else, deliberately.</b> The read lives with the
 * surface that has a caller for it, and the counts D73 asks for are
 * {@code v_flow_health}'s and the runbook's SQL, which
 * {@code RunbookCountQueriesRunTest} holds to one number. A count beside them
 * here would be a third statement of "confirmed rows only" and "a carried
 * deletion is one event and not twenty", free to part company with the other two
 * without a single failure.
 *
 * <p>Takes the {@link DSLContext} it is handed and holds none of its own, like
 * every other writer on a job's path: that context is the connection holding
 * the flow's advisory lock (D34).
 */
public final class DiscardedValueRepository {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final Clock clock;

    public DiscardedValueRepository(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Writes the row for a value that is about to be overwritten — in a unit of
     * work of its own, and before the external write (CR-8.2).
     *
     * <p><b>Its own commit, and that is the whole point.</b> Put in the same
     * commit as the snapshot advance it would look cheaper and would not heal
     * itself: after a crash between the external write and that commit the
     * receiving side already carries master's value, both sides agree, the
     * comparison reads converged, the snapshot catches up — and the row would
     * never appear at all. The price is one extra commit per event whose
     * frequency is itself declared an anomaly (D73).
     *
     * <p>Idempotent on its own address, because the tick that wrote it may be
     * replayed by the retry tiers before the write that follows it went
     * through: the same decision taken again at the same instant is the same
     * row, not a second one.
     *
     * @return whether a row was written — false where the same row was already
     *         there
     */
    public boolean record(DSLContext dsl, DiscardedValue discarded) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(discarded, "discarded");
        return dsl.transactionResult(configuration -> DSL.using(configuration)
                .insertInto(DISCARDED_VALUE)
                .set(DISCARDED_VALUE.FLOW_ID, discarded.flowId())
                .set(DISCARDED_VALUE.SELECTION, discarded.selection())
                .set(DISCARDED_VALUE.PAIR_ID, discarded.pairId())
                .set(DISCARDED_VALUE.CANON_FIELD, discarded.canonField())
                .set(DISCARDED_VALUE.AT, atUtc(discarded.at()))
                .set(DISCARDED_VALUE.VALUE, toJsonb(discarded.value()))
                .set(DISCARDED_VALUE.KIND, discarded.kind().name())
                // A row written already confirmed has no external write behind
                // it at all (a stopped batch, RR-6.1), so its confirmation is
                // its own moment and there is nothing later to stamp it with.
                .set(DISCARDED_VALUE.CONFIRMED_AT,
                        discarded.confirmed() ? atUtc(discarded.at()) : null)
                .onConflictDoNothing()
                .execute()) > 0;
    }

    /**
     * Marks the rows whose external write went through (CR-8.2).
     *
     * <p>Called with the caller's own unit of work — the one that advances the
     * pair's snapshot — so that "the field is settled" and "the value it
     * replaced is on the books" cannot come apart.
     *
     * <p><b>Stamped with the moment of the confirmation and not with the moment
     * of the decision.</b> The two columns answer different questions — V35
     * words {@code confirmed_at} as "when the write into the external system was
     * confirmed" — and written with {@code at} they would be equal on every
     * confirmed row, so the interval between deciding and confirming, which is
     * what a slow or a replayed write shows up as, would always read zero. The
     * decision's own moment stays in {@code at}, where it is part of the key.
     *
     * <p>A row already confirmed keeps its moment: a write replayed by the retry
     * tiers is not a second confirmation of the same event.
     *
     * @return how many rows this confirmed
     */
    public int confirm(DSLContext dsl, Collection<DiscardedValue> discarded) {
        Objects.requireNonNull(dsl, "dsl");
        OffsetDateTime confirmedAt = atUtc(clock.instant());
        int confirmed = 0;
        for (DiscardedValue row : discarded) {
            confirmed += dsl.update(DISCARDED_VALUE)
                    .set(DISCARDED_VALUE.CONFIRMED_AT, confirmedAt)
                    .where(DISCARDED_VALUE.FLOW_ID.eq(row.flowId()))
                    .and(DISCARDED_VALUE.SELECTION.eq(row.selection()))
                    .and(DISCARDED_VALUE.PAIR_ID.eq(row.pairId()))
                    .and(DISCARDED_VALUE.CANON_FIELD.eq(row.canonField()))
                    .and(DISCARDED_VALUE.AT.eq(atUtc(row.at())))
                    .and(DISCARDED_VALUE.CONFIRMED_AT.isNull())
                    .execute();
        }
        return confirmed;
    }

    /**
     * Confirms the master resolutions still outstanding on these fields of a
     * pair — for a write that was decided by one tick and carried by a later
     * pass (LINK-14, CR-8.2).
     *
     * <p>Addressed by pair and field rather than by the row, because the pass
     * that writes a link does not hold the decision: the carrier row is the
     * operation, and the journal row was written beside it by the applier. Every
     * unconfirmed resolution of the field is confirmed, because the write that
     * went through overwrote whatever each of them recorded as the slave's.
     *
     * @return how many rows this confirmed
     */
    public int confirmOutstanding(DSLContext dsl, UUID pairId, Collection<String> fields) {
        Objects.requireNonNull(dsl, "dsl");
        if (fields.isEmpty()) {
            return 0;
        }
        return dsl.update(DISCARDED_VALUE)
                .set(DISCARDED_VALUE.CONFIRMED_AT, atUtc(clock.instant()))
                .where(DISCARDED_VALUE.PAIR_ID.eq(pairId))
                .and(DISCARDED_VALUE.CANON_FIELD.in(fields))
                // An operator's side taken on a link travels the same carrier and
                // the same pass as master's win, so it is confirmed by it too
                // (DEC-2, CR-8.2).
                .and(DISCARDED_VALUE.KIND.in(DiscardedValue.Kind.MASTER_RESOLUTION.name(),
                        DiscardedValue.Kind.OPERATOR_CHOICE.name()))
                .and(DISCARDED_VALUE.CONFIRMED_AT.isNull())
                .execute();
    }

    private static JSONB toJsonb(JsonNode value) {
        if (value == null) {
            return null;
        }
        try {
            return JSONB.valueOf(MAPPER.writeValueAsString(value));
        } catch (JsonProcessingException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static OffsetDateTime atUtc(Instant at) {
        return at.atOffset(ZoneOffset.UTC);
    }
}
