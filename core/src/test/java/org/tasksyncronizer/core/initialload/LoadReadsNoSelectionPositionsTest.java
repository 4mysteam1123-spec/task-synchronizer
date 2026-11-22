package org.tasksyncronizer.core.initialload;

import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.guardrail.ProductionSources;

import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The positions the computation now returns are an <em>added</em> answer the
 * transfer path does not read (IL-19.3).
 *
 * <p>They exist for a reader that works outside a tick: a dry run pointing an
 * analyst at the conditional entry that fired and at the skip rule that
 * suppressed the record (DRY-4, DRY-6). Nothing in the load branches on them,
 * which is what makes "the behavior of the initial load does not change" a
 * statement about behavior rather than a hope — the load takes the verdict as
 * one boolean exactly as it did before.
 *
 * <p>A source search rather than a behavioral test, because the failure it
 * guards has no behavior to observe: the first line in the load that read a
 * position would compile, pass every existing test, and quietly make the
 * transfer depend on something added for somebody else.
 */
class LoadReadsNoSelectionPositionsTest {

    private static final Pattern READS_A_POSITION =
            Pattern.compile("entryPosition\\(\\)|\\.verdicts\\(\\)|RuleVerdict");

    @Test
    void nothingInTheLoadBranchesOnWhichEntryOrWhichRuleWasChosen() {
        List<Path> offenders = ProductionSources.matching(
                ProductionSources.all().filter(LoadReadsNoSelectionPositionsTest::isTheLoad),
                READS_A_POSITION);

        assertThat(offenders)
                .as("the transfer path reads the outcome and the verdict, and neither the entry's"
                        + " position nor the rules' — a position read here would make a promise about"
                        + " unchanged behavior into a promise about types (IL-19.3)")
                .isEmpty();
    }

    private static boolean isTheLoad(Path path) {
        return path.toString().replace('\\', '/')
                .contains("/core/src/main/java/org/tasksyncronizer/core/initialload/");
    }
}
