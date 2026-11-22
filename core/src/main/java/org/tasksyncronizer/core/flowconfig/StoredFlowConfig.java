package org.tasksyncronizer.core.flowconfig;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Objects;
import java.util.UUID;

/**
 * A flow's stored configuration document together with the version it was read
 * at (§8.3).
 *
 * <p>The two travel together because the save path is a compare-and-set: an
 * editor that read a document without its version has nothing to save against,
 * and would either overwrite a concurrent edit or need a lock to avoid it.
 *
 * @param flowId   the flow this document configures
 * @param document the document exactly as stored — the envelope this
 *                 capability interprets plus every section its owner does
 * @param version  the number of accepted saves this document is the result of
 */
public record StoredFlowConfig(UUID flowId, JsonNode document, long version) {

    public StoredFlowConfig {
        Objects.requireNonNull(flowId, "flowId");
        Objects.requireNonNull(document, "document");
    }
}
