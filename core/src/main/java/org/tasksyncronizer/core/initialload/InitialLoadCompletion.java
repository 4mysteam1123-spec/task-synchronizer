package org.tasksyncronizer.core.initialload;

import org.jooq.DSLContext;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.links.LinkAttachmentRepository;
import org.tasksyncronizer.core.pair.EntityPairRepository;
import org.tasksyncronizer.core.pair.PairState;

import java.util.Objects;
import java.util.UUID;

/**
 * Whether a selection's initial load is finished.
 *
 * <p>Four questions, not one. The source side having drained means every record
 * was read; it does not mean every record was <em>loaded</em>. An entity whose
 * history is deeper than a batch's revision budget has a counterpart and a pair
 * and is still being created, one batch of revisions at a time (D84, D86). An
 * entity created without its links is not loaded until they are attached (D29,
 * D31). A pair deferred on a record that had not arrived yet is not loaded until
 * that record does (F11). Reporting completion at the cursor alone would hand an
 * operator a flow that looks backfilled while a slice of it is still
 * half-created — and would leave those pairs to a steady-state cycle that may be
 * scheduled far later, or, for an unfinished replay, to a resume pass that only
 * ever runs inside a load batch and so would never run again.
 *
 * <p>Nothing calls this yet, for the same reason nothing schedules the load:
 * flow activation, and the reporting of a flow's state to an operator, are
 * owned by no change. It is the answer that has to exist for those to be
 * written against; the requirement it states is the load's.
 */
public final class InitialLoadCompletion {

    private final LoadProgressRepository progress;
    private final RevisionReplayProgressRepository replayProgress;
    private final LinkAttachmentRepository attachments;
    private final EntityPairRepository pairs;

    public InitialLoadCompletion(
            LoadProgressRepository progress,
            RevisionReplayProgressRepository replayProgress,
            LinkAttachmentRepository attachments,
            EntityPairRepository pairs) {
        this.progress = Objects.requireNonNull(progress, "progress");
        this.replayProgress = Objects.requireNonNull(replayProgress, "replayProgress");
        this.attachments = Objects.requireNonNull(attachments, "attachments");
        this.pairs = Objects.requireNonNull(pairs, "pairs");
    }

    /**
     * @param sourceSide the side the load reads records from, whose cursor is
     *                   the one that says every record has been seen
     */
    public boolean complete(DSLContext dsl, UUID flowId, String selection, SideLabel sourceSide) {
        return progress.drained(dsl, flowId, selection, sourceSide, InitialLoadBatchHandler.DEFAULT_SCOPE)
                && !replayProgress.anyUnfinished(dsl, flowId, selection)
                && attachments.outstanding(dsl, flowId, selection) == 0
                && !pairs.existsByState(dsl, flowId, selection, PairState.DEFERRED)
                && !pairs.existsByState(dsl, flowId, selection, PairState.PENDING);
    }
}
