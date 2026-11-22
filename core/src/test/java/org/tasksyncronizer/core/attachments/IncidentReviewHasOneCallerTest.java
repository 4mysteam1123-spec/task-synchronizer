package org.tasksyncronizer.core.attachments;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.guardrail.ProductionSources;

import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The attachment job does not become a second applier of operator decisions
 * (LINK-33.3).
 *
 * <p>The first edition of this capability put a blocked mark on the carrier's
 * row and had the attachment job apply {@code RETRY_CAUSE} itself. The failure
 * that shape gives is specific and silent: {@code resolution.applied_at} is one
 * marker, the poll tick reaches a decision first and stamps it, the attachment
 * job then never sees the decision at all, and the mark is never cleared. An
 * operator presses retry and nothing happens.
 *
 * <p>So there is no mark: the job's selection reads whether the incident is
 * open and undecided, and {@code RETRY_CAUSE} works through the mechanism that
 * already exists — one applier, one marker.
 */
class IncidentReviewHasOneCallerTest {

    /**
     * The call, not the name: the interface, its implementation and the
     * deployment's wiring all mention the type, and none of them is a second
     * applier.
     */
    private static final Pattern APPLIES_DECISIONS =
            Pattern.compile("\\.applyAcceptedDecisions\\s*\\(");

    @Test
    @DisplayName("LINK-33.3: exactly one class applies operator decisions, and it is the poll cycle")
    void decisionsAreAppliedByOneTick() {
        List<Path> callers = ProductionSources.matching(ProductionSources.all(), APPLIES_DECISIONS);

        assertThat(callers)
                .as("a second applier would find the decision already stamped and do nothing about"
                        + " it — which is a retry that reports success and changes nothing")
                .extracting(path -> path.getFileName().toString())
                .containsExactly("PollMergeCycle.java");
    }
}
