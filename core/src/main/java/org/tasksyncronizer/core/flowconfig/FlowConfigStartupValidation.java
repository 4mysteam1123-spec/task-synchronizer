package org.tasksyncronizer.core.flowconfig;

import org.jooq.DSLContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Revalidates every active flow's stored configuration at service startup
 * (D11).
 *
 * <p>The check is needed because a document that was acceptable when it was
 * saved can stop being acceptable without anyone editing it: an administrator
 * removes a field on the external side, or a capability that owned a section is
 * no longer deployed. Startup is where that surfaces — deferring it to the
 * flow's next poll means the discrepancy is discovered by a sync cycle acting
 * on a configuration that cannot be honored.
 *
 * <p>Runs the identical {@link FlowConfigValidator} the save path runs, so a
 * rule cannot pass at one and fail at the other.
 *
 * <p><b>Which flows are covered is not this class's decision.</b> It validates
 * the flows {@link ActiveFlows} names — those whose desired state is active
 * (FAPI-4). A stopped flow's configuration is executed by no job, so presenting
 * it as invalid on every start is noise that gets stopped being watched
 * (FC-6.6); it meets the same validation when its document is saved again or
 * when it is started. A flow with no document contributes no report either,
 * whatever its state: having no configuration is not the same as having an
 * invalid one.
 */
public final class FlowConfigStartupValidation {

    private static final Logger LOG = LoggerFactory.getLogger(FlowConfigStartupValidation.class);

    private final DSLContext dsl;
    private final FlowConfigRepository repository;
    private final FlowConfigValidator validator;
    private final ActiveFlows activeFlows;

    public FlowConfigStartupValidation(
            DSLContext dsl,
            FlowConfigRepository repository,
            FlowConfigValidator validator,
            ActiveFlows activeFlows) {
        this.dsl = Objects.requireNonNull(dsl, "dsl");
        this.repository = Objects.requireNonNull(repository, "repository");
        this.validator = Objects.requireNonNull(validator, "validator");
        this.activeFlows = Objects.requireNonNull(activeFlows, "activeFlows");
    }

    /**
     * @return one report per active flow whose document was actually read and
     * validated, valid ones included — a caller that only saw failures could
     * not tell "everything is fine" from "nothing ran". A flow whose document
     * vanished between listing and reading contributes no report, so the list's
     * size is the number of documents checked and nothing else.
     */
    public List<FlowValidationReport> validateActiveFlows() {
        List<FlowValidationReport> reports = new ArrayList<>();
        for (UUID flowId : activeFlows.ids()) {
            validate(flowId).ifPresent(reports::add);
        }

        long invalid = reports.stream().filter(report -> !report.valid()).count();
        LOG.info("Validated {} active flow configuration(s) at startup: {} invalid (D11)",
                reports.size(), invalid);
        return List.copyOf(reports);
    }

    /**
     * @return that flow's report, or empty if there was no document to validate
     * — a flow that was not checked must not arrive in the list looking like a
     * flow that was checked and found clean, which is the same distinction
     * {@link #validateActiveFlows} draws between "everything is fine" and
     * "nothing ran"
     */
    private Optional<FlowValidationReport> validate(UUID flowId) {
        StoredFlowConfig stored = repository.find(dsl, flowId).orElse(null);
        if (stored == null) {
            // Configured a moment ago, unconfigured now — another node's edit
            // between listing and reading. Not this run's business, and not
            // this run's report either: nothing was validated.
            LOG.debug("Flow {} lost its configuration between listing and reading — not validated", flowId);
            return Optional.empty();
        }

        List<ConfigViolation> violations;
        try {
            // Named with its flow, so the rules about a change see the document
            // they would be measured against — which here is the same document,
            // so the master rule passes by construction (CR-10.1, FC-6).
            violations = validator.validate(dsl, flowId, stored.document());
        } catch (RuntimeException e) {
            // One flow's configuration must not be able to abort startup for
            // every other flow — an unexpected failure is that flow's report,
            // not the service's.
            LOG.warn("Validating flow {}'s configuration failed unexpectedly", flowId, e);
            violations = List.of(ConfigViolation.envelope("",
                    "Validation failed unexpectedly: " + e));
        }

        if (!violations.isEmpty()) {
            LOG.error("Flow {} has an invalid stored configuration (version {}): {}",
                    flowId, stored.version(), violations);
        }
        return Optional.of(new FlowValidationReport(flowId, stored.version(), violations));
    }
}
