package org.tasksyncronizer.core.initialload;

import org.jooq.DSLContext;
import org.jooq.Record;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static org.tasksyncronizer.core.jooq.tables.RevisionReplayProgress.REVISION_REPLAY_PROGRESS;

/**
 * Per-entity revision-transfer progress (D86): which revision of an entity's
 * history was last applied to its counterpart, and whether the history has been
 * applied in full.
 *
 * <p>Written after every applied revision rather than at the end of a replay,
 * because the point of the record is what survives an interruption: a replay
 * that recorded only its completion would reapply everything it had already
 * written.
 */
public final class RevisionReplayProgressRepository {

    public Optional<RevisionReplayProgress> find(
            DSLContext dsl, UUID flowId, String selection, String externalId) {

        Objects.requireNonNull(dsl, "dsl");
        return dsl.select(REVISION_REPLAY_PROGRESS.FLOW_ID, REVISION_REPLAY_PROGRESS.SELECTION,
                        REVISION_REPLAY_PROGRESS.EXTERNAL_ID, REVISION_REPLAY_PROGRESS.LAST_APPLIED_REVISION,
                        REVISION_REPLAY_PROGRESS.CREATION_COMPLETE)
                .from(REVISION_REPLAY_PROGRESS)
                .where(REVISION_REPLAY_PROGRESS.FLOW_ID.eq(flowId))
                .and(REVISION_REPLAY_PROGRESS.SELECTION.eq(selection))
                .and(REVISION_REPLAY_PROGRESS.EXTERNAL_ID.eq(externalId))
                .fetchOptional()
                .map(RevisionReplayProgressRepository::toProgress);
    }

    /** Records one applied revision; creation is not complete until it is said to be. */
    public void applied(
            DSLContext dsl, UUID flowId, String selection, String externalId, String revision) {

        anchorAt(dsl, flowId, selection, externalId, revision, false);
    }

    /**
     * Records how far a <em>steady-state</em> replay has carried this entity's
     * history (D109, D112), for {@code revision-replay-steady-state}.
     *
     * <p>Apart from {@link #applied} for one reason, and it is not style: that
     * one writes {@code creation_complete = false} on insert, which is right for
     * a creation in progress and wrong here — a row inserted that way would be
     * picked up by {@link #unfinished} and handed to the resume pass, which
     * would try to finish a creation that finished long ago. On a row that
     * already exists neither method touches the column, so a creation genuinely
     * half-done stays half-done however its anchor moves.
     */
    public void carriedUpTo(
            DSLContext dsl, UUID flowId, String selection, String externalId, String revision) {

        anchorAt(dsl, flowId, selection, externalId, revision, true);
    }

    /**
     * The one upsert both anchors go through, differing only in what a
     * <em>newly inserted</em> row says about the creation.
     *
     * <p>Written once because the conflict target and the column the update
     * touches are one fact about this table: two copies would have to be edited
     * together, and a column added to one of them is invisible to every existing
     * test — both paths write the same row, so nothing compares them.
     *
     * @param creationComplete what a row this call <em>creates</em> records
     *                         about the creation replay; an existing row's
     *                         column is never touched by either caller
     */
    private void anchorAt(
            DSLContext dsl,
            UUID flowId,
            String selection,
            String externalId,
            String revision,
            boolean creationComplete) {

        Objects.requireNonNull(dsl, "dsl");
        dsl.insertInto(REVISION_REPLAY_PROGRESS)
                .set(REVISION_REPLAY_PROGRESS.FLOW_ID, flowId)
                .set(REVISION_REPLAY_PROGRESS.SELECTION, selection)
                .set(REVISION_REPLAY_PROGRESS.EXTERNAL_ID, externalId)
                .set(REVISION_REPLAY_PROGRESS.LAST_APPLIED_REVISION, revision)
                .set(REVISION_REPLAY_PROGRESS.CREATION_COMPLETE, creationComplete)
                .onConflict(REVISION_REPLAY_PROGRESS.FLOW_ID, REVISION_REPLAY_PROGRESS.SELECTION,
                        REVISION_REPLAY_PROGRESS.EXTERNAL_ID)
                .doUpdate()
                .set(REVISION_REPLAY_PROGRESS.LAST_APPLIED_REVISION, revision)
                .execute();
    }

    /**
     * Marks the history that existed at creation as applied in full. The row
     * stays — the steady-state extension reads it (D109, D112).
     */
    public void creationComplete(DSLContext dsl, UUID flowId, String selection, String externalId) {
        Objects.requireNonNull(dsl, "dsl");
        dsl.update(REVISION_REPLAY_PROGRESS)
                .set(REVISION_REPLAY_PROGRESS.CREATION_COMPLETE, true)
                .where(REVISION_REPLAY_PROGRESS.FLOW_ID.eq(flowId))
                .and(REVISION_REPLAY_PROGRESS.SELECTION.eq(selection))
                .and(REVISION_REPLAY_PROGRESS.EXTERNAL_ID.eq(externalId))
                .execute();
    }

    /** The replays an interruption left half-done, oldest first, at most {@code limit}. */
    public List<RevisionReplayProgress> unfinished(DSLContext dsl, UUID flowId, String selection, int limit) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.select(REVISION_REPLAY_PROGRESS.FLOW_ID, REVISION_REPLAY_PROGRESS.SELECTION,
                        REVISION_REPLAY_PROGRESS.EXTERNAL_ID, REVISION_REPLAY_PROGRESS.LAST_APPLIED_REVISION,
                        REVISION_REPLAY_PROGRESS.CREATION_COMPLETE)
                .from(REVISION_REPLAY_PROGRESS)
                .where(REVISION_REPLAY_PROGRESS.FLOW_ID.eq(flowId))
                .and(REVISION_REPLAY_PROGRESS.SELECTION.eq(selection))
                .and(REVISION_REPLAY_PROGRESS.CREATION_COMPLETE.isFalse())
                .orderBy(REVISION_REPLAY_PROGRESS.EXTERNAL_ID)
                .limit(limit)
                .fetch(RevisionReplayProgressRepository::toProgress);
    }

    /**
     * Whether this selection has a replay that has not run out of history
     * yet.
     *
     * <p>The question "is this selection's load finished" cannot be answered
     * without it: an entity whose replay yielded at the batch's revision budget
     * has a pair, a counterpart and a cursor that has drained, and only this
     * row says its creation is not over.
     */
    public boolean anyUnfinished(DSLContext dsl, UUID flowId, String selection) {
        Objects.requireNonNull(dsl, "dsl");
        return dsl.fetchExists(
                dsl.selectOne().from(REVISION_REPLAY_PROGRESS)
                        .where(REVISION_REPLAY_PROGRESS.FLOW_ID.eq(flowId))
                        .and(REVISION_REPLAY_PROGRESS.SELECTION.eq(selection))
                        .and(REVISION_REPLAY_PROGRESS.CREATION_COMPLETE.isFalse()));
    }

    private static RevisionReplayProgress toProgress(Record row) {
        return new RevisionReplayProgress(
                row.get(REVISION_REPLAY_PROGRESS.FLOW_ID),
                row.get(REVISION_REPLAY_PROGRESS.SELECTION),
                row.get(REVISION_REPLAY_PROGRESS.EXTERNAL_ID),
                row.get(REVISION_REPLAY_PROGRESS.LAST_APPLIED_REVISION),
                row.get(REVISION_REPLAY_PROGRESS.CREATION_COMPLETE));
    }
}
