package org.tasksyncronizer.core.pair;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.guardrail.ProductionSources;

import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * PAIR-25: the permit to create is set by four events and taken away by the
 * creation path, all of them through {@link PairLifecycle}, and by nothing
 * else.
 *
 * <p>Checked by a source search rather than left to a javadoc, because the
 * permit is what lets the creation path issue a {@code create} for a pair that
 * already exists (IL-21). A permit set from anywhere else — an operator
 * action, a repair script turned into code, an inference from the incident
 * store — looks like an ordinary line and stakes a silent duplicate (F13) that
 * no other test would notice: the pair would simply be created again.
 */
class CreatePermitHasOneWriterTest {

    /** The column, through the generated jOOQ field or by name in raw SQL. */
    private static final Pattern THE_COLUMN = Pattern.compile(
            "ENTITY_PAIR\\.CREATE_PERMITTED_AT|create_permitted_at", Pattern.CASE_INSENSITIVE);

    /**
     * The repository methods that write it. Four have names of their own; three
     * share theirs with {@link PairLifecycle}'s, which is the permitted way in,
     * so those are matched only on a receiver that is not a lifecycle — the
     * rebinding of a restore among them (PAIR-25.10).
     */
    private static final Pattern WRITING_IT = Pattern.compile(
            "\\b(markCreationRefused|clearCreatePermit|grantCreatePermit|releaseSkipped)\\s*\\("
                    + "|\\b(?!\\w*[lL]ifecycle\\b)\\w+\\s*\\.\\s*(createPending|recordCounterpart|rebindForRestore)\\s*\\(");

    @Test
    @DisplayName("PAIR-25: only the pair repository names the column")
    void onlyTheRepositoryNamesTheColumn() {
        assertThat(ProductionSources.matching(ProductionSources.all(), THE_COLUMN))
                .singleElement()
                .satisfies(path -> assertThat(path.getFileName().toString())
                        .isEqualTo("EntityPairRepository.java"));
    }

    @Test
    @DisplayName("PAIR-25: only the lifecycle calls the repository methods that write the permit")
    void onlyTheLifecycleWritesThePermit() {
        List<Path> callers = ProductionSources.matching(ProductionSources.all(), WRITING_IT);

        assertThat(callers)
                .as("the repository declares them and the lifecycle calls them, each on the event that"
                        + " entitles it to; any other caller sets or clears the permit without one")
                .extracting(path -> path.getFileName().toString())
                .containsExactlyInAnyOrder("EntityPairRepository.java", "PairLifecycle.java");
    }
}
