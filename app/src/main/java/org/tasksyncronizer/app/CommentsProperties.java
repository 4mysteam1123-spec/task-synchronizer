package org.tasksyncronizer.app;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.ZoneId;

/**
 * What this deployment decides about carrying comments, short of how often the
 * job runs (CMT-4, CMT-5, CMT-8).
 *
 * <p><b>Here and not in a flow's document.</b> Every value answers a question
 * about these nodes rather than about what a flow synchronizes — the same
 * border CD-13 draws for the poll interval. A flow's section declares the
 * transfer and its attribution, and nothing else.
 *
 * <p><b>The first pass after a flow turns the transfer on is a call per
 * pair-side of that flow</b> (CMT-7): a pair-side nobody has looked at is always
 * work, which is how the history travels. {@code pairSides} is what spreads
 * that pass over time; it does not make it cheaper.
 *
 * @param pairSides how many pair-sides one tick will look at — each look is one
 *                  external call
 * @param writes    how many comments one tick will write, checked between
 *                  comments; what is left is picked up by the next tick
 * @param timeZone  the zone an attribution header renders its time in, named in
 *                  the text itself. A property of the organization these nodes
 *                  serve, and read once per copy: changing it changes future
 *                  copies and never rewrites one that stands
 */
@ConfigurationProperties("tasksyncronizer.comments")
record CommentsProperties(
        @DefaultValue("50") int pairSides,
        @DefaultValue("200") int writes,
        @DefaultValue("UTC") ZoneId timeZone) {
}
