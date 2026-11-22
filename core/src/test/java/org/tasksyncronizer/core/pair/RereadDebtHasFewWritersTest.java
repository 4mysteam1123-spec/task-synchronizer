package org.tasksyncronizer.core.pair;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.guardrail.ProductionSources;

import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * PAIR-26: who writes the re-read debt, and who spends it.
 *
 * <p>Checked by a source search, the way the refused-creation mark and
 * {@code flow.state} are, because each wrong writer looks like an ordinary line.
 * A debt set outside a verdict makes the tick read records nobody decided
 * anything about; a debt spent by anything other than an answer — a read the
 * applying half took, or a named outcome of one — is a verdict marked carried
 * out that nothing carried out, which is issue #92 over again.
 */
class RereadDebtHasFewWritersTest {

    /** The two columns, through the generated jOOQ fields or by name in raw SQL. */
    private static final Pattern THE_COLUMNS = Pattern.compile(
            "ENTITY_PAIR\\.REREAD_OWED_[AB]|reread_owed_[ab]", Pattern.CASE_INSENSITIVE);

    private static final Pattern SETTING_IT = Pattern.compile("\\brecordRereadOwed\\s*\\(");

    private static final Pattern SPENDING_IT = Pattern.compile("\\bsettleReread\\s*\\(");

    @Test
    @DisplayName("PAIR-26: only the pair repository names the columns")
    void onlyTheRepositoryNamesTheColumns() {
        assertThat(ProductionSources.matching(ProductionSources.all(), THE_COLUMNS))
                .singleElement()
                .satisfies(path -> assertThat(path.getFileName().toString())
                        .isEqualTo("EntityPairRepository.java"));
    }

    @Test
    @DisplayName("PAIR-26: only the lifecycle owes a re-read")
    void onlyTheLifecycleOwes() {
        assertThat(files(SETTING_IT))
                .as("a verdict owes the read through PairLifecycle, in one unit of work with the retry"
                        + " where there is one; a second caller owes it without a verdict in hand")
                .containsExactlyInAnyOrder("EntityPairRepository.java", "PairLifecycle.java");
    }

    @Test
    @DisplayName("CD-23: only the entry every record of a tick passes through spends a debt")
    void onlyAnAnswerSpendsTheDebt() {
        assertThat(files(SPENDING_IT))
                .as("the delivery every record of a tick passes through — the re-read step's named"
                        + " outcomes go through it too, so the tick's own map of debts cannot disagree"
                        + " with the table")
                .containsExactlyInAnyOrder("EntityPairRepository.java", "RecordDelivery.java");
    }

    private static List<String> files(Pattern pattern) {
        return ProductionSources.matching(ProductionSources.all(), pattern).stream()
                .map(Path::getFileName)
                .map(Path::toString)
                .toList();
    }
}
