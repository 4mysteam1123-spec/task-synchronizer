package org.tasksyncronizer.core.initialload;

import org.jooq.DSLContext;

import java.util.UUID;

/**
 * Creates the counterpart of a source record that has none, returning the id
 * the external system created it under.
 *
 * <p>A port because creation is a capability of its own: mapping the record
 * into a draft through the flow's {@code write} expressions, replaying the
 * source's revision history when the connector offers one (D84), and deferring
 * when a link names an entity that has not been loaded yet (F11). What matching
 * owns is only the decision that a counterpart is needed.
 *
 * <p>Called <em>after</em> the pair naming the source record has been written,
 * so an interruption cannot leave an entity in the target system that no pair
 * names.
 */
@FunctionalInterface
public interface CounterpartCreator {

    /**
     * @param pairId   the reserved pair this creation belongs to — what an
     *                 incident raised on the way names, so that a mapping that
     *                 cannot be resolved reaches the operator attached to the
     *                 record it is about rather than to the flow at large
     *                 (OPS-2, OPS-3)
     * @param recorder called with the created id the moment the external system
     *                 returns it — before any further revision is applied on top
     *                 of it, so that an interruption mid-replay leaves a pair
     *                 that names its counterpart and can be resumed (D86)
     * @return the id the counterpart was created under, the canonical state that
     *         was applied to it, and whether the creation ran to the end of the
     *         source's history
     * @throws CounterpartNotAttemptedException if the creation failed before
     *         anything was written to the target system — the one failure the
     *         caller may treat as "this record was not created", and so retry
     */
    CreatedCounterpart create(
            LoadedRecord record, UUID pairId, CounterpartRecorder recorder, DSLContext lockedContext);

    /**
     * The same creation, from the source record's <em>current</em> state and
     * without replaying its history — what a restore asks for (IL-23, D77): the
     * history of a re-created record is not restorable, and replayed as edits on
     * the new record it would show a continuity that is not there.
     *
     * <p>The default is {@link #create}, which is right for every creator that
     * replays nothing anyway; a creator that replays overrides it.
     */
    default CreatedCounterpart createFromCurrentState(
            LoadedRecord record, UUID pairId, CounterpartRecorder recorder, DSLContext lockedContext) {
        return create(record, pairId, recorder, lockedContext);
    }

    /**
     * Refuses, naming what is missing. A deployment wired with this can run
     * match-only flows (D20) and nothing else — which is a clearer answer than
     * a load that silently skips every unmatched record.
     *
     * <p>Refuses as a creation that was never attempted, because that is what
     * it is: no call was made, so the reserved pair is released and the record
     * stays unloaded rather than being reported as an entity an operator should
     * go and look for.
     */
    static CounterpartCreator unavailable() {
        return (record, pairId, recorder, lockedContext) -> {
            throw new CounterpartNotAttemptedException(
                    "No creation path is deployed: flow " + record.flowId() + " read '"
                            + record.entity().id() + "', which has no counterpart, and this "
                            + "deployment can only match existing records (D20)",
                    new UnsupportedOperationException("no CounterpartCreator bean is wired"));
        };
    }
}
