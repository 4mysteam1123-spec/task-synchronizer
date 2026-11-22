package org.tasksyncronizer.core.conflictconsole;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.UUID;

/**
 * One row of the journal of what the platform destroyed, as an operator is shown
 * it (OCC-1, D52, CR-8).
 *
 * @param kind        {@code MASTER_RESOLUTION}, {@code MASTER_DELETION} or
 *                    {@code REPLAY_STOPPED} — V35's closed list, handed on by
 *                    name so that a kind added there reaches the screen rather
 *                    than failing a {@code valueOf} here
 * @param value       the canonical value destroyed, or {@code null} where
 *                    nothing was: a stopped batch (RR-6.1), or a side that had
 *                    removed the field (CR-16.1)
 * @param confirmedAt when the external write behind the row went through, or
 *                    {@code null} — a decision taken whose write nothing
 *                    confirmed (CR-8.2), which must not read as a value lost
 * @param pairExists  whether the pair still has a row: the journal outlives the
 *                    pair (CR-8.3), and a link to a card that does not exist is
 *                    a link to "no such pair"
 */
public record DiscardedEntry(
        UUID pairId,
        String selection,
        String canonField,
        Instant at,
        String kind,
        JsonNode value,
        Instant confirmedAt,
        boolean pairExists) {

    /**
     * Whether the write this row preceded is known to have gone through.
     *
     * <p>Named for Jackson explicitly: a record method that is not a component
     * and has no {@code is}/{@code get} prefix is not a property, so without the
     * annotation the answer carried no {@code confirmed} at all and the shell,
     * which reads that key, showed every row as unconfirmed (CR-8.2).
     */
    @JsonProperty("confirmed")
    public boolean confirmed() {
        return confirmedAt != null;
    }
}
