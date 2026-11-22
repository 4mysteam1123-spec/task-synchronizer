package org.tasksyncronizer.app;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.tasksyncronizer.core.initialload.InitialLoadBatchBudget;

import java.time.Duration;

/**
 * How much one batch of a backfill does before giving the flow's advisory lock
 * back (D34, §7.7) — this deployment's answer, short of how often a batch runs.
 *
 * <p><b>Here and not as a constant.</b> It was one until #88: a deployment that
 * had to read a fragile external system gently had no way to shrink a batch
 * short of rebuilding the artifact, while every neighbouring budget —
 * {@code tasksyncronizer.deletions.reads}, {@code .coverage.records},
 * {@code .comments.pair-sides} — was already a property. Not in a flow's
 * document either, for the reason {@link ActivationProperties} gives: how long
 * a job holds a flow's lock is a question about these nodes, and one number
 * serves every flow they run.
 *
 * <p><b>Why the interval is not here.</b> {@code
 * tasksyncronizer.activation.initial-load-interval} is read where a flow is
 * activated, because it is the rhythm a job kind is scheduled at; these three
 * are read where the batch runs, the same split {@link DeletionsProperties}
 * makes.
 *
 * @param records   the most records one batch reads before stopping
 * @param time      the longest one batch keeps the flow's lock, checked between
 *                  pages — a batch never abandons a page it has already read
 * @param revisions the most revisions one entity's replay applies before
 *                  yielding to the resume pass of a later batch (D84, D86). One
 *                  budget with the other two rather than a setting of its own:
 *                  a replay bounded more loosely than the batch it runs in
 *                  would hold the lock past the batch's deadline
 */
@ConfigurationProperties("tasksyncronizer.initial-load")
record InitialLoadProperties(
        @DefaultValue("500") int records,
        @DefaultValue("PT2M") Duration time,
        @DefaultValue("200") int revisions) {

    /** Refuses, at startup, a budget under which a load could never finish. */
    InitialLoadBatchBudget budget() {
        return InitialLoadBatchBudget.of(records, time, revisions);
    }
}
