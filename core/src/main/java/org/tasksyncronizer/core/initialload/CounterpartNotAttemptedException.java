package org.tasksyncronizer.core.initialload;

import java.util.Objects;

/**
 * A creation that failed before anything was written to the target system.
 *
 * <p>The distinction this type carries is the one a reserved pair cannot make
 * on its own. A pair in {@code PENDING} naming no counterpart means "a
 * counterpart may exist under an id nothing here knows", which is reported as
 * {@code CREATE_UNCONFIRMED} and never retried — the contract offers no way to
 * ask the target system what it created. That answer is only correct when the
 * {@code create} call was actually made: a rate-limit rejection, an open
 * circuit (D19), or a source that could not be read at all leaves nothing
 * behind, and reporting it as an unlocatable entity would tell an operator to
 * hunt for a record that does not exist while the source record is never
 * loaded again.
 *
 * <p>So a creator raises this for every failure up to and including the
 * building of the draft, and never once the {@code create} call has been
 * issued. Its cause is rethrown to the batch, whose retry tiers (D35) treat it
 * like any other connector failure.
 */
public class CounterpartNotAttemptedException extends RuntimeException {

    public CounterpartNotAttemptedException(String message, Throwable cause) {
        super(message, Objects.requireNonNull(cause, "cause"));
    }
}
