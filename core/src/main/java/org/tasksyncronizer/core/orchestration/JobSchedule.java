package org.tasksyncronizer.core.orchestration;

import java.time.Instant;
import java.util.Objects;

/**
 * One flow job as the scheduler holds it: when it is next due, and how its
 * recent runs went.
 *
 * <p>The failures are here because nothing else can say them (#90). A tick that
 * fails every interval moves no watermark, and neither does a source with
 * nothing new — so on every surface built from the platform's own tables the
 * two read the same, and the only place the difference is recorded is the
 * scheduler's row. Read through its API, like the schedule itself, and never
 * out of its table.
 *
 * @param nextExecution  when the job is next due
 * @param failuresInARow how many of its most recent runs failed, in a row; zero
 *                       once one succeeds
 * @param lastFailureAt  when a run of it last failed, or {@code null} if none
 *                       ever has. Not cleared by a success — read it beside
 *                       {@code failuresInARow}
 */
public record JobSchedule(Instant nextExecution, int failuresInARow, Instant lastFailureAt) {

    public JobSchedule {
        Objects.requireNonNull(nextExecution, "nextExecution");
    }
}
