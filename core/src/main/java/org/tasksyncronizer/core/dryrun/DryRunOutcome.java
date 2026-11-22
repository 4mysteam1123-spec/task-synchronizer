package org.tasksyncronizer.core.dryrun;

import org.tasksyncronizer.core.flowconfig.SideLabel;

import java.util.Objects;

/**
 * What a dry run answered — the computed report, or one of the refusals that
 * stop it before there is anything to compute (DRY-2, DRY-11).
 *
 * <p>The three refusals about reading the record are kept apart deliberately:
 * "there is no such record", "access was refused" and "the system did not
 * answer" send an operator to three different places, and merged into one
 * failure they send them to the wrong one.
 *
 * <p>Two refusals are <em>not</em> here: an unknown flow and a document the
 * save path would reject. Both belong to the single validation entry point the
 * surface already goes through (D11, FAPI-16.2), and answering them a second
 * time here would be the second, weaker check that rule exists to prevent.
 */
public sealed interface DryRunOutcome {

    record Computed(DryRunReport report) implements DryRunOutcome {

        public Computed {
            Objects.requireNonNull(report, "report");
        }
    }

    /** The document does not declare this selection (D78). */
    record UnknownSelection(String selection) implements DryRunOutcome {

        public UnknownSelection {
            Objects.requireNonNull(selection, "selection");
        }
    }

    /** This deployment serves no connector by the name that side declares (N10). */
    record UnservedConnector(SideLabel side, String connector) implements DryRunOutcome {

        public UnservedConnector {
            Objects.requireNonNull(side, "side");
            Objects.requireNonNull(connector, "connector");
        }
    }

    /** The system answered that it has no record with this identifier. */
    record RecordNotFound(String id) implements DryRunOutcome {

        public RecordNotFound {
            Objects.requireNonNull(id, "id");
        }
    }

    /**
     * The system refused the read. Never reported as an absent record — that is
     * the one wrong answer the contract admits which would otherwise reach a
     * reader as a coherent "the record is gone" (CONN-21).
     */
    record AccessDenied(String detail) implements DryRunOutcome {

        public AccessDenied {
            Objects.requireNonNull(detail, "detail");
        }
    }

    /** The system did not answer, and might on the next attempt. */
    record SystemUnavailable(String detail) implements DryRunOutcome {

        public SystemUnavailable {
            Objects.requireNonNull(detail, "detail");
        }
    }
}
