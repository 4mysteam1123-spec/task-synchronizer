package org.tasksyncronizer.core.coverage;

import org.jooq.DSLContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tasksyncronizer.core.flowadmin.RunningCoveragePass;
import org.tasksyncronizer.core.flowadmin.RunningCoveragePasses;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Answers the save path what holds a flow's document, spending both of the
 * releases on the way (COV-13, FAPI-3.5).
 *
 * <p><b>The TTL is spent here, where the question is actually asked.</b> There
 * is no job to sweep it — this capability schedules nothing, deliberately
 * (COV-2) — and the one moment the answer matters is the moment somebody
 * presses Save. Swept anywhere else, an abandoned enumeration would go on
 * refusing saves until whatever swept it happened to run.
 *
 * <p>The two periods are spent apart on purpose: a finished result is not an
 * abandoned enumeration. It holds no document, it is what an operator came
 * back for, and released by the abandoned-pass TTL it would vanish while they
 * were reading it.
 *
 * <p><b>Over the caller's connection and never over one of its own.</b> The
 * save path asks from inside its own transaction, so a context of this
 * capability's own would take a <em>second</em> connection out of the pool
 * while the asker still holds the first — every concurrent save then holding
 * one and waiting for another, which is a pool exhausted rather than a save
 * refused. What the earlier shape bought — a release that a rolled-back save
 * does not undo — was worth nothing: the release is derived from the clock and
 * from nothing else, so a rollback costs exactly one repetition of two deletes
 * over a table holding one row per unit under enumeration.
 */
public final class CoveragePasses implements RunningCoveragePasses {

    private static final Logger LOG = LoggerFactory.getLogger(CoveragePasses.class);

    private final CoveragePassRepository passes;
    private final CoverageRetention retention;
    private final Clock clock;

    public CoveragePasses(
            CoveragePassRepository passes,
            CoverageRetention retention,
            Clock clock) {

        this.passes = Objects.requireNonNull(passes, "passes");
        this.retention = Objects.requireNonNull(retention, "retention");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * The enumerations of this flow that are still going.
     *
     * <p>Takes the caller's {@link DSLContext} — for the listing and for the
     * sweep alike — because the save path asks inside the transaction that
     * reads the flow's state: read over another connection the answer would be
     * about another moment, and a whole cancellation fits between two moments.
     * The sweep goes the same way for a harder reason, written out on the type.
     */
    @Override
    public List<RunningCoveragePass> of(DSLContext context, UUID flowId) {
        Objects.requireNonNull(context, "context");
        sweep(context);
        return passes.runningPassesOf(context, flowId).stream()
                .map(pass -> new RunningCoveragePass(
                        pass.unit().selection(), pass.unit().side(), pass.startedAt()))
                .toList();
    }

    /** Releases what both periods have run out on, over the caller's own connection. */
    public void sweep(DSLContext context) {
        Objects.requireNonNull(context, "context");
        Instant now = clock.instant();
        int abandoned = passes.releaseAbandoned(context, now.minus(retention.abandonedEnumeration()));
        int expired = passes.releaseExpiredResults(context, now.minus(retention.finishedResult()));
        if (abandoned > 0 || expired > 0) {
            LOG.info("Coverage: {} abandoned enumeration(s) released and {} result(s) expired",
                    abandoned, expired);
        }
    }
}
