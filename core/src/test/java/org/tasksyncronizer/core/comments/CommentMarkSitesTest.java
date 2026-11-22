package org.tasksyncronizer.core.comments;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.guardrail.ProductionSources;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Where a comment mark is written, and where it deliberately is not (CMT-7).
 *
 * <p>The backfill does <b>not</b> mark. A pair it creates has never been looked
 * at, and a pair-side that has never been looked at is work anyway — so a mark
 * there would be a second path to an answer the first path already gives, and
 * the two would part company silently the first time either changed. That is
 * the defect this class is about: it breaks no test, fails no build, and shows
 * up as a flow whose comments stop travelling on some pairs and not others.
 *
 * <p>A source walk and not a behavioural test, for the same reason
 * {@code FlowStateHasOneWriterTest} is one: a mark written around the one site
 * is indistinguishable from one written at it.
 */
class CommentMarkSitesTest {

    @Test
    @DisplayName("CMT-7: the initial load neither imports the intake nor writes a scan row")
    void theBackfillMarksNothing() {
        List<Path> load = underPackage("org/tasksyncronizer/core/initialload");

        assertThat(load).isNotEmpty();
        assertThat(load).allSatisfy(file -> {
            String source = read(file);
            assertThat(source)
                    .as("%s reaches for the comment intake; a pair the load creates is already work"
                            + " without a mark, and a second answer to that would diverge in"
                            + " silence", file)
                    .doesNotContain("CommentIntake");
            assertThat(source)
                    .as("%s writes a scan row directly, which is the same defect one import further"
                            + " in", file)
                    .doesNotContain("CommentScanRepository");
        });
    }

    @Test
    @DisplayName("CMT-7: the poll tick is the one place that marks")
    void thePollTickMarks() {
        List<Path> detecting = underPackage("org/tasksyncronizer/core/changedetection");

        assertThat(detecting)
                .as("a mark that nothing writes leaves every pair-side «never looked at» for ever,"
                        + " and the job reads all of them on every tick")
                .anySatisfy(file -> assertThat(read(file)).contains("CommentIntake"));
    }

    /**
     * Not behind a gate that asks about the pair's state or about how a replay
     * ended (CMT-8).
     *
     * <p>The applier works only a pair it may carry a change to, and the replay
     * in front of it hands on no record whose batch stopped. A mark written
     * there reaches neither a pair a divergence holds nor one a stopped replay
     * parked — the pairs an operator is about to settle, whose comments the
     * watermark will already have gone past by then.
     */
    @Test
    @DisplayName("CMT-8: neither the applier nor the replay in front of it marks")
    void theAppliersDoNotMark() {
        List<Path> gated = new java.util.ArrayList<>(underPackage("org/tasksyncronizer/core/changeapplication"));
        gated.addAll(underPackage("org/tasksyncronizer/core/revisionreplay"));

        assertThat(gated).isNotEmpty();
        assertThat(gated).allSatisfy(file -> assertThat(read(file))
                .as("%s marks comments behind a gate on the pair's state; a pair that gate turns away"
                        + " is still owed its comments", file)
                .doesNotContain("CommentIntake"));
    }

    private static List<Path> underPackage(String path) {
        return ProductionSources.all()
                .filter(file -> file.toString().replace('\\', '/').contains("/" + path + "/"))
                .toList();
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
