package org.tasksyncronizer.core.comments;

import com.fasterxml.jackson.databind.JsonNode;
import org.jooq.DSLContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tasksyncronizer.core.connector.CommentPresence;
import org.tasksyncronizer.core.connector.Connector;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.time.Clock;
import java.util.Objects;
import java.util.UUID;

/**
 * The one implementation of {@link CommentIntake}, called by the poll tick
 * (CMT-7).
 *
 * <p>{@link CommentPresence#NONE} is the one answer that writes no mark, and it
 * is the one answer a connector may not reach for when its own payload does not
 * say: {@code UNKNOWN} costs a look, {@code NONE} costs a comment nobody ever
 * carries. It still ends «there is no such record» (CMT-8.6): a record the poll
 * delivered is there, whatever it says about its comments.
 */
public final class StoredCommentIntake implements CommentIntake {

    private static final Logger LOG = LoggerFactory.getLogger(StoredCommentIntake.class);

    private final CommentScanRepository scans;
    private final Clock clock;

    public StoredCommentIntake(CommentScanRepository scans, Clock clock) {
        this.scans = Objects.requireNonNull(scans, "scans");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public void delivered(
            DSLContext lockedContext,
            UUID flowId,
            JsonNode document,
            String selection,
            SideLabel side,
            Connector connector,
            ExternalEntity entity) {

        Objects.requireNonNull(lockedContext, "lockedContext");
        Objects.requireNonNull(side, "side");
        if (!CommentSettings.from(document).transferComments()) {
            return;
        }
        if (entity == null) {
            return;
        }
        boolean mayHaveComments = connector.commentPresence(entity) != CommentPresence.NONE;
        scans.delivered(lockedContext, flowId, selection, side, entity.id(), mayHaveComments, clock.instant());
        // The side and the record, never what any comment says: a comment's
        // text is business data and is not logged at any level.
        LOG.debug("Flow {} selection {} side {}: record {} delivered{}", flowId, selection, side,
                entity.id(), mayHaveComments ? " and marked for a comment look" : "");
    }
}
