package org.tasksyncronizer.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.connectors.mstfs.MsTfsScope;
import org.tasksyncronizer.core.connector.ConnectorException;
import org.tasksyncronizer.core.connector.ScopeDescriptor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * What a shipped «Сфера.Задачи» ↔ TFS document says, read straight off the file
 * an operator will carry — no application context and no database, because none
 * of these statements is about behaviour.
 *
 * <p>Kept apart from the document tests for that reason: those pin what the
 * <em>validating save path</em> does with the document and pay a Testcontainers
 * start for each of their cases, and a shape assertion buried among those would
 * cost the same and prove less.
 *
 * <p><b>One harness, one flow per subclass.</b> Every statement here is a
 * decision of the <em>way</em> these flows are built (`TSP-*`), so it holds for
 * each team project's flow; what a subclass supplies is the project's own name,
 * its types, and the rules and fixture values that differ between them.
 */
abstract class FlowShapeTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * The three fields whose values no card declares, carried by the connector
     * pair's dictionary rather than inline (TSP-18, D136).
     */
    private static final List<String> DICTIONARY_FIELDS = List.of("area", "actualSprint", "label");

    /**
     * What one test method has already read, so that it is read once — the same
     * reason as in {@link FieldCoverageTest}: every accessor below starts from
     * the document or the README, and both live on disk.
     */
    private ObjectNode document;
    private String readme;

    /** The flow's document, read from the file an operator will carry. */
    abstract ObjectNode readDocument();

    /** The selection label under which that document declares its mappings. */
    abstract String selectionLabel();

    /** The flow's own README, which carries the replacement list. */
    abstract String readReadme();

    final ObjectNode document() {
        if (document == null) {
            document = readDocument();
        }
        return document;
    }

    final String readme() {
        if (readme == null) {
            readme = readReadme();
        }
        return readme;
    }

    /** The one team project this flow covers (TSP-16). */
    abstract String teamProject();

    /** Its work item types, as the selection names them. */
    abstract List<String> workItemTypes();

    /**
     * The skip rules that suppress a record taken out in TFS, each named with
     * the strings its condition has to carry.
     *
     * <p>Per flow, because the shape of "taken out" is: {@code Products} spells
     * it {@code Out of acceptance scope} for one of its types, and
     * {@code Monorepo} declares {@code Removed} in three of its seven and in
     * none of the other four — so a rule written on the bare status would never
     * fire for those four while looking like a rule that works (TSMR-4).
     */
    abstract Map<String, List<String>> takenOutRules();

    /**
     * Places the replacement list names whose fixture values the document can be
     * asked for, and how.
     *
     * <p>What makes the reverse direction checkable at all: "a fixture value" is
     * not a property a document node carries, so nothing can enumerate every one
     * of them. What <em>is</em> enumerable is the content of a place the list
     * itself points at — and that is the direction worth having, because a value
     * added at a place the list already knows about is the one that quietly
     * stops being replaced.
     */
    Map<String, Supplier<List<String>>> fixtureValuesAt() {
        Map<String, Supplier<List<String>>> places = new LinkedHashMap<>();
        places.put("scope.B.teamProject",
                () -> List.of(nativeScope("B").path("teamProject").asText()));
        places.put("enumMap.type", () -> textsOfValues(enumMap().get("type")));
        places.put("read.priority",
                () -> constantsOf(mappings("B").path("read").path("priority")));
        return places;
    }

    /**
     * Places the list names that no check can enumerate, and why each is one.
     * A named gap rather than a silent one.
     */
    Map<String, String> notEnumerable() {
        return Map.of(
                "scope.A.query",
                "ячейка приводит сокращённую форму выражения (многоточие говорит об этом прямо),"
                        + " а полный список кодов типов «Сферы» — это вторая копия таблицы,"
                        + " которую документ уже несёт",
                "адрес коллекции, PAT, адрес и токен «Сферы»",
                "учётных данных в документе нет и быть не может (N10, D90) — заменяется"
                        + " окружение развёртывания, а не место в документе");
    }

    @Test
    @DisplayName("TSP-16.1: the selection names its types and the type table covers exactly them")
    void theSelectionAndTheTypeTableNameTheSameTypes() {
        assertThat(nativeScope("B").path("teamProject").asText())
                .as("один командный проект — один поток (TSP-16): коннектор TFS принимает"
                        + " ровно один `teamProject`")
                .isEqualTo(teamProject());
        assertThat(textsOf(nativeScope("B").path("workItemTypes")))
                .as("выборка перечисляет типы поимённо — не ради аккуратности: тип, которого"
                        + " нет в таблице, уходит в политику неотображённого значения, а тип"
                        + " сущности обязателен при создании записи «Сферы», то есть промах"
                        + " означает несозданную запись на каждом такте")
                .containsExactlyInAnyOrderElementsOf(workItemTypes());

        assertThat(names(enumMap().get("type")))
                .as("таблица перевода типа покрывает ровно этот перечень и ни одной записи"
                        + " сверх того")
                .containsExactlyInAnyOrderElementsOf(workItemTypes());
    }

    @Test
    @DisplayName("TSP-16.2: a scope naming a second team project is refused by the connector")
    void asecondTeamProjectIsRefusedRatherThanWidenedToTheCollection() {
        ObjectNode twoProjects = nativeScope("B").deepCopy();
        // Any second name: the connector never gets as far as comparing them,
        // and the point below is that it must not. A name out of the catalogue
        // here would read as though the check were about which project it is.
        twoProjects.set("teamProject",
                MAPPER.createArrayNode().add(teamProject()).add("Another-Team-Project"));

        assertThatThrownBy(() -> MsTfsScope.of(ScopeDescriptor.of(twoProjects)))
                .as("выборка, называющая второй проект, отвергается — не расширяется до чтения"
                        + " коллекции: TFS-коллекция охватывает все командные проекты"
                        + " организации, и прочитать её целиком поток никогда не просил")
                .isInstanceOf(ConnectorException.class)
                // Отказ именно про этот ключ, а не любой отказ: пустой дескриптор,
                // неизвестный ключ и негодный фильтр — тоже `ConnectorException`,
                // и проверка, довольная любым из них, зеленела бы на коннекторе,
                // который список проектов принял, а споткнулся о что-то ещё.
                .hasMessageContaining("teamProject");

        String whereClause = MsTfsScope.of(ScopeDescriptor.of(nativeScope("B"))).whereClause();
        assertThat(whereClause)
                .as("а объявленная выборка — компилируется, иначе проверка выше проходила бы"
                        + " по любой причине")
                .contains("[System.TeamProject] = '" + teamProject() + "'");
        // И ровно один раз: отказ выше — про форму ключа, а «до коллекции
        // не расширяется» — про скомпилированный запрос. Второй конъюнкт
        // `System.TeamProject` (хоть из `filter`, хоть из будущего списка
        // проектов) сделал бы утверждение проверки ложным, ничего не уронив.
        assertThat(whereClause.split(Pattern.quote("[System.TeamProject]"), -1).length - 1)
                .as("скомпилированный запрос называет командный проект ровно один раз —"
                        + " иначе выборка охватывает больше, чем поток объявил")
                .isOne();
    }

    @Test
    @DisplayName("TSP-17.2: no field declares a default-value policy")
    void noFieldSubstitutesADefaultNobodyDeclared() {
        List<String> withDefaults = new ArrayList<>();
        for (String side : List.of("A", "B")) {
            walkPolicies(mappings(side), "стороны " + side, withDefaults);
        }

        assertThat(withDefaults)
                .as("умолчание не объявляется ни для одной группы полей — ни для людей, ни для"
                        + " меток, ни для области, ни для спринта, ни для статуса (TSP-17):"
                        + " подставленное значение создаёт запись не того типа или с чужим"
                        + " статусом, молча")
                .isEmpty();
    }

    @Test
    @DisplayName("TSP-4.4: nothing is written into «Сфера»'s state attribute")
    void theDeletionChannelIsNeverAWriteTarget() {
        ObjectNode write = (ObjectNode) mappings("A").get("write");

        List<String> offenders = new ArrayList<>();
        write.properties().forEach(entry -> {
            if (addressedFields(entry.getValue()).contains("state")) {
                offenders.add(entry.getKey());
            }
        });

        assertThat(offenders)
                .as("`state` — это `Draft`/`Normal`/`Archived`/`Deleted`, канал, которым коннектор"
                        + " «Сферы» выполняет удаление в два шага. Запись статуса туда в лучшем"
                        + " случае отклоняется, в худшем — архивирует запись, а архивная исчезает"
                        + " из листингов, что неотличимо от удаления. Рабочий статус пишется"
                        + " в `status`")
                .isEmpty();
        assertThat(addressedFields(write.get("status")))
                .as("и статус при этом действительно пишется — в поле рабочего статуса")
                .containsExactly("status");
    }

    @Test
    @DisplayName("TSP-18.3: the three dictionary fields declare no inline correspondences")
    void theDictionaryFieldsAreDeclaredByTheAbsenceOfAnInlineTable() {
        for (String side : List.of("A", "B")) {
            JsonNode inline = mappings(side).path("enumMap");
            assertThat(names(inline))
                    .as("«объявлено справочником» — это отсутствие инлайновой записи, а не"
                            + " присутствие какой-либо: перечень в тысячу с лишним значений"
                            + " делает документ нередактируемым, а каждое новое значение в TFS —"
                            + " остановкой потока (D127, D138). Сторона %s", side)
                    .doesNotContainAnyElementsOf(DICTIONARY_FIELDS);
        }

        ObjectNode canonFields = (ObjectNode) mappings("B").get("canonFields");
        assertThat(DICTIONARY_FIELDS)
                .as("поле при этом остаётся `kind: enum` и резолвится одноаргументным"
                        + " `$mapEnum()` — адрес разрешается против справочника пары")
                .allSatisfy(code -> assertThat(canonFields.path(code).path("kind").asText())
                        .as("вид поля `%s`", code)
                        .isEqualTo("enum"));
    }

    @Test
    @DisplayName("TSP-9.1: the TFS side declares no write section at all")
    void theExternalSideHasNoWriteChannel() {
        assertThat(names(mappings("B")))
                .as("поле, которое ни одна секция записи не называет, входит в канон и не пишется"
                        + " никуда (MAP-10, D118). Основание тройное: установившегося режима нет,"
                        + " путь записи `ms-tfs` ни разу не проверен против живой системы, а"
                        + " правила типа могут запрещать запись поля в конкретном статусе —"
                        + " и такой отказ не транзиентен")
                .doesNotContain("write");
    }

    @Test
    @DisplayName("TSP-21: the deferred-work section is declared for the first load")
    void deferredWorkIsDeclaredRatherThanLeftToThePlatformDefault() {
        JsonNode deferredWork = document().path("deferredWork");

        assertThat(deferredWork.path("ttl").asText())
                .as("внутри первичной загрузки пара ждёт до конца чтения всей выборки — связи"
                        + " прикрепляются только после этого, — поэтому срок объявляется"
                        + " заведомо переживающим загрузку и уменьшается после неё"
                        + " остановкой → заменой → запуском (D127, D-P15)")
                .isEqualTo("P7D");
        assertThat(deferredWork.path("sweepInterval").asText())
                .as("интервал подметания ограничивает не срок, а то, насколько поздно замечено"
                        + " истечение")
                .isEqualTo("PT15M");
    }

    @Test
    @DisplayName("TSP-19, TSK-4: the rules suppressing a carried record are exactly the declared ones")
    void removedWorkItemsAreSuppressedInTheDirectionThatCarriesThem() {
        List<String> carrying = conditionsAppliedTo("toOwn");

        takenOutRules().forEach((named, mustCarry) -> assertThat(carrying)
                .as("`Removed` в TFS означает «заведено по ошибке», а не рабочий статус;"
                        + " перенесённая запись выглядит в «Сфере» настоящей, и убрать её потом"
                        + " нечем — способности удаления нет (D-P14). Правило «%s»", named)
                .anySatisfy(condition -> assertThat(condition)
                        .contains(mustCarry.toArray(new CharSequence[0]))));

        assertThat(carrying)
                .as("и ни одного правила сверх названных: правило, подавляющее перенос шире,"
                        + " чем описано, — это записи, которых просто не будет, и заметить их"
                        + " нечем. Пустой перечень — законный ответ, но тогда он замер"
                        + " (TSK-4), а не умолчание, и замер проверяет тест самого потока")
                .hasSize(takenOutRules().size());
    }

    @Test
    @DisplayName("TSP-9.5: the «Сфера» → TFS direction is closed by the polling flag, not by a rule")
    void theDirectionWithNoWriteSectionIsClosedByThePollingFlag() {
        assertThat(document().path("sides").path("A").path("polled").isBoolean()
                && !document().path("sides").path("A").path("polled").booleanValue())
                .as("отсутствия секции записи для этого мало. Как только выборка прошла первичную"
                        + " загрузку, `POLL_MERGE_TICK` опрашивает обе стороны потока (F17, CD-18),"
                        + " и запись «Сферы», которой не отвечает ни одна пара, ушла бы в путь"
                        + " создания двойника: пара резервируется навсегда (F13), черновик пустой,"
                        + " `create` падает в коннекторе TFS на обязательном `System.WorkItemType`,"
                        + " и `CREATE_UNCONFIRMED` повторяется на каждом такте. Поэтому сторона"
                        + " «Сферы» объявлена неопрашиваемой — признак закрывает направление"
                        + " целиком (D139), включая правку, найденную чтением двойника")
                .isTrue();
        assertThat(conditionsAppliedTo("toExternal"))
                .as("безусловное правило, которым направление объявлялось прежде, снято: сторону"
                        + " больше не читают, и правило не сработало бы ни для одной записи,"
                        + " продолжая выглядеть работающим — довод TSMR-4")
                .doesNotContain("true");
    }

    /**
     * One project's measurement in the field registry, as text — from the
     * heading a subclass names to the next heading of any level.
     *
     * <p>Shared rather than one slicer per flow, and the boundary is the reason.
     * Cut at the next {@code ##} alone, the last project's section swallowed
     * every {@code ###} section added after it: the assertions written against
     * one project's cards would go on passing over another project's text, and
     * a status the neighbouring project declares would read as this one's. That
     * is the failure that arrives by addition — nobody edits the check, and it
     * stops being about what it says it is about.
     */
    String registrySection(String heading) {
        String registry = ShippedFlow.fieldRegistry();
        int start = registry.indexOf(heading);
        assertThat(start)
                .as("раздел реестра «%s» не найден — он переписан или перенесён, и проверка,"
                        + " написанная против него, молча искала бы в пустоте", heading)
                .isNotNegative();

        int end = registry.length();
        for (String next : List.of("\n## ", "\n### ")) {
            int at = registry.indexOf(next, start + heading.length());
            if (at >= 0) {
                end = Math.min(end, at);
            }
        }
        return registry.substring(start, end);
    }

    /** The conditions of the rules declared for one direction, in document order. */
    List<String> conditionsAppliedTo(String direction) {
        List<String> conditions = new ArrayList<>();
        selection().path("skipRules").forEach(rule -> {
            if (direction.equals(rule.path("appliesTo").asText())) {
                conditions.add(rule.path("condition").asText());
            }
        });
        return conditions;
    }

    @Test
    @DisplayName("TSP-15.2: every value the replacement list names is in the document")
    void theFlowIsNotEnabledWhileTheReplacementListStands() {
        List<String> fixtureValues = replacementList().values().stream().flatMap(List::stream)
                .toList();

        assertThat(fixtureValues)
                .as("перечень замен не пуст, а значит поток включённым не считается: без перечня"
                        + " фикстурное имя командного проекта доедет до рабочего развёртывания"
                        + " и будет обнаружено первым же пустым листингом — то есть отсутствием"
                        + " записей, а не отказом")
                .isNotEmpty();

        String document = document().toString();
        assertThat(fixtureValues)
                .as("и каждое перечисленное значение действительно стоит в документе: строка"
                        + " перечня, пережившая правку документа, называет замену, которой"
                        + " больше нет")
                .allSatisfy(value -> assertThat(document)
                        .as("фикстурное значение `%s` из перечня замен", value)
                        .contains(value));
    }

    @Test
    @DisplayName("TSP-15.1: and every fixture value at a place the list names is listed there")
    void theReplacementListIsSilentAboutNoValueAtAPlaceItNames() {
        Map<String, List<String>> listed = replacementList();

        assertThat(listed.keySet())
                .as("каждое место, названное перечнем, — либо перечислимое в документе, либо"
                        + " внесённое в перечень неперечислимых с причиной. Новая строка,"
                        + " не попавшая ни туда ни туда, осталась бы проверенной только в одну"
                        + " сторону — и молча.%nНеперечислимые:%n%s", report(notEnumerable()))
                .allSatisfy(where -> assertThat(
                        fixtureValuesAt().containsKey(where) || notEnumerable().containsKey(where))
                        .as("место `%s` из перечня замен", where)
                        .isTrue());
        assertThat(listed.keySet())
                .as("и наоборот: место, которое проверка умеет перечислить, обязано стоять"
                        + " в перечне — иначе она сверяла бы его с пустотой")
                .containsAll(fixtureValuesAt().keySet());

        fixtureValuesAt().forEach((where, values) -> assertThat(listed.get(where))
                .as("это опасная сторона сверки: фикстурное значение, ДОБАВЛЕННОЕ в документ"
                        + " и не внесённое в перечень, — ровно то, что доедет до продуктива,"
                        + " потому что заменять его никто не знает. Место `%s`", where)
                .containsAll(values.get()));

        assertThat(notEnumerable())
                .as("и то, чего эта сверка не покрывает, названо, а не подразумевается:"
                        + " фикстурное значение в месте, которого перечень не называет вовсе,"
                        + " не находится ничем — ни здесь, ни где-либо ещё")
                .isNotEmpty()
                .allSatisfy((where, reason) -> assertThat(reason).isNotBlank());
    }

    /**
     * The replacement list, place by place: the backticked values each row
     * names, keyed by the place its first cell points at.
     *
     * <p>Only the backticked ones: a cell may describe a class of value in
     * words ("камель-кейс-коды", "переменные окружения") where naming each
     * would be a second copy of a table the document already holds. What is
     * quoted is what is checkable.
     */
    private Map<String, List<String>> replacementList() {
        Map<String, List<String>> listed = new LinkedHashMap<>();
        for (List<String> row : MarkdownTable.rowsUnder(
                readme(), "| где | фикстурное значение | чем заменяется |")) {
            listed.put(placeOf(row.get(0)), QUOTED.matcher(row.get(1)).results()
                    .map(match -> match.group(1))
                    // A cell may quote an abbreviated shape rather than a value —
                    // the ellipsis says so — and there is nothing to look for.
                    .filter(value -> !value.contains("…"))
                    .toList());
        }
        return listed;
    }

    /** The place a row points at: its first backticked token, or the cell itself. */
    private static String placeOf(String cell) {
        return QUOTED.matcher(cell).results().findFirst()
                .map(match -> match.group(1))
                .orElse(cell.strip());
    }

    private static String report(Map<String, String> entries) {
        StringBuilder report = new StringBuilder();
        entries.forEach((where, reason) -> report.append("  `").append(where).append("` — ")
                .append(reason).append(System.lineSeparator()));
        return report.toString();
    }

    /** Every bare string literal an entry produces — a constant, not a read. */
    static List<String> constantsOf(JsonNode entry) {
        List<String> constants = new ArrayList<>();
        entry.forEach(one -> {
            String expression = one.path("expression").asText("").strip();
            if (expression.matches("^'[^']*'$")) {
                constants.add(expression.substring(1, expression.length() - 1));
            }
        });
        return constants;
    }

    private static final java.util.regex.Pattern QUOTED =
            java.util.regex.Pattern.compile("`([^`]+)`");

    // ----------------------------------------------------------------- reading

    JsonNode selection() {
        return document().get("selections").get(selectionLabel());
    }

    ObjectNode nativeScope(String side) {
        return (ObjectNode) selection().get("scope").get(side);
    }

    JsonNode mappings(String side) {
        return selection().get("mappings").get(side);
    }

    ObjectNode enumMap() {
        return (ObjectNode) mappings("B").get("enumMap");
    }

    /** Every {@code onUnmapped} in a side, wherever the schema allows one. */
    private static void walkPolicies(JsonNode side, String where, List<String> withDefaults) {
        side.path("canonFields").properties().forEach(entry -> {
            if ("defaultValue".equals(entry.getValue().path("onUnmapped").path("policy").asText())) {
                withDefaults.add(where + ", поле `" + entry.getKey() + "`");
            }
        });
        for (String section : List.of("read", "write")) {
            side.path(section).properties().forEach(entry -> entry.getValue().forEach(one -> {
                if ("defaultValue".equals(one.path("onUnmapped").path("policy").asText())) {
                    withDefaults.add(where + ", секция " + section + ", поле `"
                            + entry.getKey() + "`");
                }
            }));
        }
    }

    /** Every native field an entry addresses, in every spelling the schema allows. */
    private static Set<String> addressedFields(JsonNode entry) {
        Set<String> addressed = new LinkedHashSet<>();
        if (entry == null) {
            return addressed;
        }
        if (entry.isTextual()) {
            addressed.add(entry.asText());
            return addressed;
        }
        for (JsonNode one : entry) {
            if (one.hasNonNull("nativeField")) {
                addressed.add(one.get("nativeField").asText());
            }
            one.path("nativeFields").forEach(name -> addressed.add(name.asText()));
        }
        return addressed;
    }

    /** An object's values, as text. */
    static List<String> textsOfValues(JsonNode object) {
        List<String> values = new ArrayList<>();
        object.forEach(value -> values.add(value.asText()));
        return values;
    }

    private static List<String> textsOf(JsonNode array) {
        List<String> values = new ArrayList<>();
        ((ArrayNode) array).forEach(value -> values.add(value.asText()));
        return values;
    }

    private static Set<String> names(JsonNode subtree) {
        Set<String> names = new LinkedHashSet<>();
        subtree.fieldNames().forEachRemaining(names::add);
        return names;
    }
}
