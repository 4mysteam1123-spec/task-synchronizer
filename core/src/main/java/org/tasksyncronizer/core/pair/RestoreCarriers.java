package org.tasksyncronizer.core.pair;

import org.jooq.DSLContext;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.Objects;
import java.util.UUID;

import static org.tasksyncronizer.core.jooq.Tables.ATTACHMENT_REF;
import static org.tasksyncronizer.core.jooq.Tables.COMMENT_REF;
import static org.tasksyncronizer.core.jooq.Tables.LINK_ATTACHMENT;
import static org.tasksyncronizer.core.jooq.Tables.REVISION_REPLAY_PROGRESS;

/**
 * What other capabilities keep about a pair and must not outlive its rebinding
 * for a restore (RST-4, D152) — written here, as part of the rebinding's unit of
 * work, because the carriers are one fact with the pair's row: a pair rebound
 * with its carriers intact reads to the attachment job as a new record that
 * already holds everything (LINK-28), and to the comment job as a side that was
 * looked at.
 *
 * <p>Deletes rather than closes. A carrier row is a journal of what stands on a
 * side (LINK-28, CMT-2), and on the lost side nothing stands any more; kept and
 * marked closed, it would still be what the anti-join reads.
 */
final class RestoreCarriers {

    /**
     * Clears what the pair carried about {@code lost} and about its own
     * history.
     *
     * @param lostId the number the lost side had, whose replay progress goes
     *               with it
     * @param survivingId the number the surviving side has: its progress goes
     *               too, because the new record is created from its current state
     *               and never by replaying it (IL-23), and a steady-state anchor
     *               is set afresh from its newest revision (RR-2)
     */
    void clear(DSLContext dsl, EntityPair pair, SideLabel lost, String lostId, String survivingId) {
        Objects.requireNonNull(dsl, "dsl");
        UUID pairId = pair.id();
        dsl.deleteFrom(REVISION_REPLAY_PROGRESS)
                .where(REVISION_REPLAY_PROGRESS.FLOW_ID.eq(pair.identity().flowId()))
                .and(REVISION_REPLAY_PROGRESS.SELECTION.eq(pair.identity().selection()))
                .and(REVISION_REPLAY_PROGRESS.EXTERNAL_ID.in(lostId, survivingId))
                .execute();
        dsl.deleteFrom(ATTACHMENT_REF)
                .where(ATTACHMENT_REF.PAIR_ID.eq(pairId))
                .and(ATTACHMENT_REF.SIDE.eq(lost.name()))
                .execute();
        // The cascade on origin_id (V33) takes with these the rows of the copies
        // standing on the surviving side of originals that are lost. Those
        // comments are then unknown to the carrier and are taken in again as
        // originals, travelling back with a second attribution header — the
        // honest statement of where the text came from (RST-8.2, D147).
        // comment_scan stays: the side was looked at, and what it holds is
        // untransferred again rather than unseen.
        dsl.deleteFrom(COMMENT_REF)
                .where(COMMENT_REF.PAIR_ID.eq(pairId))
                .and(COMMENT_REF.SIDE.eq(lost.name()))
                .execute();
        // The pair's outgoing links are decided afresh by the creation's second
        // pass (D29, D31); an open row left here would be written blind, and it
        // would collide with the row the creation records (one open row per pair
        // and origin, V29).
        dsl.deleteFrom(LINK_ATTACHMENT)
                .where(LINK_ATTACHMENT.PAIR_ID.eq(pairId))
                .and(LINK_ATTACHMENT.ATTACHED_AT.isNull())
                .execute();
    }
}
