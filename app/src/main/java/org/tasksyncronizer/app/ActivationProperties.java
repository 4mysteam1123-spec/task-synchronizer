package org.tasksyncronizer.app;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * Deployment-level settings for activating a flow.
 *
 * <p>Both settings are here rather than in a flow's configuration document on
 * purpose, and for one reason: how often a job takes the flow's advisory lock is
 * a throughput question about this deployment — how many flows share these
 * nodes, how much of their capacity one flow's job may hold — and not something
 * an analyst authoring a mapping has an opinion about. Every interval a flow's
 * own configuration <em>does</em> declare is read from there instead
 * ({@code deferredWork.sweepInterval}); what is not allowed is an interval
 * invented at the activation site, which would be a setting nobody can find.
 *
 * <p><b>Deployment-wide, not per flow</b>, and that is a known limitation rather
 * than an oversight: a flow that must be gentle with its external system and one
 * that must drain fast cannot both be satisfied by one number. Moving either to
 * the flow means first deciding whose question it answers, an analyst's or an
 * operator's — the answer decides where it lives.
 *
 * @param initialLoadInterval how often each activated flow runs one bounded
 *                            batch of its backfill (D36)
 * @param pollMergeInterval   how often each activated flow runs one steady-state
 *                            poll cycle (D60, CD-13). Fixed: the engine does not
 *                            adapt it to observed load or change volume in v1,
 *                            and the one adaptive deviation anywhere in change
 *                            detection is the initial load's rate-limit backoff
 *                            (D61), which belongs to that capability. Set from
 *                            the strictest propagation target among the flows
 *                            these nodes serve — a flow declares that target
 *                            (N7) but no lever, and observability compares the
 *                            two
 * @param reconciliationInterval how often each flow that declares the transfer
 *                            of deletions reconciles its sides against its pairs
 *                            (D22, DEL-6). A day by default, which is the rhythm
 *                            D75 assumes — and D75's consequence is the reason
 *                            this number is worth reading twice: deletions are
 *                            observed at this rhythm while field changes are
 *                            observed at the poll interval's, so a deletion is
 *                            an order of magnitude likelier to meet an
 *                            independent edit on the other side. A longer
 *                            interval widens that window; a shorter one spends
 *                            the external systems' capacity on enumerating
 *                            identifiers. Neither shows up as an alarm at the
 *                            moment it is chosen
 * @param attachmentInterval  how often each flow that declares the transfer of
 *                            attachments looks for bytes to carry (LINK-31).
 *                            The deployment's for the same reason as the three
 *                            above it: it answers "how much are these nodes
 *                            willing to move, and how often do they take a
 *                            flow's lock to find out", not anything about what
 *                            a flow synchronizes
 * @param commentInterval     how often each flow that declares the transfer of
 *                            comments looks for comments to carry (CMT-4). The
 *                            same default as the attachment job's, and the
 *                            same reason it is the deployment's: a look is an
 *                            external call per pair-side, so this answers how
 *                            hard these nodes read somebody's systems
 */
@ConfigurationProperties("tasksyncronizer.activation")
record ActivationProperties(
        @DefaultValue("PT1M") Duration initialLoadInterval,
        @DefaultValue("PT1M") Duration pollMergeInterval,
        @DefaultValue("PT24H") Duration reconciliationInterval,
        @DefaultValue("PT5M") Duration attachmentInterval,
        @DefaultValue("PT5M") Duration commentInterval) {
}
