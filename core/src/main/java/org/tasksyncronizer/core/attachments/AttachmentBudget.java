package org.tasksyncronizer.core.attachments;

/**
 * How much one tick of the attachment job will move before leaving the rest to
 * the next (LINK-9.7).
 *
 * <p><b>Checked between attachments, never inside one.</b> A budget that cut a
 * transfer off half way would make an attachment larger than the budget
 * impossible to carry <em>ever</em>: every tick would start it, stop at the
 * same place, and leave no progress, no incident and no line in the log — an
 * endless loop nothing reports, which is the poisoned pill LINK-3 and APL-9
 * guard against, only silent. So a transfer that has begun runs to its end and
 * the budget goes negative.
 *
 * <p>The consequence has to be stated rather than derived: a deployment that
 * declares no size limit (LINK-30.7) is bounded by <b>the largest single file
 * anyone attaches</b>, not by this. The budget limits how many attachments a
 * tick begins; it limits nothing about how big any one of them is.
 *
 * <p><b>Not divided between the flow's selections</b>, and the absence is
 * deliberate. {@code CD-5} shares a poll cycle's record budget out because its
 * unit of work is a {@code (selection, side)} and a side changing faster than
 * the whole budget would consume it every cycle, starving every other. Here the
 * unit of work is a carrier row, the rows are interleaved by {@code pair_id},
 * and no selection can crowd another out. A division copied across by analogy
 * would be a mechanism with no problem to solve, and the next reader would take
 * it for the answer to one.
 *
 * @param attachments how many attachments one tick may begin
 * @param bytes       how many bytes one tick may move before stopping between
 *                    two attachments
 */
public record AttachmentBudget(int attachments, long bytes) {

    /** What a deployment that says nothing gets. */
    public static final AttachmentBudget DEFAULTS = new AttachmentBudget(50, 512L * 1024 * 1024);

    public AttachmentBudget {
        if (attachments <= 0) {
            throw new IllegalArgumentException("attachments must be positive: " + attachments);
        }
        if (bytes <= 0) {
            throw new IllegalArgumentException("bytes must be positive: " + bytes);
        }
    }

    /** A spend of one tick, which is what the job carries down its loop. */
    public Spend spend() {
        return new Spend();
    }

    /** What one tick has used so far. Not thread-safe, and never shared: one tick, one thread. */
    public final class Spend {

        private int attachmentsBegun;
        private long bytesMoved;

        /**
         * Whether another attachment may be <em>begun</em> — asked between two
         * transfers and never during one.
         */
        public boolean mayBeginAnother() {
            return attachmentsBegun < attachments && bytesMoved < bytes;
        }

        /** Records one finished transfer, however far over the budget it went. */
        public void moved(long transferred) {
            attachmentsBegun++;
            bytesMoved += transferred;
        }

        /** Records an attachment that was begun and moved nothing — a refusal, a limit. */
        public void begunAndAbandoned() {
            attachmentsBegun++;
        }
    }
}
