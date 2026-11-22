package org.tasksyncronizer.core.conflictresolution;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.guardrail.ProductionSources;

import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task 3.8: no code path compares the two sides' timestamps to decide a
 * conflict (CR-12, D66).
 *
 * <p>Because the master role is constant for the flow (D65), the engine never
 * has to ask which of two edits is newer or whose clock to trust — a question a
 * pull transport cannot answer anyway (D1: the reported author is untrustworthy,
 * and so is the moment beside it). That removes a whole class of defects a
 * timestamp strategy would have to keep answering for: clock skew between two
 * systems, a record back-dated by an import, and a "last write wins" that picks
 * the loser whenever one system's clock drifts.
 *
 * <p><b>A property of the tree and not only of one call.</b> The requirement is
 * that nothing <em>branches</em> on the two sides' moments, which a behavioural
 * test can only sample. Written as a comparison of two {@code Instant}s inside
 * the comparison or the tie-break it would look like an ordinary line to a
 * reviewer, and it would be wrong in a way no other test fails on: the outcome
 * would simply be the other side's value, on some records, on some ticks.
 *
 * <p>A record's own {@code updatedAt} is of course read all over the platform —
 * the watermark is derived from it (CD-2), and the poll orders by it. What may
 * not exist is either half of "which of these two is newer" reached for while a
 * conflict is being decided.
 */
class NoTimestampBreaksATieTest {

    @Test
    @DisplayName("CR-12.1: neither the comparison nor the tie-break weighs one side's moment against the other's")
    void nothingComparesTheTwoSidesMoments() {
        List<Path> guarded = ProductionSources.all()
                .filter(path -> {
                    String text = path.toString().replace('\\', '/');
                    return text.contains(
                            "/core/src/main/java/org/tasksyncronizer/core/conflictresolution/")
                            || text.contains(
                            "/core/src/main/java/org/tasksyncronizer/core/changeapplication/");
                })
                .toList();

        // Asserted before the rule, and the reason this test can be trusted: a
        // rename, a move to another module or a changed source root empties the
        // filter silently, and an emptied filter passes the assertion below
        // having read nothing at all.
        assertThat(guarded)
                .as("the guard scans the tie-break and the comparison it sits over; scanning"
                        + " neither would pass without having checked anything")
                .isNotEmpty();

        List<Path> offenders = ProductionSources.matching(
                guarded.stream(),
                // "Is this side's moment after the other's" in the two spellings
                // Java offers for it, and the ordering helpers that mean the same.
                Pattern.compile("\\.(isAfter|isBefore)\\s*\\("),
                Pattern.compile("\\b(Instant|OffsetDateTime|ZonedDateTime)\\.(max|min)\\s*\\("),
                Pattern.compile("\\bupdatedAt\\(\\)\\s*\\.\\s*compareTo\\s*\\("),
                Pattern.compile("\\bnewerOf\\b|\\blastWriteWins\\b|\\bmostRecentSide\\b"));

        assertThat(offenders)
                .as("a conflict is decided by the declared master and by nothing else (D66):"
                        + " a strategy on timestamps would have to answer for two systems'"
                        + " clocks, and a pull transport cannot make either of them trustworthy")
                .isEmpty();
    }
}
