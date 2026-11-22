package org.tasksyncronizer.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What {@link FlowShapeTest} needs to know about the flow over the
 * {@code ALM-Support} team project, plus the four statements that are this
 * flow's own: no field is a link (TSA-3.1), the one skip rule is the
 * unconditional one and not the one that is absent (TSA-6.2), the status key
 * stays composite even though the selection holds one type (TSA-4), and the
 * inline table's single entry carries a «Сфера» type code rather than the
 * registry's template label (TSA-5.2).
 */
class AlmFlowShapeTest extends FlowShapeTest {

    /** The one work item type of the {@code ALM-Support} team project (TSA-2). */
    private static final List<String> WORK_ITEM_TYPES = List.of("Issue");

    /**
     * The label the field registry uses to tell this card apart from the two
     * other cards of the type {@code Issue}. It is the registry's own
     * bookkeeping, not a «Сфера» type code, and a document carrying it would
     * create records of a type «Сфера» does not know — on every tick, and only
     * against a live installation (TSA-5.2).
     */
    private static final String REGISTRY_TEMPLATE_LABEL = "almSupportIssue";

    @Override
    ObjectNode readDocument() {
        return ShippedFlow.almDocument();
    }

    @Override
    String selectionLabel() {
        return ShippedFlow.ALM_SELECTION;
    }

    @Override
    String readReadme() {
        return ShippedFlow.almReadme();
    }

    @Override
    String teamProject() {
        return "ALM-Support";
    }

    @Override
    List<String> workItemTypes() {
        return WORK_ITEM_TYPES;
    }

    /**
     * The three places every flow of the pair can be asked for, plus the
     * selection's own query — which this flow <em>can</em> enumerate.
     *
     * <p>Its neighbours cannot: their query lists six or seven «Сфера» type
     * codes, and the README cell shortens it with an ellipsis rather than
     * keeping a second copy of a table the document already holds. This
     * selection names one type, so the comparison is real — which is worth more
     * than a reason for not making it.
     *
     * <p>What is enumerated is the type <em>codes</em> the query quotes, not the
     * expression around them: the shape {@code type in (…)} is «Сферы»'s query
     * language and is not replaced at enabling, while the code inside it is
     * exactly what is.
     */
    @Override
    Map<String, Supplier<List<String>>> fixtureValuesAt() {
        Map<String, Supplier<List<String>>> places =
                new LinkedHashMap<>(super.fixtureValuesAt());
        places.put("scope.A.query", () -> quotedIn(nativeScope("A").path("query").asText()));
        return places;
    }

    /** The double-quoted tokens of a selection query, in the order they appear. */
    private static List<String> quotedIn(String query) {
        return Pattern.compile("\"([^\"]+)\"").matcher(query).results()
                .map(match -> match.group(1))
                .toList();
    }

    /**
     * The base class's list minus one entry, rather than a second copy of what
     * is left. The abbreviated selection query has no subject here (see
     * {@link #fixtureValuesAt()}) and left in place it would be a place excused
     * from a check it can pass; the credentials entry is the pair's own reason
     * and stays where it is written once.
     */
    @Override
    Map<String, String> notEnumerable() {
        Map<String, String> places = new LinkedHashMap<>(super.notEnumerable());
        places.remove("scope.A.query");
        return places;
    }

    /**
     * None, and that is a measurement rather than an omission (TSA-6): the one
     * card of this project declares four statuses and no status meaning «заведено
     * по ошибке». The measurement itself is checked below, because an empty list
     * here and a forgotten rule look exactly alike.
     */
    @Override
    Map<String, List<String>> takenOutRules() {
        return Map.of();
    }

    @Test
    @DisplayName("TSA-6: no rule suppresses a carried record, and the measurement says why")
    void nothingIsSuppressedBecauseTheOneCardDeclaresNoTakenOutStatus() {
        assertThat(conditionsAppliedTo("toOwn"))
                .as("правила пропуска в эту сторону нет ни одного — не по недосмотру: карточка"
                        + " объявляет четыре статуса, и снятого среди них нет (TSA-6). Правило,"
                        + " написанное на несуществующий статус, не сработало бы никогда,"
                        + " выглядя работающим, поэтому замер записан в реестре полей"
                        + " и проверяется ниже")
                .isEmpty();

        String measurement = statusModelSection();
        assertThat(measurement)
                .as("замер по единственной карточке лежит в реестре, потому что каталог карточек"
                        + " в репозиторий не входит: незаписанный, он через месяц неотличим"
                        + " от неразобранного")
                .contains("Proposed", "Active", "Resolved", "Closed")
                .contains("Снятого статуса у типа нет");
    }

