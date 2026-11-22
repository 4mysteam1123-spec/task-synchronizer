package org.tasksyncronizer.core.activation;

import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.orchestration.FlowJobKind;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * What became of an attempt to activate a flow.
 *
 * <p>A sealed result rather than a boolean and an exception, for the reason
 * {@link org.tasksyncronizer.core.flowconfig.FlowConfigSaveResult} is one: the
 * caller — the flow-admin surface — has to say something different for each.
 * Configure the flow first, fix the deployment, or try again in a minute are
 * three different instructions to three different people.
 *
 * <p>There is no "the document was rejected" outcome here any more, and there
 * cannot be: activation reads a <em>stored</em> document, and a document is
 * stored only by passing the validating save path (FAPI-3). Validation
 * therefore refuses a document before any activation of it exists (FA-1.2).
 */
public sealed interface FlowActivationResult {

    /**
     * The flow's stored document is honored and its jobs are scheduled.
     *
     * @param configVersion the version of the document that was activated —
     *                      unchanged by the activation, which stores nothing
     * @param scheduled     the job kinds now scheduled for it
     */
    record Activated(long configVersion, Set<FlowJobKind> scheduled) implements FlowActivationResult {

        public Activated {
            scheduled = Set.copyOf(Objects.requireNonNull(scheduled, "scheduled"));
        }
    }

    /**
     * The flow exists and has no stored configuration. Nothing of it is
     * scheduled: the batch handler treats "no document" as "nothing to load"
     * and logs at debug, so such a flow would look activated and quietly do
     * nothing forever (FA-1.4).
     */
    record NotConfigured(UUID flowId) implements FlowActivationResult {

        public NotConfigured {
            Objects.requireNonNull(flowId, "flowId");
        }
    }

    /**
     * No such flow row. Activation does not create one — creating a flow
     * belongs to the surface (FAPI-2) — so this is a refusal rather than a
     * first step (FA-1.5).
     */
    record UnknownFlow(UUID flowId) implements FlowActivationResult {

        public UnknownFlow {
            Objects.requireNonNull(flowId, "flowId");
        }
    }

    /**
     * A side names a connector this deployment does not serve. Nothing of this
     * flow is scheduled: every batch would fail under the flow's advisory lock,
     * tick after tick, and the failure would surface as a recurring job error
     * rather than as the deployment mistake it is.
     */
    record UnservedConnector(SideLabel side, String connector) implements FlowActivationResult {

        public UnservedConnector {
            Objects.requireNonNull(side, "side");
            Objects.requireNonNull(connector, "connector");
        }
    }

    /**
     * A side's external system did not answer, or did not accept this
     * connector's credentials (CONN-22). Nothing is scheduled.
     *
     * <p>A refusal rather than a skip. A flow whose external system cannot be
     * reached is not a flow that is working, and re-running activation is
     * already the documented answer to any partial failure. It names no
     * selection, and cannot: {@code checkAccess} is not given one, because
     * access belongs to the system and its credentials rather than to a flow's
     * label.
     *
     * @param reason the connector failure's type, for a deployment diagnostic
     *               rather than for a caller to branch on. Deliberately the
     *               type and not the message: this travels into an HTTP
     *               response body, and a connector's message is built from
     *               what its client library threw — a request URI with its
     *               query string, or a whole sign-in page. What the external
     *               system said is logged where the refusal is raised.
     */
    record SystemUnavailable(SideLabel side, String connector, String reason)
            implements FlowActivationResult {

        public SystemUnavailable {
            Objects.requireNonNull(side, "side");
            Objects.requireNonNull(connector, "connector");
            Objects.requireNonNull(reason, "reason");
        }
    }
}
