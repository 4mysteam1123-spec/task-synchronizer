package org.tasksyncronizer.core.connector;

/**
 * What a record the platform has <b>already read</b> says about having comments
 * (CMT-6, CMT-7).
 *
 * <p>Answered without an external call, out of the payload the poll tick holds
 * in its hand — which is the whole point of the question: a tick that had to
 * ask the system would be paying a call per record to find out whether a second
 * call is worth making.
 *
 * <p><b>Three values, and the third is not an evasion.</b> «I cannot tell from
 * this» and «there are none» send the comment job in opposite directions, and
 * folding them together is a silent loss: sferaTasks' paged projection carries
 * no {@code comments} key at all — measured — so a connector answering
 * {@link #NONE} there would have the platform conclude that no record of that
 * side ever has a comment.
 */
public enum CommentPresence {

    /**
     * This record has no comments, and the system's answer says so positively —
     * TFS' {@code System.CommentCount} of zero.
     *
     * <p>The one value that saves a call, so it is the one a connector may not
     * guess at.
     */
    NONE,

    /** This record has at least one comment. */
    PRESENT,

    /**
     * This answer does not say. The pair-side is marked for a look, and the
     * comment job finds out by reading.
     */
    UNKNOWN
}
