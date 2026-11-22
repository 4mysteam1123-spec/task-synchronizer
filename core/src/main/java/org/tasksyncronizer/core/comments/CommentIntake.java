package org.tasksyncronizer.core.comments;

import com.fasterxml.jackson.databind.JsonNode;
import org.jooq.DSLContext;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.UUID;

/**
 * Where the platform learns that a record <b>may</b> have comments (CMT-7), and
 * that it is there at all (CMT-8.6).
 *
 * <p>The poll tick, having read a record, asks the connector
 * {@link Connector#commentPresence} — a pure call over the answer it already
 * holds — and marks that pair-side for a look unless the answer is a positive
 * {@code NONE}. It runs under the lock the calling tick already holds, and
 * marks the side the record was read from and no other.
 *
 * <p><b>Called by the poll tick itself, for every paired record it delivers</b>
 * — not by an applier. Whether a change is carried to a pair is a question about
 * the pair's state (APL-10) and, for a replayed history, about how the replay
 * ended (RR-7); whether its comments are owed is not (CMT-8). Asked behind
 * either gate, a pair a divergence holds today would have its comments marked
 * by nobody, and the watermark would be past the record by the time an operator
 * settled it.
 *
 * <p><b>The backfill deliberately does not call this</b>, and the absence is
 * the design rather than an omission. A pair the load creates has never been
 * looked at, and a pair-side that has never been looked at is work anyway
 * (CMT-8) — so a mark there would be a second path to an answer the first path
 * already gives, and the two would part company silently the first time either
 * changed. It is also what makes turning the transfer on over existing pairs
 * carry their history at all.
 *
 * <p>What a mark does <b>not</b> say is «something changed». A counter counts
 * live comments — TFS' goes down on a deletion, measured — so one added while
 * another is removed leaves it exactly where it was. The question this answers
 * is «are there any», and the job finds out what they are by reading.
 */
public interface CommentIntake {

    /**
     * Records that a tick delivered this record: marks its pair-side for a look
     * if the record says it may have comments, and ends a «there is no such
     * record» standing on it whatever the record says — if this flow carries
     * comments at all.
     *
     * @param lockedContext the calling tick's context — the connection holding
     *                      the flow's advisory lock (D34)
     * @param document      this flow's stored document; a flow that declares no
     *                      transfer is marked for nothing, so it pays neither a
     *                      row nor a read
     * @param selection     the selection the record was read under, which with
     *                      the side and the record's identifier names its pair
     * @param connector     the connector of {@code side} — asked, never
     *                      consulted for anything else: the answer is computed
     *                      from {@code entity} with no call of any kind
     */
    void delivered(
            DSLContext lockedContext,
            UUID flowId,
            JsonNode document,
            String selection,
            SideLabel side,
            Connector connector,
            ExternalEntity entity);

    /**
     * An intake that marks nothing — for a deployment that does not carry
     * comments, and for a test asserting on something else.
     *
     * <p>Marking nothing is a supported shape: a flow that declares no transfer
     * gets no comment job either (CMT-4), so nothing is later found missing.
     * What is <em>not</em> supported is a deployment whose flows declare the
     * transfer and whose intake is this one — every pair-side would then be
     * «never looked at» for ever, and the job would read all of them on every
     * tick.
     */
    static CommentIntake none() {
        return (lockedContext, flowId, document, selection, side, connector, entity) -> {
            // Nothing carries comments here.
        };
    }
}
