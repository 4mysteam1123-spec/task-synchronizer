package org.tasksyncronizer.core.comments;

/**
 * Why a carrier row was closed (CMT-2).
 *
 * <p>A closure is an outcome that is <b>fixed</b>: the row stops being work and
 * nothing brings it back. There is one today, and the vocabulary is written out
 * rather than left as free text for the reason every other closed vocabulary in
 * this tree is — a value no reader knows is a state nobody ever acts on.
 *
 * <p><b>A closure is not a deletion.</b> The carrier is a journal: a row deleted
 * here would be taken in again by the next read of that side and carried, which
 * is exactly what the row exists to prevent (CMT-2, the form LINK-28 takes).
 */
public final class CommentClosure {

    /**
     * The comment was not there any more when the tick that was to carry it
     * read the side (CMT-8.3).
     *
     * <p>Nothing is reported: a person deleted a comment before it travelled,
     * and there is no incident in that. What matters is that the row stops
     * being untransferred — otherwise every tick would read the side and find
     * work it can never do.
     */
    public static final String GONE_BEFORE_TRANSFER = "GONE_BEFORE_TRANSFER";

    private CommentClosure() {
    }
}
