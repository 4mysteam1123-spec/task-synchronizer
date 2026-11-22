package org.tasksyncronizer.core.flowconfig;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * The result of validating one flow's stored configuration (D11).
 *
 * <p>Per flow, because startup must not stop at the first bad document: one
 * flow whose external system dropped a field is not a reason to leave every
 * other flow unprocessed.
 *
 * @param configVersion the version the validated document was stored at, so a
 *                      report can be matched to the document that produced it
 */
public record FlowValidationReport(UUID flowId, long configVersion, List<ConfigViolation> violations) {

    public FlowValidationReport {
        Objects.requireNonNull(flowId, "flowId");
        violations = List.copyOf(Objects.requireNonNull(violations, "violations"));
    }

    public boolean valid() {
        return violations.isEmpty();
    }
}
