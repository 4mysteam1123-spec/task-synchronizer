package org.tasksyncronizer.core.comments;

import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.UUID;

/**
 * One unit of the comment job's work: a <b>pair-side</b> (CMT-8).
 *
 * <p>A pair-side and not a pair, because the two sides are read for different
 * reasons and one of them may not be read at all: a side the flow cannot write
 * <em>to</em> the opposite of has nothing to give, and its mark is dropped
 * without a read.
 *
 * <p>Not a comment, either. The carrier holds no text (CMT-2), so a comment is
 * only ever in hand within the tick that read it: read the side, take in what
 * is new, write what has not travelled — all in one tick, or not at all.
 *
 * <p>It carries everything the look needs to address both systems and to
 * decide whether it may write, read in the one query that selected it — a pair
 * read again per look is a statement per pair-side under the flow's lock, to
 * learn what that query had already joined.
 *
 * @param idOnSide               how {@code side} addresses this record — what
 *                               {@code listComments} is asked with
 * @param idOnOther              how the opposite side addresses it — what
 *                               {@code addComment} is asked with
 * @param counterpartKnownAbsent whether the opposite side answered «there is no
 *                               such record» and no poll has delivered it since
 *                               (CMT-8.6), so nothing is written there
 */
public record CommentWork(
        UUID pairId,
        String selection,
        SideLabel side,
        String idOnSide,
        String idOnOther,
        boolean counterpartKnownAbsent) {
}
