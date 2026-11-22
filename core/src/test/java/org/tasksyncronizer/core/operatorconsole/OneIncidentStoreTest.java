package org.tasksyncronizer.core.operatorconsole;

import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.guardrail.ProductionSources;

import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task 2.6 (OPS-6.3): one incident store, and only one.
 *
 * <p>Two stores would give an operator two answers to "what is open", and the
 * first person to rely on both would find them disagreeing — which is why the
 * rule was written down long before this capability existed: "no capability may
 * build a second incident store before `operator-console` lands". It did land,
 * and the rule now reads the other way round: everything goes through the
 * intake point.
 *
 * <p>Checked by searching the source tree rather than left to javadoc, for the
 * reason the other guards of this shape exist: a second table is one migration
 * and one repository, both of which look ordinary on their own, and the damage —
 * two disagreeing answers — shows up in no other test.
 */
class OneIncidentStoreTest {

    /** Anything writing to a table whose name says "incident". */
    private static final Pattern WRITES_AN_INCIDENT_TABLE =
            Pattern.compile("(?i)\\b(insert\\s+into|update)\\s+\\w*incident\\w*");

    /** The generated jOOQ handle of the one table there is. */
    private static final Pattern JOOQ_TABLE = Pattern.compile("\\bSYNC_INCIDENT\\b");

    private static final String THE_ONE_STORE = "SyncIncidentRepository.java";

    @Test
    void exactlyOneClassWritesTheIncidentTable() {
        List<Path> writers = ProductionSources.matching(
                ProductionSources.all(), WRITES_AN_INCIDENT_TABLE, JOOQ_TABLE);

        assertThat(writers)
                .as("an incident stored by a second path is indistinguishable from one stored by"
                        + " this one, which is exactly why a second path would not show up anywhere"
                        + " else")
                .allSatisfy(path -> assertThat(path.getFileName().toString())
                        .isIn(THE_ONE_STORE, "ConsoleService.java"));
        assertThat(writers)
                .anySatisfy(path -> assertThat(path.getFileName().toString()).isEqualTo(THE_ONE_STORE));
    }

    /**
     * And no capability is left reporting an incident to the log alone where a
     * store now exists (OPS-6.3). The port is what every raiser holds; a
     * capability that stopped using it would have to name a logger instead, and
     * the phrase these files used to carry is what such a place would still say.
     */
    @Test
    void noCapabilityStillSaysItsIncidentsAreOnlyLogged() {
        List<Path> stragglers = ProductionSources.matching(ProductionSources.all(),
                Pattern.compile("(?i)carried and logged, not stored"),
                Pattern.compile("(?i)second incident store built here"));

        assertThat(stragglers)
                .as("the store exists now, so a comment promising the opposite is either a stale"
                        + " comment or a capability that never moved onto the intake")
                .isEmpty();
    }
}
