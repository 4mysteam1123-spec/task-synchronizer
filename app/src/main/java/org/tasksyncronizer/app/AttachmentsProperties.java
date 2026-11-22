package org.tasksyncronizer.app;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * What this deployment decides about carrying attachment bytes, short of how
 * often the job runs (LINK-30, LINK-31).
 *
 * <p><b>Here and not in a flow's document.</b> Both numbers answer questions
 * about these nodes — how much of their own disk one transfer may occupy, and
 * how much one tick will move — rather than anything about what a flow
 * synchronizes, which is the same border CD-13 draws for the poll interval.
 * A flow's section declares the transfer and nothing else.
 *
 * <p><b>The size limit defaults to unlimited, and the consequence is stated
 * rather than softened</b> (LINK-30.7): where no limit is set, nothing is cut
 * off by size at all, and this node is bounded by the largest single file
 * anybody attaches — not by the budget, which bounds how many attachments a
 * tick begins and nothing about how big any one of them is. A finite default
 * would be a number the platform invented, and the first operator with project
 * documentation running to two hundred megabytes would meet it as incidents
 * about healthy files.
 *
 * @param maxSizeBytes  the largest single attachment this deployment will spill
 *                      onto its disk; negative means no limit
 * @param budgetCount   how many attachments one tick may begin
 * @param budgetBytes   how many bytes one tick may move before stopping
 *                      <em>between</em> two attachments — never inside one
 */
@ConfigurationProperties("tasksyncronizer.attachments")
record AttachmentsProperties(
        @DefaultValue("-1") long maxSizeBytes,
        @DefaultValue("50") int budgetCount,
        @DefaultValue("536870912") long budgetBytes) {
}
