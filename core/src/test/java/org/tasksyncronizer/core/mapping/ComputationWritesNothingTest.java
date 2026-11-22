package org.tasksyncronizer.core.mapping;

import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.connector.ExternalEntity;
import org.tasksyncronizer.core.connector.RevisionRef;
import org.tasksyncronizer.core.guardrail.ProductionSources;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.tasksyncronizer.core.mapping.MappingTestSides.json;
import static org.tasksyncronizer.core.mapping.MappingTestSides.side;

/**
 * The component computes and writes nothing (IL-19.2, DRY-1, D135).
 *
 * <p>Not hygiene. An incident this raised would be indistinguishable from a
 * production one, and the incident threshold counts distinct pairs against a
 * cause and <em>stops the flow</em> (D131, OPS-11) — so a dry run of a document
 * would have acquired the power to stop a running flow. The transfer path keeps
 * every write it had: it runs under the flow's advisory lock (D34) and the
 * component does not, which is exactly where the split is drawn.
 *
 * <p>Checked two ways, because neither alone is enough. Structurally, because a
 * write added later is an ordinary-looking line that no other test would fail
 * on; and by running the thing, because a structural check passes just as well
 * on a component that never worked.
 */
class ComputationWritesNothingTest {

    /**
     * Matched on the import rather than on the word, because every one of these
     * types lives in another package and cannot be used without importing it —
     * while the word itself legitimately appears in the prose that says why a
     * component does <em>not</em> take one.
     */
    private static final Pattern REACHES_FOR_A_WRITER = Pattern.compile(
            "^import .*\\.(DSLContext|Connector|IncidentIntake|EntityPairRepository|PairLifecycle);",
            Pattern.MULTILINE);

    /** The files this capability's computation is made of. */
    private static final List<String> COMPUTATION = List.of(
            "MappingComputer.java", "RevisionReplay.java", "RevisionSource.java",
            "CanonComputation.java", "DraftComputation.java", "PatchComputation.java",
            "FieldComputation.java");

    @Test
    void theComputationNamesNoConnectionAndNoWriterOfAnything() {
        List<Path> offenders = ProductionSources.matching(
                ProductionSources.all().filter(ComputationWritesNothingTest::isTheComputation),
                REACHES_FOR_A_WRITER);

        assertThat(offenders)
                .as("the component takes no connection and no connector: it reads history through"
                        + " RevisionSource, which offers no write at all, and hands its outcomes back"
                        + " (IL-19.2). A write reintroduced here is one ordinary line and no other"
                        + " test would notice it")
                .isEmpty();
    }

    @Test
    void everyFileOfTheComputationWasActuallyFound() {
        List<String> found = ProductionSources.all()
                .filter(ComputationWritesNothingTest::isTheComputation)
                .map(path -> path.getFileName().toString())
                .sorted()
                .toList();

        assertThat(found)
                .as("a guard that walks a list of file names is green when the files are renamed"
                        + " out from under it")
                .containsExactlyInAnyOrderElementsOf(COMPUTATION);
    }

    @Test
    void aReplayRunOutsideATickReadsTheSourceAndAsksItForNothingElse() {
        List<String> asked = new ArrayList<>();
        RevisionSource source = new RevisionSource() {

            @Override
            public List<RevisionRef> revisions(String entityId, Optional<String> sinceRevision) {
                asked.add("revisions");
                return List.of(
                        new RevisionRef("1", Instant.parse("2026-09-01T00:00:00Z")),
                        new RevisionRef("2", Instant.parse("2026-09-02T00:00:00Z")));
            }

            @Override
            public ExternalEntity at(String entityId, String revision) {
                asked.add("at:" + revision);
                return new ExternalEntity(entityId, Instant.parse("2026-09-06T00:00:00Z"), false,
                        json("{\"summary\": \"Milestone " + revision + "\"}"));
            }
        };

        SideMapping sourceMapping = side("""
                {"canonFields": {"title": {"kind": "scalar"}},
                 "read": {"title": "summary"}, "write": {}}
                """);
        SideMapping targetMapping = side("""
                {"canonFields": {"title": {"kind": "scalar"}},
                 "read": {}, "write": {"title": "System.Title"}}
                """);

        RevisionReplay replay = new RevisionReplay(
                new MappingComputer(CrossFlowValueSource.noSubscriptions()), source, "7",
                sourceMapping, targetMapping,
                UserIdentityResolver.empty(), UserIdentityResolver.empty(),
                EnumDictionary.empty(), EnumDictionary.empty());

        List<RevisionRef> history = replay.history();
        Iterator<RevisionReplay.Step> steps = replay.from(replay.stateAt("1"), history.subList(1, 2));
        RevisionReplay.Step step = steps.next();

        assertThat(step.patch().patch()).isPresent();
        assertThat(asked)
                .as("enumerating the history and reading each revision is the whole of what a replay"
                        + " does to the source system")
                .containsExactly("revisions", "at:1", "at:2");
    }

    private static boolean isTheComputation(Path path) {
        return path.toString().replace('\\', '/')
                       .contains("/core/src/main/java/org/tasksyncronizer/core/mapping/")
                && COMPUTATION.contains(path.getFileName().toString());
    }
}
