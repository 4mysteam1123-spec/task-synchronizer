package org.tasksyncronizer.core.attachments;

/**
 * Why a carrier row is closed — an outcome that no retry changes (LINK-30.6).
 *
 * <p>The constants exist rather than the literals because a row is <b>reopened
 * by its reason</b>: a limit an operator raises brings back exactly the rows
 * that limit closed, and a second spelling of the word anywhere would leave a
 * set of them behind for good, silently.
 *
 * <p>Not to be confused with a <em>blocked</em> transfer, which is not written
 * on a row at all: that is read off an open incident (LINK-33), because a
 * second record of it drifts from the first without a word.
 */
public final class AttachmentClosure {

    /** Larger than the limit this deployment declared; the file will not get smaller. */
    public static final String TOO_LARGE = "TOO_LARGE";

    /**
     * The content is gone and the record no longer names the reference — the
     * attachment was detached, and this row was hashed before it was
     * (LINK-30.5).
     *
     * <p>The unhashed form of the same event withdraws the row outright, which a
     * hashed one may not: a hash is evidence the content <em>was</em> on that
     * side, and a row deleted with one lets the anti-join carry the file back
     * from the opposite side, on every tick (LINK-28.5). So the row stays, with
     * its hash still suppressing that return, and is closed instead — nothing is
     * owed, nothing is dangling and nobody has anywhere to go, so no incident is
     * raised and the pair is not cut out of the transfer.
     *
     * <p>A row closed this way does <b>not</b> come back when the size limit is
     * raised: what it is closed on has nothing to do with a size.
     */
    public static final String CONTENT_GONE = "CONTENT_GONE";

    private AttachmentClosure() {
    }
}
