package org.tasksyncronizer.core.dryrun;

import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.guardrail.ProductionSources;

import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A dry run writes nothing, and the prohibition is checked where it can be
 * broken by one ordinary-looking line (DRY-1).
 *
 * <p>Not hygiene. An incident raised here would be indistinguishable from a
 * production one, and the incident threshold counts distinct pairs against a
 * cause and stops the flow (D131, OPS-11) — so an analyst checking a document
 * would have acquired the power to stop a running flow. The same reasoning
 * covers the rest by name: {@code resolution}, {@code entity_pair}, {@code
 * user_mapping}, {@code watermark}, {@code load_progress}, {@code
 * revision_replay_progress} and the operator journal (D132), which records what
 * moved a flow's desired state and would otherwise fill with an analyst's
 * experiments until a real stop was invisible in it.
 *
 * <p>Checked by a source search because there is no behavior to observe: the
 * write that broke this rule would pass every other test in the tree.
 */
class DryRunWritesNothingTest {

    /**
     * Matched on the import, because each of these types lives in another
     * package and cannot be used without one — while the words themselves
     * appear in the prose that explains why none of them is here.
     */
    private static final Pattern REACHES_FOR_A_WRITER = Pattern.compile(
            "^import .*\\.(DSLContext|IncidentIntake|EntityPairRepository|PairLifecycle"
                    + "|WatermarkRepository|LoadProgressRepository|RevisionReplayProgressRepository"
                    + "|UserMappingRepository|OperatorJournal|ResolutionRepository);",
            Pattern.MULTILINE);

    /**
     * The dry run holds ports, not repositories: {@link LinkTargets} and {@link
     * DryRunUsers} answer questions about pairs and identities, and the
     * connection those answers are read over stays in the wiring — which is what
     * leaves this package with nothing that could write even by accident.
     */
    @Test
    void nothingInTheCapabilityNamesAWriterOfAnything() {
        List<Path> offenders = ProductionSources.matching(
                ProductionSources.all().filter(DryRunWritesNothingTest::isTheDryRun),
                REACHES_FOR_A_WRITER);

        assertThat(offenders).isEmpty();
    }

    @Test
    void theCapabilitySourcesWereActuallyFound() {
        assertThat(ProductionSources.all().filter(DryRunWritesNothingTest::isTheDryRun).toList())
                .as("a guard that walks an empty set of files is green for the wrong reason")
                .isNotEmpty();
    }

    /**
     * «Нигде не оседает» иначе неверно (DRY-13). Нативная запись возвращается
     * как есть, без вырезания полей по эвристике имён, — потому что эвристика
     * адресована <em>хранению</em>, где тело отказа живёт долго (D91), а прогон,
     * скрывший поле, показал бы патч, не совпадающий с настоящим. Цена этого —
     * что тело не должно попасть и в журнал службы, а строчка логирования здесь
     * выглядит совершенно обычной.
     */
    @Test
    void neitherHalfOfTheCapabilityDeclaresALoggerToLeaveTheRecordIn() {
        List<Path> offenders = ProductionSources.matching(
                ProductionSources.all().filter(path ->
                        isTheDryRun(path) || isTheDryRunSurface(path)),
                Pattern.compile("^import org\\.slf4j\\.", Pattern.MULTILINE));

        assertThat(offenders)
                .as("тело ответа несёт бизнес-запись чужой системы; попав в журнал службы, она"
                        + " переживёт запрос и расширит круг видящих её — ровно то, чего прогон не"
                        + " делает (DRY-13, D128)")
                .isEmpty();
    }

    private static boolean isTheDryRunSurface(Path path) {
        return path.toString().replace('\\', '/')
                .contains("/api/src/main/java/org/tasksyncronizer/api/dryrun/");
    }

    private static boolean isTheDryRun(Path path) {
        return path.toString().replace('\\', '/')
                .contains("/core/src/main/java/org/tasksyncronizer/core/dryrun/");
    }
}
