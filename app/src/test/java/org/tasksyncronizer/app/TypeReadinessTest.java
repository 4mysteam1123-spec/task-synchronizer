package org.tasksyncronizer.app;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.jooq.DSLContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.tasksyncronizer.core.operatorconsole.SyncIncidentRepository;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * TSP-12, TSMR-5: a work item type of a selection is ready when — and only when
 * — a work item of <b>that type</b> reaches a created, paired, synchronized
 * record of «Сфера», and by nothing else.
 *
 * <p><b>One scenario over the fixtures of one flow, not copied methods</b>
 * (D-P18), and one harness over the flows rather than one per team project:
 * copies diverge after the first edit to the scaffold, and the divergence is
 * invisible — each copy goes on passing about a slightly different claim.
 *
 * <p><b>What a green run here proves, exactly:</b> that the envelope between
 * these two connectors assembles for this type and that the values of the
 * fields it declares reach the receiver without loss. It does <b>not</b> prove
 * that any correspondence is <em>right</em>: every value translated here is
 * fixture data seeded into the connector pair's dictionary by the fixture
 * itself, because the shipped documents deliberately carry no correspondences
 * at all (TSP-18, D-P12). Those two are different claims and only the first has
 * a test.
 *
 * <p><b>Each fixture's fields belong to that card.</b> Asserting on
 * {@code System.Title} once per type would prove the scaffold runs, not that a
 * type's own fields travel — and the composition check (TSP-2) says nothing
 * about whether a declared field ever carries a value.
 *
 * <p>The stand it runs on is {@link FlowRunHarness}, shared with the flows'
 * end-to-end runs rather than kept here: a stand copied per kind of run drifts
 * per kind of run, and an interval changed in one copy reaches that one and
 * nobody is told about the others.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class TypeReadinessTest extends FlowRunHarness {

    /** The flow's own README, which marks the types it counts ready. */
    abstract String readme();

    /** One fixture per work item type of the selection, and none over. */
    abstract Stream<TypeFixture> fixtures();

    /**
     * Canonical codes every fixture of this flow has to prove, and not merely
     * be allowed to.
     *
     * <p>Empty by default, because most codes are declared by some cards and
     * not others. A code named here is one whose <em>mechanism</em> the flow
     * exists to demonstrate — {@code status} for {@code Monorepo}, whose three
     * status models are the reason its key is composite (TSMR-3). Without this
     * a fixture that simply left the field out ran green and said nothing: a
     * composite key assembled from a missing part resolves an address no
     * dictionary has, the field is dropped from the draft, the record is still
     * created and the pair still reaches {@code SYNCED}.
     */
    Set<String> codesEveryFixtureMustProve() {
        return Set.of();
    }

    /**
     * One work item type's fixture: the native record TFS would serve, the
     * «Сфера» record it is expected to become, and the correspondences that
     * have to be in the pair dictionary for it to get there.
     *
     * @param scenario the readiness task this fixture answers, so a failure
     *                 names the type rather than a row index
     */
    record TypeFixture(
            String scenario,
            String workItemType,
            String sferaType,
            Map<String, Object> nativeFields,
            Map<String, Map<String, String>> correspondences,
            Map<String, String> expected) {

        @Override
        public String toString() {
            return scenario + " — " + workItemType;
        }
    }

    @Test
    @DisplayName("TSP-12.2, TSMR-5: no type is counted ready anywhere without a fixture of its own")
    void aTypeWithoutItsOwnTestIsCountedReadyNowhere() {
        List<String> withAFixture = fixtures().map(TypeFixture::workItemType).toList();

        assertThat(withAFixture)
                .as("фикстура на каждый тип выборки и ни одной сверх: тип, оказавшийся в выборке"
                        + " и не получивший фикстуры, синхронизировался бы непроверенным")
                .containsExactlyInAnyOrderElementsOf(declaredWorkItemTypes());
        assertThat(fixtures().toList())
                .as("и каждая фикстура доказывает коды, ради механизма которых поток написан:"
                        + " %s. Поле, выпавшее из фикстуры, не проваливает ничего — составной"
                        + " ключ собирается из недостающей части, значение уходит в политику"
                        + " несопоставленного, запись всё равно создаётся, а пара всё равно"
                        + " доезжает до `SYNCED`", codesEveryFixtureMustProve())
                .allSatisfy(fixture -> assertThat(fixture.expected().keySet())
                        .as("фикстура %s", fixture)
                        .containsAll(codesEveryFixtureMustProve()));
        assertThat(readyInTheReadme())
                .as("и перечень готовых типов в README потока — это ровно те, у кого фикстура"
                        + " есть (TSP-12.2). Строка, помеченная готовой без своего теста, —"
                        + " ровно то, что это требование запрещает, и без сверки её никто"
                        + " не заметил бы")
                .containsExactlyInAnyOrderElementsOf(withAFixture);
    }

    /** The work item types the shipped selection names. */
    private List<String> declaredWorkItemTypes() {
        List<String> declared = new ArrayList<>();
        document().get("selections").get(selectionLabel())
                .get("scope").get("B").get("workItemTypes")
                .forEach(type -> declared.add(type.asText()));
        return declared;
    }

    /** The types the flow's README marks ready, read from that file. */
    private List<String> readyInTheReadme() {
        List<String> ready = new ArrayList<>();
        for (List<String> row : MarkdownTable.unquotedRowsUnder(readme(),
                "| Код | Тип рабочего элемента | Тип «Сферы» | Готов |")) {
            if ("да".equals(row.get(3))) {
                ready.add(row.get(1));
            }
        }
        return ready;
    }

    @ParameterizedTest(name = "TSP-12.1 {0}")
    @DisplayName("TSP-12.1: a work item of the type becomes a created, paired, SYNCED record")
    @MethodSource("fixtures")
    void aWorkItemOfTheTypeIsCarriedThroughToASynchronizedPair(TypeFixture fixture) {
        Map<String, Object> fields = new LinkedHashMap<>(fixture.nativeFields());
        fields.put("System.Title", "Запись типа " + fixture.workItemType());
        fields.put("System.AreaPath", areaPath());
        int workItem = tfs.seed(teamProject(), fixture.workItemType(), NOON, fields);

        start();
        seedPairDictionary(fixture.correspondences());
        UUID flowId = Flows.started(context, document());

        await().atMost(Duration.ofSeconds(90)).untilAsserted(() ->
                assertThat(syncedPairs(flowId))
                        .as("готовым тип считается тогда и только тогда, когда рабочий элемент"
                                + " ЭТОГО типа доходит до созданной, спаренной и переведённой"
                                + " в синхронизированное состояние записи «Сферы» — зелёный тест"
                                + " другого типа о нём не говорит ничего (TSP-12.2)")
                        .hasSize(1));

        assertThat(syncedPairs(flowId).get(0).identity().externalIdB())
                .isEqualTo(String.valueOf(workItem));

        ObjectNode created = onlyCreation();
        assertThat(created.path("type").asText())
                .as("тип переносится значением поля, переведённым единственной инлайновой"
                        + " таблицей документа, а не меткой выборки (TSP-1.3, TSP-16.1)")
                .isEqualTo(fixture.sferaType());
        assertThat(created.path("name").asText())
                .isEqualTo("Запись типа " + fixture.workItemType());
        assertThat(created.path("area").asText())
                .as("`area` обязателен при создании в «Сфере» и резолвится справочником пары —"
                        + " поэтому фикстура его и кладёт")
                .isEqualTo(spaceCode());
        assertThat(created.path("priority").asText())
                .as("а приоритет приходит константой: поля под него у этого типа либо нет,"
                        + " либо запись его не несёт, и обязательный атрибут приёмника"
                        + " заполняется в записи чтения стороны-источника (TSP-9.2)")
                .isEqualTo("average");

        fixture.expected().forEach((code, value) -> assertThat(created.path(code).asText())
                .as("поле `%s` этого типа доехало до приёмника без потери", code)
                .isEqualTo(value));

        assertThat(openIncidents(flowId))
                .as("и ни одно поле не потерялось молча: политика несопоставленного значения"
                        + " выбрасывает поле из черновика, но запись создаёт, пару доводит"
                        + " до `SYNCED` и оставляет тест зелёным — инцидент здесь и есть"
                        + " единственный след такого поля")
                .isEmpty();
    }

    /** What the flow reported while carrying this one record through. */
    List<String> openIncidents(UUID flowId) {
        return new SyncIncidentRepository()
                .open(context.getBean(DSLContext.class), flowId).stream()
                .map(incident -> incident.classifier() + " " + incident.detail())
                .toList();
    }

    // ----------------------------------------------------------------- setup

    /**
     * The fixture's own correspondences plus the area path every record needs.
     *
     * <p>Seeded by the test because the shipped document carries none: the right
     * half of a correspondence is a code of a «Сфера» installation nobody has
     * chosen, and an invented one committed to the document would be
     * indistinguishable from a verified one (D-P12).
     */
    void seedPairDictionary(Map<String, Map<String, String>> correspondences) {
        Map<String, Map<String, String>> values = new LinkedHashMap<>(correspondences);
        values.put("area", Map.of(areaPath(), spaceCode()));
        seedDictionary(values);
    }
}
