package org.tasksyncronizer.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What {@link FlowShapeTest} needs to know about the flow over the
 * {@code KAVKIS} team project, plus the three statements that are this flow's
 * own: no rule suppresses a carried record (TSK-4), the inline table carries
 * «Сфера»'s type codes rather than the registry's template labels (TSK-6), and
 * the status key stays two-part (TSK-7).
 *
 * <p>That the document holds <em>one</em> inline table is TSK-6 as well, and it
 * is not here: it is a fact about the pair of systems, so it lives in
 * {@link FlowShapeTest} where every flow of the pair is held to it. Left here,
 * the neighbouring flow could grow an inline entry for any of the other enum
 * codes and no test would say so.
 */
class KavkisFlowShapeTest extends FlowShapeTest {

    /** The six work item types of the {@code KAVKIS} team project (TSK-2). */
    private static final List<String> WORK_ITEM_TYPES = List.of(
            "Requirement", "Change Request", "Task", "Bug", "Issue", "Feature");

    /**
     * The labels the field registry uses to tell apart rows of one type described
     * by several cards. They are its own bookkeeping, not «Сфера» type codes, and
     * a document carrying one would create records of a type «Сфера» does not
     * know — on every tick, and only against a live installation (TSK-6.2).
     */
    private static final List<String> REGISTRY_TEMPLATE_LABELS = List.of(
            "kavTask", "kavBug", "kavIssue", "kavFeature", "monoTask", "monoBug");

    @Override
    ObjectNode readDocument() {
        return ShippedFlow.kavkisDocument();
    }

    @Override
    String selectionLabel() {
        return ShippedFlow.KAVKIS_SELECTION;
    }

    @Override
    String readReadme() {
        return ShippedFlow.kavkisReadme();
    }

    @Override
    String teamProject() {
        return "KAVKIS";
    }

    @Override
    List<String> workItemTypes() {
        return WORK_ITEM_TYPES;
    }

    /**
     * None, and that is a measurement rather than an omission (TSK-4): no card
     * of this project declares a status meaning «entered by mistake». The
     * measurement itself is checked below, because an empty list here and a
     * forgotten rule look exactly alike.
     */
    @Override
    Map<String, List<String>> takenOutRules() {
        return Map.of();
    }

    @Test
    @DisplayName("TSK-4: no rule suppresses a carried record, and the measurement says why")
    void nothingIsSuppressedBecauseNoCardOfThisProjectDeclaresARemovedStatus() {
        assertThat(conditionsAppliedTo("toOwn"))
                .as("правила пропуска в эту сторону нет ни одного — не по недосмотру:"
                        + " статуса «заведено по ошибке» не объявляет ни одна из шести карточек"
                        + " проекта (TSK-4). Отсутствие по замеру и отсутствие по забывчивости"
                        + " выглядят одинаково, поэтому замер записан в реестре полей и"
                        + " проверяется ниже")
                .isEmpty();

        String measurement = statusModelSection();
        assertThat(measurement)
                .as("замер по шести карточкам лежит в реестре, потому что каталог карточек"
                        + " в репозиторий не входит: незаписанный, он через месяц неотличим"
                        + " от неразобранного")
                .doesNotContain("Removed")
                .contains("Proposed", "Active", "Resolved", "Closed");
        assertThat(measurement)
                .as("и то же место записывает, что у `KAV_BUG` секции `WORKFLOW` нет вовсе —"
                        + " ноль статусов, а не «не разобрано» (TSK-3)")
                .contains("Секции `WORKFLOW` нет");
    }

    @Test
    @DisplayName("TSK-6.2: the type table carries «Сфера» type codes, not registry labels")
    void theTypeTableIsNotFilledWithTheRegistrysOwnTemplateLabels() {
        List<String> sferaTypes = textsOfValues(enumMap().get("type"));

        assertThat(sferaTypes)
                .as("правая половина таблицы типов — код типа «Сферы», один на имя типа TFS."
                        + " Метка шаблона реестра (`kavTask`), объявленная кодом, — это отказ"
                        + " «Сферы» на каждом такте, и обнаружится он только против живой"
                        + " установки")
                .doesNotContainAnyElementsOf(REGISTRY_TEMPLATE_LABELS);
    }

    @Test
    @DisplayName("TSK-7: the status key stays two-part — no team project in the native half")
    void theStatusKeyCarriesNoProjectDiscriminator() {
        JsonNode statusRead = mappings("B").path("read").path("status");
        String expression = statusRead.path(0).path("expression").asText();

        assertThat(expression)
                .as("ключ статуса унаследован (TSP-4) и остаётся двухчастным: справочник один"
                        + " на пару систем, а типы «Сферы» заведены по одному на имя типа TFS,"
                        + " поэтому `Task/Active` этого потока и соседнего — одна запись,"
                        + " а не две")
                .isEqualTo("$mapEnum(`System.WorkItemType` & '/' & `System.State`)");
        assertThat(expression)
                .as("признак командного проекта в нативной половине разделил бы одну запись"
                        + " на две с одним каноническим значением, а это справочник отклоняет"
                        + " тем же ограничением обратимости (ENM-3), что и две записи с одной"
                        + " нативной половиной")
                .doesNotContain(teamProject());
    }

    /** The registry's measurement of this project's six cards, as text. */
    private String statusModelSection() {
        return registrySection("### Типы командного проекта `KAVKIS`");
    }
}
