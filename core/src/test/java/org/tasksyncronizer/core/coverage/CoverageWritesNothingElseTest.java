package org.tasksyncronizer.core.coverage;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.guardrail.ProductionSources;

import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The capability writes nothing but its own accumulation (COV-11).
 *
 * <p>Not hygiene, and not the same rule as the dry run's. An incident raised
 * here would be indistinguishable from a production one, and the incident
 * threshold counts distinct pairs against a cause and <b>stops the flow</b>
 * (D131, OPS-11) — so one unmapped value met on three hundred records would
 * both file three hundred rows and take the flow out of service, over a defect
 * of configuration that costs extra writes rather than correctness. The
 * precedent is APL-6, which reports a non-round-tripping mapping once per flow
 * and field at {@code WARN} and deliberately not as an incident.
 *
 * <p>Checked structurally because the behavioural check ({@code
 * MappingCoverageTest}) passes just as well on a capability that has grown a
 * writer it does not yet exercise, and a writer added later is one
 * ordinary-looking line that no other test would fail on.
 */
class CoverageWritesNothingElseTest {

    /**
     * Matched on the import rather than on the word: each of these lives in
     * another package and cannot be used without one, while the words
     * themselves appear legitimately in the prose that says why this capability
     * does <em>not</em> touch them.
     */
    private static final Pattern REACHES_FOR_A_WRITER = Pattern.compile(
            "^import .*\\.(IncidentIntake|EntityPairRepository|PairLifecycle"
                    + "|EntityPairSnapshotRepository|WatermarkRepository|OperatorJournal"
                    + "|FlowJobScheduler|FlowStateRepository);",
            Pattern.MULTILINE);

    @Test
    @DisplayName("COV-11: nothing here names a writer of a pair, an incident or a schedule")
    void nothingHereNamesAWriterOfAPairAnIncidentOrASchedule() {
        List<Path> offenders = ProductionSources.matching(
                ProductionSources.all().filter(CoverageWritesNothingElseTest::isTheCapability),
                REACHES_FOR_A_WRITER);

        assertThat(offenders)
                .as("an enumeration raises no incident, moves no threshold, changes no pair and"
                        + " schedules nothing: it is an operator's action over a stopped flow,"
                        + " and the only rows it owns are its own (COV-2, COV-11)")
                .isEmpty();
    }

    @Test
    @DisplayName("the walk actually reached this capability's sources")
    void theWalkActuallyReachedThisCapability() {
        assertThat(ProductionSources.all().filter(CoverageWritesNothingElseTest::isTheCapability))
                .as("a guardrail that scanned nothing is green for the wrong reason")
                .isNotEmpty();
    }

    private static boolean isTheCapability(Path path) {
        return path.toString().replace('\\', '/').contains("/core/src/main/java/org/tasksyncronizer/core/coverage/");
    }
}
