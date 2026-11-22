package org.tasksyncronizer.core.conflictconsole;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.guardrail.ProductionSources;

import java.nio.file.Path;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Task 4.1: the conflict console writes nothing — not to an external system,
 * not to {@code entity_pair}, not to {@code resolution}, not to
 * {@code discarded_value} (OCC-1, OCC-5, INSP-14, D153).
 *
 * <p>Checked by a search of the sources, because there is nothing to observe: a
 * write that broke the rule would pass every other test of the tree, and a
 * screen showing what a tick would destroy is the most tempting place for a
 * button that destroys it. Decisions are {@code conflict-decisions}' (D153), and
 * the journal's one writer is the tick (CR-8).
 */
class ConflictConsoleWritesNothingTest {

    /**
     * Types that can write. {@code EntityPairSnapshotRepository} is not on the
     * list by import — its static decoder is the one reading of a snapshot row —
     * and is held by {@link #NO_SNAPSHOT_WRITER} instead.
     */
    private static final Pattern REACHES_FOR_A_WRITER = Pattern.compile(
            "^import .*\\.(IncidentIntake|PairLifecycle|EntityPairRepository|ResolutionRepository"
                    + "|OperatorJournal|DiscardedValueRepository|MasterTieBreak|WatermarkRepository"
                    + "|LoadProgressRepository|PendingOperations|LinkAttachmentRepository"
                    + "|DetectedChangeApplier|FlowStateRepository|SkipGate);",
            Pattern.MULTILINE);

    private static final Pattern NO_SNAPSHOT_WRITER =
            Pattern.compile("new\\s+EntityPairSnapshotRepository\\s*\\(");

    private static final Pattern WRITES_WITH_JOOQ =
            Pattern.compile("\\.\\s*(insertInto|update|delete|deleteFrom|mergeInto)\\s*\\(");

    private static final Pattern WRITES_THROUGH_A_CONNECTOR =
            Pattern.compile("\\.(create|uploadAttachment|addComment)\\s*\\(");

    private static final Pattern MUTATING_MAPPING =
            Pattern.compile("@(PostMapping|PutMapping|PatchMapping|DeleteMapping)\\b");

    @Test
    @DisplayName("OCC-1/OCC-5: no type that can write is reached for")
    void nothingNamesAWriter() {
        assertThat(ProductionSources.matching(capability(), REACHES_FOR_A_WRITER)).isEmpty();
        assertThat(ProductionSources.matching(capability(), NO_SNAPSHOT_WRITER)).isEmpty();
    }

    @Test
    @DisplayName("OCC-1/OCC-5: no writing statement, and no writing call of the connector contract")
    void nothingWrites() {
        assertThat(ProductionSources.matching(capability(), WRITES_WITH_JOOQ)).isEmpty();
        assertThat(ProductionSources.matching(capability(), WRITES_THROUGH_A_CONNECTOR)).isEmpty();
    }

    @Test
    @DisplayName("D153: the surface offers no action — every path reads")
    void theSurfaceOffersNoAction() {
        assertThat(ProductionSources.matching(capability(), MUTATING_MAPPING)).isEmpty();
    }

    @Test
    void theCapabilitySourcesWereActuallyFound() {
        assertThat(capability().toList())
                .as("a guard over an empty set of files is green for the wrong reason")
                .hasSizeGreaterThanOrEqualTo(2);
    }

    private static Stream<Path> capability() {
        return ProductionSources.all().filter(path -> {
            String unix = path.toString().replace('\\', '/');
            return unix.contains("/core/src/main/java/org/tasksyncronizer/core/conflictconsole/")
                    || unix.contains("/api/src/main/java/org/tasksyncronizer/api/conflictconsole/");
        });
    }
}
