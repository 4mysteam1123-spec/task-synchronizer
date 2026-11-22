package org.tasksyncronizer.app;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * The three statements every flow of the pair «Сфера.Задачи» ↔ Microsoft TFS
 * makes, and that only a run can make: a status string shared by two work item
 * types gives two canonical values (TSP-4.1/4.2, TSK-7.1), a type the inline
 * table misses means an <em>uncreated</em> record rather than a wrong one
 * (TSP-16.3, TSK-6.1), and an empty pair dictionary stops creation altogether —
 * which is the state every one of these flows ships in (TSP-18.3, TSK-6).
 *
 * <p><b>One implementation over the flows of the pair</b> (D-P4, D-P18). None
 * of the three is a fact about one team project: the status key is the pair's (the dictionary is shared by every flow spanning
 * these two connectors, D136), the type table is required of every document
 * (TSP-16.1), and the dictionary ships empty in all of them because the right
 * half of a correspondence is a code of a «Сфера» installation nobody has
 * chosen. Copied per flow, an edit to one of them reaches one flow and the
 * others go on passing about a slightly different claim — the failure D-P18
 * names, and the one this class exists to make impossible.
 *
 * <p>What is <em>not</em> here is a flow's own statement: a rule that suppresses
 * records taken out in TFS is {@code Products}'s, and the type table carrying
 * «Сфера» codes rather than the registry's template labels is {@code KAVKIS}'s.
 * Those stay in the flow's own test.
 */
abstract class FlowRunCheck extends FlowRunHarness {

    /**
     * Two work item types of the selection that share one native state, and the
     * canonical status each is expected to become.
     *
     * <p>Not a detail of the fixture: it is the whole of the composite key. A
     * simple key would have to map that one state onto one canonical value,
     * collapsing two native values into one — exactly the irreversibility D44
     * refuses.
     */
    record OneStateInTwoTypes(String firstType, String secondType, String state,
                              String firstStatus, String secondStatus) {
    }

    /** This flow's instance of that pair of types. */
    abstract OneStateInTwoTypes oneStateInTwoTypes();

    /**
     * A type of the selection to take out of the inline table, so the miss can
     * be observed at all: the shipped document cannot be in that state — the
     * shape check holds it to naming every type — so the situation is reachable
     * only by removing an entry.
     */
    abstract String typeOutsideTheTypeTable();

    @Test
    @DisplayName("TSP-4.1/4.2, TSK-7.1: one status string in two types gives two canonical values")
    void theCompositeKeyKeepsTwoTypesApartWithoutAProjectDiscriminator() {
        OneStateInTwoTypes types = oneStateInTwoTypes();
        int first = seedInState(types.firstType(), types.state());
        int second = seedInState(types.secondType(), types.state());

        start();
        // Нативная половина — «тип/статус», без имени командного проекта: справочник
        // один на пару систем, и `Task/Active` соседнего проекта будет этой же записью,
        // а не второй (TSK-7). Признак проекта дал бы две половины с одним каноническим
        // значением, что справочник отклоняет тем же ограничением (ENM-3).
        seedDictionary(Map.of(
                "area", Map.of(areaPath(), spaceCode()),
                "status", Map.of(
                        types.firstType() + "/" + types.state(), types.firstStatus(),
                        types.secondType() + "/" + types.state(), types.secondStatus())));
        UUID flowId = Flows.started(context, document());

        await().atMost(Duration.ofSeconds(90)).untilAsserted(() ->
                assertThat(syncedPairs(flowId)).hasSize(2));

        Map<String, String> statusByTitle = new LinkedHashMap<>();
        sfera.creationBodies().forEach(body ->
                statusByTitle.put(body.path("name").asText(), body.path("status").asText()));
        assertThat(statusByTitle)
                .as("одна и та же строка статуса у двух типов даёт разные канонические значения,"
                        + " и обратный перевод каждого даёт свой тип — что и делает таблицу"
                        + " обратимой (D44). Простой ключ схлопнул бы `%s` на одно значение",
                        types.state())
                .containsEntry(titleOf(types.firstType()), types.firstStatus())
                .containsEntry(titleOf(types.secondType()), types.secondStatus());
        assertThat(tfs.item(first))
                .as("и в TFS обе записи на месте: секции записи у этой стороны нет вовсе")
                .isPresent();
        assertThat(tfs.item(second)).isPresent();
    }

    @Test
    @DisplayName("TSP-16.3, TSK-6.1: a type the type table misses means an uncreated record, not a wrong one")
    void aTypeOutsideTheTypeTableStopsTheCreationRatherThanGuessingOne() {
        String type = typeOutsideTheTypeTable();
        int workItem = tfs.seed(teamProject(), type, NOON, Map.of(
                "System.Title", "Запись, чей тип из таблицы убрали",
                "System.AreaPath", areaPath()));

        ObjectNode document = document();
        ((ObjectNode) document.get("selections").get(selectionLabel())
                .get("mappings").get("B").get("enumMap").get("type")).remove(type);

        start();
        seedTheAreaTheFixtureCarries();
        UUID flowId = Flows.started(context, document);

        await().during(Duration.ofSeconds(10)).atMost(Duration.ofSeconds(40)).untilAsserted(() ->
                assertThat(sfera.creationBodies())
                        .as("промах по таблице типов — не потерянное поле, а несозданная запись:"
                                + " тип уходит в политику неотображённого значения, а тип сущности"
                                + " «Сферы» обязателен при создании. Записи не того типа при этом"
                                + " не появляется — умолчание не подставляется ни для одного поля,"
                                + " и повторяется это на каждом такте, а не создаётся"
                                + " «как-нибудь»")
                        .isEmpty());
        assertThat(syncedPairs(flowId)).isEmpty();
        assertThat(tfs.item(workItem)).isPresent();
    }

    @Test
    @DisplayName("TSP-18.3, TSK-6: with the pair dictionary empty, no record of any type is created")
    void anEmptyDictionaryStopsCreationAtTheFieldThatIsMandatory() {
        OneStateInTwoTypes types = oneStateInTwoTypes();
        seedInState(types.firstType(), types.state());

        start();
        // Намеренно без наполнения справочника: это состояние, в котором изменение
        // отгружается — правая половина каждого соответствия есть код установки
        // «Сферы», которой никто не выбирал (TSP-18, TSK-6, D-P12).
        UUID flowId = Flows.started(context, document());

        await().during(Duration.ofSeconds(10)).atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                assertThat(syncedPairs(flowId))
                        .as("`area` резолвится справочником пары и обязателен при создании"
                                + " в «Сфере», поэтому при пустом справочнике не создаётся"
                                + " ни одна запись ни одного типа. Это предусловие включения,"
                                + " а не дефект")
                        .isEmpty());
        assertThat(sfera.creationBodies())
                .as("отказ приёмника, а не молчаливая потеря поля: `area` обязателен,"
                        + " и его отсутствие роняет создание целиком")
                .isEmpty();
    }

    private int seedInState(String workItemType, String state) {
        return tfs.seed(teamProject(), workItemType, NOON, Map.of(
                "System.Title", titleOf(workItemType),
                "System.State", state,
                "System.AreaPath", areaPath()));
    }

    /** A title naming the type, so a creation can be attributed to the record it came from. */
    private static String titleOf(String workItemType) {
        return "Запись типа " + workItemType;
    }
}
