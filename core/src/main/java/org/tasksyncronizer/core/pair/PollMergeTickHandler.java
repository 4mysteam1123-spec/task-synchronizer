package org.tasksyncronizer.core.pair;

import org.jooq.DSLContext;
import org.tasksyncronizer.core.orchestration.FlowJobHandler;

import java.util.Objects;
import java.util.UUID;

/**
 * The handler that holds a flow's advisory lock for its poll/merge tick
 * ({@code POLL_MERGE_TICK}), discharging the confirmation orchestration
 * deferred for that job kind (D34).
 *
 * <p>It owns no polling and no merge logic of its own. Detecting changes,
 * merging them and advancing snapshots belong to change-detection, which
 * supplies the {@link PollMergeCycleBody} this class runs; what belongs here is
 * the pair-state work the tick performs around it, and the guarantee that all
 * of it travels the one {@link DSLContext} the scheduler handed the handler.
 *
 * <p>Re-evaluating this flow's {@code SKIPPED} pairs after a rule edit (D69)
 * is <em>not</em> done here, though {@link PairLifecycle#skippedPairsToReevaluate}
 * and {@link SkipGate#reevaluate} are what does it. That sweep needs each
 * pair's record to decide anything, and reading records is the cycle body's;
 * change-detection therefore runs it, and this capability supplies the two
 * halves it runs it with.
 *
 * <p>Resumption runs <em>after</em> the cycle body, which is what makes a
 * dependency that appeared inside this flow's own tick take effect in that same
 * tick rather than waiting for the next one (D28). A dependency recorded by
 * another flow's job is applied by the next tick of this flow, because that job
 * holds the wrong flow's lock and must not write these rows at all.
 */
public final class PollMergeTickHandler implements FlowJobHandler {

    /** A tick with no cycle body deployed — the state work alone. */
    private static final PollMergeCycleBody NO_CYCLE_BODY = (flowId, lockedContext) -> { };

    private final PairLifecycle lifecycle;
    private final PollMergeCycleBody cycleBody;

    public PollMergeTickHandler(PairLifecycle lifecycle) {
        this(lifecycle, NO_CYCLE_BODY);
    }

    public PollMergeTickHandler(PairLifecycle lifecycle, PollMergeCycleBody cycleBody) {
        this.lifecycle = Objects.requireNonNull(lifecycle, "lifecycle");
        this.cycleBody = Objects.requireNonNull(cycleBody, "cycleBody");
    }

    @Override
    public void run(UUID flowId, DSLContext lockedContext) {
        cycleBody.run(flowId, lockedContext);
        lifecycle.resumeReadyPairs(lockedContext, flowId);
    }
}
