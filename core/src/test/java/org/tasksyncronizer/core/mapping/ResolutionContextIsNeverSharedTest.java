package org.tasksyncronizer.core.mapping;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.guardrail.ProductionSources;

import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A {@link ResolutionContext} is built per record and is never held in a
 * {@code static} field (MAP-3).
 *
 * <p>The context carries mutable slots, and one of them — the canonical field
 * and the direction the resolve functions read their address out of — is written
 * before <em>every</em> evaluation. An instance held in a {@code static final}
 * field is shared by every thread and every db-scheduler worker of the node, so
 * one record's address becomes visible to another record's expression: one
 * field's value resolved through another field's correspondences, or a user
 * field resolved the wrong way round. Nothing reports it, and no test of any one
 * class would catch it, because each class is correct on its own.
 *
 * <p>Guarded by a source search rather than by behavior for the reason the other
 * tree-walking guards in this repository exist ({@code FlowStateHasOneWriterTest},
 * {@code EchoClassificationTest}): the violation is one ordinary-looking line
 * anywhere in the tree, and it was in the tree — {@code LoadMatcher} and
 * {@code SkippedPairSweep} each held one, harmless only because the single thing
 * either wrote into it was a clearing.
 *
 * <p>Test sources are deliberately not scanned, exactly as
 * {@link ProductionSources} states: a test evaluates one record at a time in one
 * thread, and a fixture shared across its own methods carries none of the risk
 * this rule is about.
 */
class ResolutionContextIsNeverSharedTest {

    /**
     * A static <em>field</em> of that type — {@code final} or not, initialized
     * here or assigned later. The trailing {@code =} or {@code ;} is what tells
     * a field from a factory method returning the same type, of which the class
     * legitimately has one.
     */
    private static final Pattern SHARED_INSTANCE =
            Pattern.compile("static\\s+(final\\s+)?ResolutionContext\\s+\\w+\\s*[=;]");

    @Test
    @DisplayName("MAP-3: ни один главный исходник не держит ResolutionContext в static-поле")
    void noProductionSourceHoldsAResolutionContextStatically() {
        List<Path> scanned = ProductionSources.all().toList();

        // Asserted before the rule, and the reason the rule below can be
        // trusted: a walk that found nothing passes having checked nothing.
        assertThat(scanned)
                .as("the guard walks every module's main sources")
                .isNotEmpty();

        assertThat(ProductionSources.matching(scanned.stream(), SHARED_INSTANCE))
                .as("a context carries the address of the field being evaluated, written before"
                        + " every evaluation; one instance shared by the node makes one record's"
                        + " address readable by another record's expression, and the two callers"
                        + " that need a context with no registries behind it build one per record"
                        + " instead")
                .isEmpty();
    }
}
