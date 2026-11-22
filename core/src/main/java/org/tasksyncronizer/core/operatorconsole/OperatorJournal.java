package org.tasksyncronizer.core.operatorconsole;

import org.jooq.DSLContext;

import java.util.List;
import java.util.UUID;

/**
 * The append-only record of what happened to a flow and who did it (D72,
 * OPS-12).
 *
 * <p>A port, because the two kinds of writer sit on opposite sides of the flow
 * lock: the surface writes an operator's action on a pooled connection holding
 * no lock, and a job writes a platform stop on the connection holding one. Both
 * pass their own {@link DSLContext} for that reason.
 *
 * <p>Deliberately not {@code operation_log} and not the document history.
 * {@code operation_log} is the merge journal and belongs to
 * {@code conflict-console}; the document history is a document store, and D127
 * left state transitions and the acting account out of it on the ground that
 * this journal owns them.
 */
public interface OperatorJournal {

    /** Records one entry. The id and the clock are the implementation's. */
    void record(DSLContext dsl, UUID flowId, JournalAction action, String actor, String reason);

    /** One flow's entries, newest first. */
    List<JournalEntry> of(DSLContext dsl, UUID flowId, int limit);

    /** For a context with no journal: nothing recorded, and nothing read back. */
    static OperatorJournal none() {
        return new OperatorJournal() {

            @Override
            public void record(
                    DSLContext dsl, UUID flowId, JournalAction action, String actor, String reason) {
                // Nothing to write to.
            }

            @Override
            public List<JournalEntry> of(DSLContext dsl, UUID flowId, int limit) {
                return List.of();
            }
        };
    }
}