    @Test
    @DisplayName("TSA-3.1: not one field of the document is declared a link")
    void noFieldOfThisFlowIsALink() {
        List<String> links = new ArrayList<>();
        for (String side : List.of("A", "B")) {
            mappings(side).path("canonFields").properties().forEach(entry -> {
                if ("link".equals(entry.getValue().path("kind").asText())) {
                    links.add("сторона " + side + ", поле `" + entry.getKey() + "`");
                }
            });
        }

        assertThat(links)
                .as("полей-связей у этого потока нет ни одного, и это замер карточки, а не"
                        + " экономия (TSA-3): `System.Parent` она не объявляет. Объявленная связь"
                        + " завела бы этому потоку то единственное, чего у него нет, — ожидание"
                        + " неразрешённой цели, уводящее пару в отложенную работу и по истечении"
                        + " срока в ошибку (D30)")
                .isEmpty();
        assertThat(document().path("deferredWork").path("ttl").asText())
                .as("секция отложенной работы при этом объявляется всё равно (TSP-21, TSA-3):"
                        + " срок принадлежит потоку, а не связи, и появление связи не должно"
                        + " требовать правки конверта")
                .isNotBlank();
    }

    @Test
    @DisplayName("TSA-6.2: no skip rule is left, and the direction is closed by the polling flag")
    void noSkipRuleIsLeftAndTheDirectionIsClosedByTheFlag() {
        List<JsonNode> rules = new ArrayList<>();
        selection().path("skipRules").forEach(rules::add);

        assertThat(rules)
                .as("правил пропуска в документе не остаётся ни одного (TSA-6): безусловное"
                        + " правило заменено признаком стороны, а правило на снятую запись здесь"
                        + " не заводится — карточка типа снятого статуса не объявляет")
                .isEmpty();
        assertThat(document().path("sides").path("A").path("polled").asText())
                .as("пустая секция правил — не признак недосмотра только вместе с этим: из неё"
                        + " нельзя выводить, что направление «Сфера» → TFS ничем не подавлено."
                        + " Документ без признака и без правил был бы дефектом")
                .isEqualTo("false");
    }

    @Test
    @DisplayName("TSA-4: the status key stays two-part — one type is not a reason to simplify it")
    void theStatusKeyStaysCompositeWithASingleTypeInTheSelection() {
        JsonNode statusRead = mappings("B").path("read").path("status");
        String expression = statusRead.path(0).path("expression").asText();

        assertThat(expression)
                .as("довод «одна строка статуса у двух типов означает разное» здесь субъекта"
                        + " не имеет — тип один, — и решает не он. Форма ключа принадлежит ПАРЕ"
                        + " коннекторов: адрес справочника не несёт ни идентификатора потока,"
                        + " ни выборки (D136, D137), и поток, собирающий ключ иначе соседнего,"
                        + " заводит под тем же адресом второй, непересекающийся набор строк —"
                        + " без отказа и без жалобы. Префикс типа отделяет `Issue/Active` этого"
                        + " потока от `Task/Active`, написанного в тот же справочник соседним")
                .isEqualTo("$mapEnum(`System.WorkItemType` & '/' & `System.State`)");
        assertThat(expression)
                .as("и признак командного проекта в нативной половине разделил бы одну запись"
                        + " на две с одним каноническим значением, что справочник отклоняет тем"
                        + " же ограничением обратимости (ENM-3), которым отклоняет две записи"
                        + " с одной нативной половиной")
                .doesNotContain(teamProject());
    }

    @Test
    @DisplayName("TSA-5: the inline table holds one entry, and it is a «Сфера» type code")
    void theTypeTableCarriesOneEntryAndNotTheRegistrysTemplateLabel() {
        List<String> sferaTypes = textsOfValues(enumMap().get("type"));

        assertThat(sferaTypes)
                .as("инлайновая таблица одна и запись в ней одна: тип сущности «Сферы»"
                        + " обязателен при создании, поэтому промах по таблице означает"
                        + " не потерянное поле, а несозданную запись (TSA-5)")
                .hasSize(1);
        assertThat(sferaTypes)
                .as("правая половина — код типа «Сферы», один на имя типа TFS. Метка шаблона"
                        + " реестра (`%s`), объявленная кодом, — это отказ «Сферы» на каждом"
                        + " такте, и обнаружится он только против живой установки (TSA-5.2)",
                        REGISTRY_TEMPLATE_LABEL)
                .doesNotContain(REGISTRY_TEMPLATE_LABEL);
    }

    /** The registry's measurement of this project's one card, as text. */
    private String statusModelSection() {
        return registrySection("### Тип командного проекта `ALM-Support`");
    }
}
