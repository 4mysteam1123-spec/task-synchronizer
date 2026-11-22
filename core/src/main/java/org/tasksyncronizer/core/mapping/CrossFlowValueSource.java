package org.tasksyncronizer.core.mapping;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Optional;

/**
 * Reads a value out of another flow's persisted snapshot — what
 * {@code $lookup()} calls (D92, D94, D100).
 *
 * <p>Defined here and implemented elsewhere, exactly as
 * {@link UserIdentityResolver} is: this capability owns the function and the
 * shape of what a {@code kind: crossFlowLookup} field declares, while the
 * subscription that keeps a value fresh and the recalculation tick that
 * refreshes it (D101, D102) belong to the cross-flow-dependencies capability.
 *
 * <p>The lookup never writes: a value crosses from the source flow to this one
 * and never back (D94).
 */
@FunctionalInterface
public interface CrossFlowValueSource {

    /**
     * The state of a deployment with no subscription registered: no source is
     * ready, so a field's {@code onSourceMissing: defer} fires (D93) — the same
     * answer the real source gives while the source pair does not exist yet.
     */
    static CrossFlowValueSource noSubscriptions() {
        return (sourceFlow, sourceSelection, sourcePath, joinValue) -> Optional.empty();
    }

    /**
     * @param sourceFlow       the flow whose snapshot holds the value
     * @param sourceSelection the selection within it
     * @param sourcePath       the path of the value inside that snapshot
     * @param joinValue        what identifies the source entity, as this flow's
     *                         record spells it
     * @return the value, or empty when the source is not ready — a deferral,
     * not an error and not a null
     */
    Optional<JsonNode> valueOf(String sourceFlow, String sourceSelection, String sourcePath, JsonNode joinValue);
}
