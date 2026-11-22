package org.tasksyncronizer.core.enumdictionary;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Objects;
import java.util.UUID;

/**
 * One flow of this deployment as the dictionary's write path needs to see it:
 * its identifier, whether an operator has asked for it to be running, and the
 * document it is configured by.
 *
 * @param id       what a refusal names, because stopping the flow is what an
 *                 operator has to go and do (ENM-8.1)
 * @param active   whether its <em>desired</em> state is active. Desired, not
 *                 observed: an operator who has stopped a flow has said the
 *                 edit may proceed, and a tick still finishing under the old
 *                 document is bounded and reads the document it started with
 * @param document its stored configuration, which says which two connectors it
 *                 spans and which canonical fields it declares
 */
public record ConfiguredFlow(UUID id, boolean active, JsonNode document) {

    public ConfiguredFlow {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(document, "document");
    }
}
