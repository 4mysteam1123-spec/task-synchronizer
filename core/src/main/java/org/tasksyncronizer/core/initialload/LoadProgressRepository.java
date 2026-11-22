package org.tasksyncronizer.core.initialload;

import org.jooq.DSLContext;
import org.jooq.Record;
import org.tasksyncronizer.core.connector.PageCursor;
import org.tasksyncronizer.core.connector.ScopeDescriptor;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static org.tasksyncronizer.core.jooq.tables.LoadProgress.LOAD_PROGRESS;

/**
 * Reads and writes {@code load_progress} — the cursor that makes a
 * million-record backfill survive a restart or a node handoff (D36).
 *
 * <p>Takes the {@link DSLContext} it is handed and holds none of its own, for
 * the reason every writer of a flow's rows does: the context a
 * {@link org.tasksyncronizer.core.orchestration.FlowJobHandler} is given is the
 * connection holding that flow's advisory lock, and a write issued over any
 * other connection is outside it (D34).
 */
public final class LoadProgressRepository {

    /**
     * How far one side's pass over this selection has got, or empty if it
     * never started.
     *
     * <p>Per side because a flow reads both of its systems: the source side to
     * load it, the counterpart side to index it for matching.
     */
    public Optional<LoadProgress> find(
            DSLContext dsl, UUID flowId, String selection, SideLabel side, String scope) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.select(LOAD_PROGRESS.FLOW_ID, LOAD_PROGRESS.SELECTION, LOAD_PROGRESS.SIDE,
                        LOAD_PROGRESS.SCOPE, LOAD_PROGRESS.SCOPE_DESCRIPTOR, LOAD_PROGRESS.PAGE_CURSOR)
                .from(LOAD_PROGRESS)
                .where(LOAD_PROGRESS.FLOW_ID.eq(flowId))
                .and(LOAD_PROGRESS.SELECTION.eq(selection))
                .and(LOAD_PROGRESS.SIDE.eq(side.name()))
                .and(LOAD_PROGRESS.SCOPE.eq(scope))
                .fetchOptional()
                .map(LoadProgressRepository::toProgress);
    }

    /**
     * Whether this side's pass over this selection has read its last page.
     *
     * <p>A row with no cursor is a pass that drained; no row at all is a pass
     * that never started, which reading as "start from the beginning" is what
     * keeps a backfilled flow from reloading itself on every tick.
     *
     * <p>Here rather than at each caller. The batch handler branches on it and
     * so does the completion answer, and the two reading a cursor row
     * differently is the sort of disagreement that shows up as a flow reported
     * backfilled while its own job is still loading it — the more so with the
     * keying correction {@code load_progress} still owes.
     */
    public boolean drained(DSLContext dsl, UUID flowId, String selection, SideLabel side, String scope) {
        return find(dsl, flowId, selection, side, scope)
                .map(recorded -> recorded.cursor().isEmpty())
                .orElse(false);
    }

    /**
     * Whether this side's pass has read its last page <em>under the scope the
     * flow declares now</em>.
     *
     * <p>What a gate that lets another job in after the backfill asks. A row
     * minted under a scope the flow no longer declares belongs to an enumeration
     * that no longer exists: its empty cursor says the old listing was read
     * through, not the new one. Read as drained, it opened steady-state polling
     * the moment a filter was edited, and the poll — re-reading the side under
     * its own forgotten watermark — created everything the new scope added in
     * one tick under its own budget, before the backfill's batch budget ever
     * applied (stand run E2E-20260929-1, Н-2).
     */
    public boolean drainedUnder(
            DSLContext dsl, UUID flowId, String selection, SideLabel side, String scope,
            ScopeDescriptor declared) {
        Objects.requireNonNull(declared, "declared");
        String fingerprint = declared.fingerprint();
        return find(dsl, flowId, selection, side, scope)
                .map(recorded -> recorded.cursor().isEmpty()
                        && recorded.scopeDescriptor().equals(fingerprint))
                .orElse(false);
    }

    /**
     * Records where the batch that just committed left off.
     *
     * <p>An upsert rather than an insert-or-update decided by a prior read: the
     * first batch of a load and its thousandth are the same write, and a load
     * that had to know which it was would have a first-batch path exercised
     * once per flow and never again.
     *
     * <p>The scope arrives as a {@link ScopeDescriptor} rather than as its
     * fingerprint, so that it cannot be swapped with the {@code scope} beside
     * it. The two are different things wearing one word — {@code scope} is the
     * scope's <em>name</em> (F16), the descriptor is what that name resolved to
     * — and as two strings they were interchangeable to the compiler: writing
     * the name where the fingerprint belongs makes every later comparison in
     * {@code InitialLoadBatchHandler} find the declared scope changed and
     * re-read that side from the beginning, forever, with nothing raising.
     * Today one call site passes a constant name and cannot get it wrong; with
     * {@code multi-scope} both become runtime strings.
     */
    public void commit(
            DSLContext dsl,
            UUID flowId,
            String selection,
            SideLabel side,
            String scope,
            ScopeDescriptor descriptor,
            Optional<PageCursor> cursor) {

        commit(dsl, flowId, selection, side, scope, descriptor, cursor, 0, 0);
    }

    /**
     * The same, carrying what this page read and wrote (OPS-14).
     *
     * <p>Accumulated in the row rather than counted in the process, because the
     * deployment is multi-node (N11): an operator opening the screen on a node
     * that is not running this load would see zeros on a backfill that is
     * plainly moving, and restarting the node that <em>is</em> running it would
     * zero them mid-load. The row already moves on every page, under the flow's
     * advisory lock, so this is the same write rather than another one.
     *
     * <p>Added to whatever is there, never assigned: a page is one instalment of
     * a pass that spans many batches and, after an interruption, many processes.
     */
    public void commit(
            DSLContext dsl,
            UUID flowId,
            String selection,
            SideLabel side,
            String scope,
            ScopeDescriptor descriptor,
            Optional<PageCursor> cursor,
            long recordsRead,
            long recordsWritten) {

        Objects.requireNonNull(dsl, "dsl");
        Objects.requireNonNull(cursor, "cursor");
        Objects.requireNonNull(descriptor, "descriptor");
        String scopeDescriptor = descriptor.fingerprint();
        String value = cursor.map(PageCursor::value).orElse(null);

        dsl.insertInto(LOAD_PROGRESS)
                .set(LOAD_PROGRESS.FLOW_ID, flowId)
                .set(LOAD_PROGRESS.SELECTION, selection)
                .set(LOAD_PROGRESS.SIDE, side.name())
                .set(LOAD_PROGRESS.SCOPE, scope)
                .set(LOAD_PROGRESS.SCOPE_DESCRIPTOR, scopeDescriptor)
                .set(LOAD_PROGRESS.PAGE_CURSOR, value)
                .set(LOAD_PROGRESS.RECORDS_READ, recordsRead)
                .set(LOAD_PROGRESS.RECORDS_WRITTEN, recordsWritten)
                .onConflict(LOAD_PROGRESS.FLOW_ID, LOAD_PROGRESS.SELECTION,
                        LOAD_PROGRESS.SIDE, LOAD_PROGRESS.SCOPE)
                .doUpdate()
                .set(LOAD_PROGRESS.SCOPE_DESCRIPTOR, scopeDescriptor)
                .set(LOAD_PROGRESS.PAGE_CURSOR, value)
                .set(LOAD_PROGRESS.RECORDS_READ, LOAD_PROGRESS.RECORDS_READ.plus(recordsRead))
                .set(LOAD_PROGRESS.RECORDS_WRITTEN, LOAD_PROGRESS.RECORDS_WRITTEN.plus(recordsWritten))
                .execute();
    }

    /**
     * Forgets where a pass had got to, so that side starts again from the
     * beginning.
     *
     * <p>The one deletion of a {@code load_progress} row there is, and it exists
     * for one situation: the scope this flow declares for that side is no longer
     * the one this cursor was minted under. A cursor is only meaningful against
     * the listing that produced it — an offset into a differently filtered list
     * addresses different records, and a keyset anchor skips everything newly
     * covered that sorts before it — so the honest answer to an edited scope
     * is to re-enumerate, not to resume. Re-enumerating is safe: a record whose
     * pair already exists is matched, not created a second time.
     *
     * <p>Deleted rather than reset to "no cursor", which
     * {@link #drained(DSLContext, UUID, String, SideLabel, String)} reads as a
     * pass that has read its last page.
     */
    public void forget(DSLContext dsl, UUID flowId, String selection, SideLabel side, String scope) {
        Objects.requireNonNull(dsl, "dsl");
        dsl.deleteFrom(LOAD_PROGRESS)
                .where(LOAD_PROGRESS.FLOW_ID.eq(flowId))
                .and(LOAD_PROGRESS.SELECTION.eq(selection))
                .and(LOAD_PROGRESS.SIDE.eq(side.name()))
                .and(LOAD_PROGRESS.SCOPE.eq(scope))
                .execute();
    }

    private static LoadProgress toProgress(Record row) {
        return new LoadProgress(
                row.get(LOAD_PROGRESS.FLOW_ID),
                row.get(LOAD_PROGRESS.SELECTION),
                SideLabel.valueOf(row.get(LOAD_PROGRESS.SIDE)),
                row.get(LOAD_PROGRESS.SCOPE),
                row.get(LOAD_PROGRESS.SCOPE_DESCRIPTOR),
                Optional.ofNullable(row.get(LOAD_PROGRESS.PAGE_CURSOR)).map(PageCursor::new));
    }
}
