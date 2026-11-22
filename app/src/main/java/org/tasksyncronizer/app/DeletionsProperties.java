package org.tasksyncronizer.app;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * What this deployment decides about the reconciliation pass, short of how often
 * it runs (DEL-2, DEL-6).
 *
 * <p><b>Here and not in a flow's document, and not as constants either.</b>
 * DEL-6.1 refuses a document that declares any of these <em>by name</em>, so an
 * operator who needs a gentler budget against a fragile external system, or a
 * longer window in which a deleted record is still recognizable, has nowhere
 * else to say so. Left on {@code ReconciliationSettings.DEFAULTS}, the three
 * were settings only in the prose that described them.
 *
 * <p><b>Why the interval is not here.</b> {@code
 * tasksyncronizer.activation.reconciliation-interval} is read where a flow is
 * <em>activated</em>, because it is the rhythm a job kind is scheduled at, and
 * moving it would rename a property a deployment may already set. These three
 * are read where the pass <em>runs</em> and are of no interest to activation.
 *
 * @param reads             the most identifiers one tick reads, shared out
 *                          between the (selection, side) pairs it reconciles. It
 *                          bounds the enumeration and the addressed reads that
 *                          confirm candidates alike
 * @param time              the longest one tick keeps the flow's advisory lock,
 *                          checked between pages — a tick never abandons a page
 *                          it has already read
 * @param tombstoneRetention how long a pair whose record is gone from both sides
 *                          stays queryable before its row is cleaned up (D23).
 *                          A window of <em>recognizability</em>: while the
 *                          tombstone stands a record that comes back is
 *                          recognized as a restoration, and once the row is gone
 *                          the ordinary creation path makes a second counterpart
 *                          for it, silently (F17, F13)
 */
@ConfigurationProperties("tasksyncronizer.deletions")
record DeletionsProperties(
        @DefaultValue("500") int reads,
        @DefaultValue("PT2M") Duration time,
        @DefaultValue("P30D") Duration tombstoneRetention) {
}
