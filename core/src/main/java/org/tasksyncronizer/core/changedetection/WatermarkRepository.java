package org.tasksyncronizer.core.changedetection;

import org.jooq.DSLContext;
import org.jooq.Record;
import org.jooq.impl.DSL;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static org.tasksyncronizer.core.jooq.tables.Watermark.WATERMARK;

/**
 * Reads and advances {@code watermark} — the cursor a flow's steady-state
 * polling resumes from after a restart, a node handoff, or simply the next tick
 * (D41).
 *
 * <p>Takes the {@link DSLContext} it is handed and holds none of its own, for
 * the reason every writer of a flow's rows does: the context a
 * {@link org.tasksyncronizer.core.orchestration.FlowJobHandler} is given is the
 * connection holding that flow's advisory lock, and a write issued over any
 * other connection is outside it (D34).
 */
public final class WatermarkRepository {

    /**
     * Where this side's polling of this selection has got to, or empty if no
     * cycle has yet observed a record on it.
     *
     * <p>Per side because a flow reads both of its systems, and the two move at
     * their own rates (D78).
     */
    public Optional<Watermark> find(
            DSLContext dsl, UUID flowId, String selection, SideLabel side, String scope) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.select(WATERMARK.FLOW_ID, WATERMARK.SELECTION, WATERMARK.SIDE, WATERMARK.SCOPE,
                        WATERMARK.SCOPE_DESCRIPTOR, WATERMARK.WATERMARK_, WATERMARK.ADVANCED_AT)
                .from(WATERMARK)
                .where(WATERMARK.FLOW_ID.eq(flowId))
                .and(WATERMARK.SELECTION.eq(selection))
                .and(WATERMARK.SIDE.eq(side.name()))
                .and(WATERMARK.SCOPE.eq(scope))
                .fetchOptional()
                .map(WatermarkRepository::toWatermark);
    }

    /**
     * Records the high-water mark the cycle that just committed observed —
     * after its whole batch succeeded, and never before (D41).
     *
     * <p><b>Monotonic in the database, not by the caller's care.</b> The stored
     * value only ever moves forward: a write carrying an earlier instant leaves
     * the row where it was. This is not a race guard — two nodes cannot both
     * hold this flow's lock — it is the ordinary case. The overlap window (D4,
     * D38) has every cycle re-read records older than the watermark, so a cycle
     * that turns up nothing new observes a maximum {@code updated_at}
     * <em>below</em> the stored value; writing it would walk the cursor
     * backwards by Δ per cycle and widen the query window without bound.
     *
     * <p>An upsert rather than an insert-or-update decided by a prior read: a
     * flow's first cycle and its ten-thousandth are the same write, and a cycle
     * that had to know which it was would have a first-cycle path exercised once
     * per flow and never again.
     *
     * <p>The scope arrives as a {@link ScopeDescriptor} rather than as its
     * fingerprint, so that it cannot be swapped with the {@code scope} beside
     * it. The two are different things wearing one word — {@code scope} is the
     * scope's <em>name</em> (F16), the descriptor is what that name resolved to
     * — and as two strings they would be interchangeable to the compiler:
     * writing the name where the fingerprint belongs makes every later
     * comparison find the declared scope changed and re-read that side from the
     * beginning, forever, with nothing raising.
     *
     * @param observed   the greatest {@code updated_at} the batch carried (D37)
     * @param advancedAt the caller's clock, for the operator reading the row —
     *                   written whether or not {@code observed} moved the value,
     *                   because "this flow is polling and finding nothing" is
     *                   exactly what it is there to distinguish
     */
    public void advance(
            DSLContext dsl,
            UUID flowId,
            String selection,
            SideLabel side,
            String scope,
            ScopeDescriptor descriptor,
            Instant observed,
            Instant advancedAt) {

        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(descriptor, "descriptor");
        Objects.requireNonNull(observed, "observed");
        Objects.requireNonNull(advancedAt, "advancedAt");
        String scopeDescriptor = descriptor.fingerprint();

        dsl.insertInto(WATERMARK)
                .set(WATERMARK.FLOW_ID, flowId)
                .set(WATERMARK.SELECTION, selection)
                .set(WATERMARK.SIDE, side.name())
                .set(WATERMARK.SCOPE, scope)
                .set(WATERMARK.SCOPE_DESCRIPTOR, scopeDescriptor)
                .set(WATERMARK.WATERMARK_, at(observed))
                .set(WATERMARK.ADVANCED_AT, at(advancedAt))
                .onConflict(WATERMARK.FLOW_ID, WATERMARK.SELECTION, WATERMARK.SIDE, WATERMARK.SCOPE)
                .doUpdate()
                .set(WATERMARK.SCOPE_DESCRIPTOR, scopeDescriptor)
                .set(WATERMARK.WATERMARK_,
                        DSL.greatest(WATERMARK.WATERMARK_, DSL.val(at(observed))))
                .set(WATERMARK.ADVANCED_AT, at(advancedAt))
                .execute();
    }

    /**
     * Records that a cycle ran and observed nothing, moving no bound.
     *
     * <p>The other half of {@link #advance}, and the reason
     * {@code advanced_at} is a column rather than something derived from the
     * watermark. A source that is simply quiet gives a cycle nothing to derive a
     * watermark from — the overlap window re-delivers records at or below the
     * stored value, and a selection whose records have all been deleted or moved
     * out of scope returns an empty listing every cycle — so a row whose
     * {@code advanced_at} froze at the last non-empty cycle reads exactly like a
     * flow that stopped polling days ago. Those are the two readings this column
     * exists to keep apart, so the quiet cycle is the case it must be written
     * in.
     *
     * <p>An update and never an insert. A row's presence means "a cycle has
     * observed something on this side", which is what {@link #forget} deletes
     * rather than zeroes and what an operator reads {@code advanced_at} against;
     * a side that has never observed anything therefore has no row to touch, and
     * this quietly updates none.
     */
    public void touch(
            DSLContext dsl,
            UUID flowId,
            String selection,
            SideLabel side,
            String scope,
            Instant advancedAt) {

        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(advancedAt, "advancedAt");
        dsl.update(WATERMARK)
                .set(WATERMARK.ADVANCED_AT, at(advancedAt))
                .where(WATERMARK.FLOW_ID.eq(flowId))
                .and(WATERMARK.SELECTION.eq(selection))
                .and(WATERMARK.SIDE.eq(side.name()))
                .and(WATERMARK.SCOPE.eq(scope))
                .execute();
    }

    /**
     * Winds every cursor of one flow back to a bound an operator named (APL-7).
     *
     * <p><b>The one path that moves a watermark backwards, and it is separate
     * from {@link #advance} on purpose.</b> That one is monotonic in the
     * database rather than by its caller's care, and it stays that way: a
     * single method taking whichever instant it was handed would make
     * monotonicity — the property that keeps the overlap window from walking
     * the cursor back by Δ every quiet cycle — a matter of which argument
     * somebody passed.
     *
     * <p><b>Anti-monotonic, symmetrically.</b> A bound <em>later</em> than a
     * stored value leaves that row alone: winding a cursor forward would step
     * over every record between the two and lose it for good, which is the
     * opposite of what a rewind is for. So the write is
     * {@code least(stored, bound)} and a flow whose cursors are all already
     * behind the bound reports nothing moved.
     *
     * <p>Whole-flow rather than per (selection, side, scope): the window that
     * has to be re-read is the one the flow ran in, and a rewind of one side
     * would leave the other reading from a cursor the operator did not choose.
     *
     * <p>No insert. A side that has never observed anything has no row, and a
     * row written here would claim a cycle had — the same reading
     * {@link #touch} and {@link #forget} keep intact.
     *
     * @param advancedAt the applying tick's clock — the row did move, and an
     *                   operator reading {@code advanced_at} against a row that
     *                   silently changed value would be reading the wrong thing
     * @return how many cursors actually moved, for the journal entry that says
     *         what the decision did
     */
    public int rewind(DSLContext dsl, UUID flowId, Instant bound, Instant advancedAt) {
        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(bound, "bound");
        Objects.requireNonNull(advancedAt, "advancedAt");

        return dsl.update(WATERMARK)
                .set(WATERMARK.WATERMARK_, DSL.val(at(bound)))
                .set(WATERMARK.ADVANCED_AT, at(advancedAt))
                .where(WATERMARK.FLOW_ID.eq(flowId))
                .and(WATERMARK.WATERMARK_.gt(at(bound)))
                .execute();
    }

    /**
     * Forgets where this side's polling had got to, so it resumes from the
     * beginning of time.
     *
     * <p>The one deletion of a {@code watermark} row there is, and it exists for
     * one situation: the scope this flow declares for that side is no longer the
     * one this watermark was polled under (CD-2.3). A lower bound is only
     * meaningful against the listing that produced it — carried into a
     * differently filtered one it excludes every newly covered record that
     * changed before it, permanently — so the honest answer to an edited scope
     * is to re-enumerate. Re-enumerating is safe: processing is idempotent
     * (D4), and a record whose pair already exists is recognized rather than
     * created a second time.
     *
     * <p>Deleted rather than set to the epoch, so that a row's presence keeps
     * meaning "a cycle has observed something here" — the reading
     * {@code advanced_at} is interpreted against.
     *
     * <p><b>Not the operator's rewind.</b> That is {@link #rewind}, which moves
     * a bound and keeps the row; this one drops the row because the enumeration
     * that produced it no longer exists. Neither is something the platform does
     * to itself: a cursor that moves backwards without the operator knowing is
     * indistinguishable from a lost cursor, which is why the rewind arrives as
     * a named decision with a bound and a recorded reason (APL-7) rather than
     * as a lever.
     */
    public void forget(DSLContext dsl, UUID flowId, String selection, SideLabel side, String scope) {
        Objects.requireNonNull(dsl, "dsl");
        dsl.deleteFrom(WATERMARK)
                .where(WATERMARK.FLOW_ID.eq(flowId))
                .and(WATERMARK.SELECTION.eq(selection))
                .and(WATERMARK.SIDE.eq(side.name()))
                .and(WATERMARK.SCOPE.eq(scope))
                .execute();
    }

    private static OffsetDateTime at(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    private static Watermark toWatermark(Record row) {
        return new Watermark(
                row.get(WATERMARK.FLOW_ID),
                row.get(WATERMARK.SELECTION),
                SideLabel.valueOf(row.get(WATERMARK.SIDE)),
                row.get(WATERMARK.SCOPE),
                row.get(WATERMARK.SCOPE_DESCRIPTOR),
                row.get(WATERMARK.WATERMARK_).toInstant(),
                row.get(WATERMARK.ADVANCED_AT).toInstant());
    }
}
