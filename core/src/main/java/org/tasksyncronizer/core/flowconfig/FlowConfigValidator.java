package org.tasksyncronizer.core.flowconfig;

import com.fasterxml.jackson.databind.JsonNode;
import org.jooq.DSLContext;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Everything that makes a configuration document acceptable, in one place
 * (D11): the envelope, every registered section against its own registered
 * schema, and every rule a section's owner registered beside it.
 *
 * <p>One class used by both the save path and startup validation, so a rule
 * cannot pass at one and fail at the other — which is the whole point of
 * D11 having a save-time half and a startup half. Since schema discovery was
 * removed the two are identical without qualification: no part of validation
 * asks an external system anything, so the same document validated at startup
 * and at save gives the same answer (FC-6.5). It used to differ — the
 * mapped-field half was skipped at startup, because the schema cache was cold
 * for a flow activated in another process.
 *
 * <p><b>What it therefore does not check: native field names.</b> The platform
 * does not read an external system's schema, so a name it does not have is
 * accepted here and refused by that system on the first write that uses it
 * (FC-5.2).
 *
 * <p>Never stops at the first violation. A document is corrected in one pass or
 * the operator learns its problems one save at a time.
 */
public final class FlowConfigValidator {

    private final SectionSchemaRegistry registry;
    private final DeployedConnectors deployedConnectors;

    public FlowConfigValidator(SectionSchemaRegistry registry, DeployedConnectors deployedConnectors) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.deployedConnectors = Objects.requireNonNull(deployedConnectors, "deployedConnectors");
    }

    /**
     * The same, for a document nobody has attached to a flow yet.
     *
     * <p>Every rule about the document itself is applied; a rule about a
     * <em>change</em> has no subject and does not fire (see
     * {@link ValidatedFlow}). Nothing in production validates a document this
     * way — the save path, the surface's dry validation and startup validation
     * all know their flow — so this is the shape a caller holding a document
     * and nothing else gets, and never a way round a rule: it persists nothing.
     *
     * @return every violation; empty means the document may be persisted
     */
    public List<ConfigViolation> validate(JsonNode document) {
        return validate(ValidatedFlow.unattached(), document);
    }

    /**
     * The document as this flow's next one (D11, CR-10).
     *
     * @param context the caller's own unit of work, which a rule about a change
     *                reads its stores on. Never the pool where the caller has a
     *                transaction: the save path validates inside its own (D11),
     *                and a rule taking a second connection there deadlocks a
     *                full pool of concurrent saves
     * @param flowId  the flow the document would belong to — what a rule about a
     *                change measures the document against
     */
    public List<ConfigViolation> validate(DSLContext context, UUID flowId, JsonNode document) {
        return validate(ValidatedFlow.of(flowId, context), document);
    }

    /** @return every violation; empty means the document may be persisted */
    public List<ConfigViolation> validate(ValidatedFlow flow, JsonNode document) {
        Objects.requireNonNull(flow, "flow");
        Objects.requireNonNull(document, "document");

        List<ConfigViolation> violations = new ArrayList<>(EnvelopeValidator.validate(document));
        violations.addAll(SectionValidator.validate(registry, document, flow));

        // The side check needs to know which connector each side declares; on a
        // structurally broken document that answer does not exist, and inventing
        // one would produce violations about a side the author has to rewrite
        // anyway. A missing own-system designation is not such a fault — it
        // leaves both readings intact — so it does not suppress the check.
        if (EnvelopeValidator.structureViolations(document).isEmpty()) {
            violations.addAll(unservedConnectorViolations(document));
        }
        return List.copyOf(violations);
    }

    /**
     * A side naming a connector this deployment does not serve (FC-5.4).
     *
     * <p>Once per side, not once per selection: a misspelled connector is one
     * fault of one side declaration, and repeating it for every selection the
     * flow happens to configure would bury it.
     */
    private List<ConfigViolation> unservedConnectorViolations(JsonNode document) {
        List<ConfigViolation> violations = new ArrayList<>();
        for (SideLabel side : SideLabel.values()) {
            String connector = FlowConfigEnvelope.connectorOf(document, side);
            if (deployedConnectors.knows(connector)) {
                continue;
            }
            violations.add(ConfigViolation.envelope(
                    "/" + FlowConfigEnvelope.SIDES + "/" + side + "/" + FlowConfigEnvelope.CONNECTOR,
                    "No deployed connector is named '" + connector + "'. A side names the connector"
                            + " that serves it; a side no connector answers for can be neither read"
                            + " nor written, so the flow would never begin working."));
        }
        return violations;
    }
}
