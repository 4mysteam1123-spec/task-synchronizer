package org.tasksyncronizer.core.flowconfig;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * What became of an attempt to save a flow's configuration.
 *
 * <p>Four outcomes rather than a boolean and an exception, because the caller
 * — an operator-facing surface this capability deliberately does not
 * provide (N8) — has to say something different for each: correct the
 * document, re-read and retry, or create the flow first.
 */
public sealed interface FlowConfigSaveResult {

    /** Persisted; {@code version} is the flow's new configuration version. */
    record Saved(long version) implements FlowConfigSaveResult {
    }

    /**
     * Failed validation and was not written — the previously stored document
     * remains in effect, unchanged (D11).
     *
     * @param violations every violation found, not only the first
     */
    record Rejected(List<ConfigViolation> violations) implements FlowConfigSaveResult {

        public Rejected {
            violations = List.copyOf(Objects.requireNonNull(violations, "violations"));
        }
    }

    /**
     * Another editor saved between this one's read and its save. Nothing was
     * written; {@code currentVersion} is what the document must be re-read at.
     */
    record VersionConflict(long currentVersion) implements FlowConfigSaveResult {
    }

    /** No such flow row — a configuration document belongs to a flow that exists. */
    record UnknownFlow(UUID flowId) implements FlowConfigSaveResult {

        public UnknownFlow {
            Objects.requireNonNull(flowId, "flowId");
        }
    }
}
