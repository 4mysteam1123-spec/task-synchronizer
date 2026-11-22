package org.tasksyncronizer.core.coverage;

import java.util.Objects;

/**
 * What asking for a coverage report answered (COV-4, COV-14).
 *
 * <p>Two answers and not one, because "no enumeration has ever run" and "the
 * document no longer declares that selection" send an operator to two different
 * places — and both used to arrive as an empty {@code Optional}, which the
 * surface then worded as the first. The second is an ordinary state and
 * expressly allowed: a finished enumeration releases the document (COV-13.3),
 * so renaming a selection afterwards is exactly what an analyst does next.
 */
public sealed interface CoverageReading {

    /** The coverage of the unit, with every verdict taken at this moment. */
    record Read(CoverageReport report) implements CoverageReading {

        public Read {
            Objects.requireNonNull(report, "report");
        }
    }

    /**
     * There is no report, and why — worded by the surface out of the same
     * refusal vocabulary an enumeration answers with, so one document state
     * does not get two stories told about it.
     */
    record Refused(CoverageOutcome.Refusal refusal) implements CoverageReading {

        public Refused {
            Objects.requireNonNull(refusal, "refusal");
        }
    }
}
