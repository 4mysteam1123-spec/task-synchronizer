package org.tasksyncronizer.core.conflictdecisions;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.guardrail.ProductionSources;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task 3.6: an operator's decision is carried out by the paths the rule's
 * outcomes already take — the applying half's one write of a changed field, the
 * one deletion transfer, the one creation door — and by no executor of its own
 * (D153, DEC-1).
 *
 * <p>Asserted on the sources because the violation looks like an ordinary
 * line: a decision step that read the side and called {@code update} itself
 * would pass every scenario test, and part company with the applying half on
 * the first field with a link or a mapping that does not round-trip.
 */
class DecisionsHaveNoWritePathOfTheirOwnTest {

    /** A write to an external system through a connector — the calls that change something there. */
    private static final Pattern CONNECTOR_WRITE = Pattern.compile(
            "\\.(update|delete|create|addComment|uploadAttachment|attach)\\s*\\(");

    @Test
    @DisplayName("D153: nothing in conflict-decisions or the decision step writes to an external system")
    void decisionsCallNoConnectorWrite() {
        assertThat(ProductionSources.matching(ProductionSources.all()
                        .filter(path -> normalized(path).contains("/core/conflictdecisions/")
                                || normalized(path).endsWith("/operatorconsole/StoredIncidentReview.java")),
                Pattern.compile("connectors\\s*\\.\\s*forSide\\([^;]*\\)\\s*\\.\\s*(update|delete|create)\\s*\\("),
                Pattern.compile("import org\\.tasksyncronizer\\.core\\.connector\\.Connector;")))
                .as("a decision is accepted as a row and carried out by the tick's own paths")
                .isEmpty();
    }

    @Test
    @DisplayName("D153: the applying half still writes a field in one place and deletes in one place")
    void theApplyingHalfKeepsOneWriteAndOneDeletion() throws IOException {
        String applier = Files.readString(ProductionSources.repositoryRoot().resolve(
                "core/src/main/java/org/tasksyncronizer/core/changeapplication/DetectedChangeApplier.java"));

        assertThat(count(applier, Pattern.compile("forSide\\([^;]*\\)\\s*\\.\\s*update\\s*\\(")))
                .as("one update of a changed field, which a side taken travels through")
                .isEqualTo(1);
        assertThat(count(applier, Pattern.compile("forSide\\([^;]*\\)\\s*\\.\\s*delete\\s*\\(")))
                .as("one deletion transfer, which a carried deletion travels through")
                .isEqualTo(1);
        assertThat(count(applier, Pattern.compile("forSide\\([^;]*\\)\\s*\\.\\s*create\\s*\\(")))
                .as("a restore is created by the creation door, never here")
                .isZero();
        assertThat(count(applier, CONNECTOR_WRITE))
                .as("and no other connector write at all")
                .isEqualTo(2);
    }

    private static long count(String text, Pattern pattern) {
        Matcher matcher = pattern.matcher(text);
        long found = 0;
        while (matcher.find()) {
            found++;
        }
        return found;
    }

    private static String normalized(Path path) {
        return path.toString().replace('\\', '/');
    }
}
