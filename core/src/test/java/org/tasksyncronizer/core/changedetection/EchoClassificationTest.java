package org.tasksyncronizer.core.changedetection;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.canon.CanonEntity;
import org.tasksyncronizer.core.canon.EchoDetector;
import org.tasksyncronizer.core.canon.EntityPairSnapshot;
import org.tasksyncronizer.core.guardrail.ProductionSources;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tasks 4.2 and 4.3: an echo is recognized by the hash and by nothing else
 * (CD-8, D1).
 *
 * <p>Pull polling gives the engine no trustworthy signal about <em>who</em> made
 * a change. An author or "last modified by" field is whatever the external
 * system chooses to report — a service account, a proxying user, an integration
 * identity, or nothing at all — and the engine has no way to check it. The hash
 * answers a question the engine can always answer authoritatively instead: is
 * this record's canonical form the one the engine itself last wrote and
 * recorded?
 */
class EchoClassificationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** CD-8.1: the author says somebody else; the hash says it is our own write. */
    @Test
    void aRecordMisattributedByItsAuthorFieldIsStillRecognizedAsAnEcho() {
        EntityPairSnapshot snapshot = snapshotOf("title", TextNode.valueOf("an issue"));

        assertThat(EchoDetector.isEcho(snapshot, "title", TextNode.valueOf("an issue")))
                .as("the value is the one the engine last wrote, whatever the system says about who "
                        + "wrote it — a proxying user, a service account, or a name nobody recognizes")
                .isTrue();
    }

    /** And the converse: our own service identity on a value we did not write. */
    @Test
    void aRecordAttributedToTheEngineIsNotAnEchoWhenItsValueChanged() {
        EntityPairSnapshot snapshot = snapshotOf("title", TextNode.valueOf("an issue"));

        assertThat(EchoDetector.isEcho(snapshot, "title", TextNode.valueOf("an issue, edited")))
                .as("attributed to the engine and different from what the engine recorded: somebody "
                        + "edited it, and believing the attribution would drop the change")
                .isFalse();
    }

    @Test
    void aFieldWithNoRecordedBaselineIsNotReportedAsAnEcho() {
        EntityPairSnapshot snapshot = snapshotOf("title", TextNode.valueOf("an issue"));

        assertThat(EchoDetector.isEcho(snapshot, "status", TextNode.valueOf("open")))
                .as("nothing was ever recorded for this field, so there is nothing it could be an "
                        + "echo of; calling it one would suppress a genuine first value")
                .isFalse();
    }

    /**
     * The rule as a property of the source tree, not only of one call.
     *
     * <p>The requirement is that no code path <em>branches</em> on reported
     * authorship (D1) — which a behavioral test can only sample. A field named
     * for authorship appearing in this capability's or the canonical model's own
     * code is the shape that rule is broken in, and it would look like an
     * ordinary line to a reviewer. A mapping may of course carry such a field as
     * an ordinary business value; what may not exist is the engine reading one to
     * decide what a change <em>is</em>.
     */
    @Test
    void nothingInChangeDetectionOrTheCanonicalModelReadsAnAuthorshipField() {
        List<Path> guarded = ProductionSources.all()
                .filter(path -> {
                    String text = path.toString().replace('\\', '/');
                    return text.contains("/core/src/main/java/org/tasksyncronizer/core/changedetection/")
                            || text.contains("/core/src/main/java/org/tasksyncronizer/core/canon/");
                })
                .toList();

        // Asserted before the rule itself, and the whole reason this test can be
        // trusted. The filter names package paths that a rename, a move to
        // another module or a source-root change silently empties — and an
        // emptied filter makes the assertion below pass having read nothing,
        // which is the failure ProductionSources' own javadoc warns about ("a
        // guard covering less than everything is still green").
        assertThat(guarded)
                .as("the guard scans the two packages the rule is about; scanning none of them would "
                        + "pass without checking anything")
                .isNotEmpty();

        List<Path> offenders = ProductionSources.matching(
                guarded.stream(),
                Pattern.compile("\\b(lastModifiedBy|modifiedBy|changedBy|updatedBy|authorOf)\\b"),
                Pattern.compile("\\bisOwnWrite\\s*\\("));

        assertThat(offenders)
                .as("echo detection is hash-only (D1): a pull transport cannot make authorship "
                        + "trustworthy, so reading it is not a shortcut but a wrong answer")
                .isEmpty();
    }

    private static EntityPairSnapshot snapshotOf(String field, JsonNode value) {
        return EntityPairSnapshot.of(UUID.randomUUID(), new CanonEntity(
                "EXT-1", "task", Instant.parse("2026-09-04T12:00:00Z"), false,
                Map.of(), Map.of(field, value), 1));
    }
}
