package org.tasksyncronizer.core.coverage;

import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.Objects;
import java.util.UUID;

/**
 * What asking for an enumeration answered (COV-3, COV-12, COV-18).
 *
 * <p>One sealed type for begin, page and cancel, the shape {@code
 * FlowAdminOutcome} has and for the same reason: the refusals are shared, and a
 * surface maps each to its own reason code exactly once.
 *
 * <p><b>A refusal by the external system is one of these and never an
 * exception out of the call.</b> There is no job here, so there are no retry
 * tiers to hand it to (D19, D35) — the page is simply not read, the cursor
 * stays where it was, and the operator asks again. Read as an exhausted
 * listing instead, it would answer "everything is covered" at exactly the
 * moment a credential was revoked half-way through (COV-12.2, CONN-21).
 */
public sealed interface CoverageOutcome {

    /** A refusal with a machine-readable reason, as the admin surface's are. */
    sealed interface Refusal extends CoverageOutcome {

        String reason();
    }

    /** The enumeration stands here now — begun, or one page further on. */
    record Paged(CoveragePass pass) implements CoverageOutcome {

        public Paged {
            Objects.requireNonNull(pass, "pass");
        }
    }

    /** The enumeration was released, and what it accumulated with it (COV-13.2). */
    record Cancelled(CoverageUnit unit) implements CoverageOutcome {

        public Cancelled {
            Objects.requireNonNull(unit, "unit");
        }
    }

    /**
     * The flow is running, so coverage is not computed for it (COV-18).
     *
     * <p>Not a limitation to be lifted quietly: at a running flow an unmapped
     * value arrives on its own, as an incident about the value with a count of
     * the pairs it stopped, and it arrives <em>more precisely</em> than a
     * report — it is about the records that actually stumbled.
     */
    record FlowIsActive(UUID flowId) implements Refusal {

        public FlowIsActive {
            Objects.requireNonNull(flowId, "flowId");
        }

        @Override
        public String reason() {
            return "FLOW_IS_ACTIVE";
        }
    }

    /** Coverage is computed against the stored document, and this flow has none. */
    record NotConfigured(UUID flowId) implements Refusal {

        public NotConfigured {
            Objects.requireNonNull(flowId, "flowId");
        }

        @Override
        public String reason() {
            return "FLOW_NOT_CONFIGURED";
        }
    }

    /** The flow does not synchronize that selection. */
    record UnknownSelection(String selection) implements Refusal {

        public UnknownSelection {
            Objects.requireNonNull(selection, "selection");
        }

        @Override
        public String reason() {
            return "UNKNOWN_SELECTION";
        }
    }

    /** That side names a connector this deployment does not serve (FA-2). */
    record UnservedConnector(SideLabel side, String connector) implements Refusal {

        public UnservedConnector {
            Objects.requireNonNull(side, "side");
            Objects.requireNonNull(connector, "connector");
        }

        @Override
        public String reason() {
            return "UNSERVED_CONNECTOR";
        }
    }

    /**
     * No enumeration has ever run for this unit — which is <b>not</b> the same
     * answer as "nothing is uncovered" and must never be rendered as one
     * (COV-4, COV-14).
     */
    record NoCoverageResult(CoverageUnit unit) implements Refusal {

        public NoCoverageResult {
            Objects.requireNonNull(unit, "unit");
        }

        @Override
        public String reason() {
            return "NO_COVERAGE_RESULT";
        }
    }

    /** There is nothing to page: no enumeration of this unit is in progress. */
    record NoEnumerationInProgress(CoverageUnit unit) implements Refusal {

        public NoEnumerationInProgress {
            Objects.requireNonNull(unit, "unit");
        }

        @Override
        public String reason() {
            return "NO_ENUMERATION_IN_PROGRESS";
        }
    }

    /**
     * The external system refused the credential this deployment holds
     * (CONN-21).
     *
     * <p>Kept apart from every other failure because it is the one wrong answer
     * the contract admits that would otherwise reach a reader as a coherent
     * "there are no more records".
     *
     * @param detail the refusal's <em>type</em> and deliberately not its text:
     *               a connector words a refusal out of what the client library
     *               threw, which is where a sign-in page and a query string
     *               arrive (D90, D91)
     */
    record AccessDenied(SideLabel side, String detail) implements Refusal {

        public AccessDenied {
            Objects.requireNonNull(side, "side");
            Objects.requireNonNull(detail, "detail");
        }

        @Override
        public String reason() {
            return "ACCESS_DENIED";
        }
    }

    /** The external system did not answer — which the next attempt may mend. */
    record SystemUnavailable(SideLabel side, String detail) implements Refusal {

        public SystemUnavailable {
            Objects.requireNonNull(side, "side");
            Objects.requireNonNull(detail, "detail");
        }

        @Override
        public String reason() {
            return "SYSTEM_UNAVAILABLE";
        }
    }
}
