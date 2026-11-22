package org.tasksyncronizer.core.initialload;

/**
 * How a creation tells the pair which record it just created — called by the
 * creator the moment the external system returns an id, and never later.
 *
 * <p>The callback exists because of what sits between the {@code create} call
 * and the end of a creation: where the source keeps a history, every revision
 * after the first is applied as its own {@code update} (D84), and a creation
 * that returned the id only at the end of that would leave the pair naming no
 * counterpart for the whole replay. An interruption in that window used to be
 * unrecoverable — the resume pass has a counterpart id to update and finds
 * none, while matching sees a pair and never reads the record again — so the id
 * is recorded as soon as it exists, before anything is applied on top of it
 * (D86).
 */
@FunctionalInterface
public interface CounterpartRecorder {

    /** Records {@code externalId} as the counterpart of the record being created. */
    void created(String externalId);

    /** For a call that owns no pair — a test, or a creation run for its writes alone. */
    static CounterpartRecorder ignoring() {
        return externalId -> { };
    }
}
