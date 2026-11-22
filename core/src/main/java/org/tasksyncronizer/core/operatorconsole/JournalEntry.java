package org.tasksyncronizer.core.operatorconsole;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One entry of the operator journal, as it reads back (OPS-12).
 *
 * @param actor  the single account the surface has (D128), or null where the
 *               platform acted on its own and there was no person. Not an audit
 *               trail and it does not pretend to be one: there are no roles, a
 *               second credential may not be added to the core on the precedent
 *               of the first, and a self-declared name in a field that looks
 *               like an audit is worse than an empty one — people would cite it
 * @param reason why, where there is a why: the cause of a platform stop above
 *               all. Platform-generated text; an external system's response body
 *               no more belongs here than in a cause detail (D91)
 */
public record JournalEntry(
        UUID id, UUID flowId, Instant at, JournalAction action, String actor, String reason) {

    public JournalEntry {
        Objects.requireNonNull(flowId, "flowId");
        Objects.requireNonNull(at, "at");
        Objects.requireNonNull(action, "action");
    }

    /** Whether this is something a person did, as against something that happened. */
    public boolean byAPerson() {
        return actor != null;
    }
}
