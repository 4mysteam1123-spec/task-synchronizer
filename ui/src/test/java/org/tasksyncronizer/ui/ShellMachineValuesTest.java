package org.tasksyncronizer.ui;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Что оболочка набирает моноширинным, а что — нет.
 *
 * <p>Это правило ОБОЛОЧКИ, а не оформление, и потому обязано иметь здесь тест:
 * какие колонки таблицы машинные, решает {@code app.js} третьим аргументом
 * {@code appendRow}, и решение это не записано больше нигде — ни в разметке, ни
 * в таблице стилей. Вставка колонки без правки массива индексов сдвигает набор
 * <b>молча</b>: отметка времени становится моноширинной, идентификатор —
 * пропорциональным, и ошибки при этом не возникает.
 *
 * <p>Чего тест не проверяет: как выглядит моноширинный набор. Это оформление, и
 * живёт оно в {@code app.css}. Проверяется одно — что оболочка пометила машинным
 * ровно то, что машинное: идентификаторы записей, коды причин и состояний,
 * нативные имена полей и ключи выборок сверяют глазами и переносят в psql, где
 * имени потока нет (UI-22), — а подписи, обороты «(платформа)» и оговорки в
 * скобках переносить некуда.
 */
class ShellMachineValuesTest {

    private static final String NAMED = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
    private static final String UNNAMED = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb";
    private static final String PAIR = "cccccccc-cccc-cccc-cccc-cccccccccccc";

    private static final String LABEL = "sferaTasks ↔ msTfs · products";

    // ------------------------------------------------- ярлык против имени

    @Test
    @DisplayName("UI-22: ярлык из документа набран машинным, имя человека — нет")
    void theDerivedLabelIsMachineSetAndAHumanGivenNameIsNot() {
        try (BrowserlessShell shell = deployment().loaded().loggedIn()) {
            assertThat(shell.monoTextsIn("health-tbody"))
                    .as("ярлык склеен из имён коннекторов и ключей выборок — из машинных значений"
                            + " документа, и шрифт говорит это до того, как прочитана оговорка"
                            + " рядом")
                    .contains(LABEL)
                    .as("имя, данное человеком, машинным значением не становится: иначе оба"
                            + " способа назвать поток читаются как один")
                    .doesNotContain("Продукты")
                    .as("оговорка — текст для человека, и переносить её некуда")
                    .noneMatch(text -> text.contains("имя не задано"));
        }
    }

    @Test
    @DisplayName("UI-22: заглушка на месте ярлыка — не ярлык, и машинным не набирается")
    void thePlaceholderStandingWhereALabelWouldBeIsNotMachineSet() {
        // Здоровье не прочитано — составных ярлыка у оболочки нет, и на его
        // месте стоит «…». Ветка та же, что у ярлыка, а значение — другое.
        try (BrowserlessShell shell = deployment()
                .answeringInstead("GET", "/api/console/health", 500, "{\"reason\":\"NO\"}")
                .loaded()
                .loggedIn()) {

            assertThat(shell.rowText("flows-tbody", 1)).contains("…");
            assertThat(shell.monoTextsIn("flows-tbody"))
                    .as("решение принято на ветке `else`, а не на том, что в ней оказалось, —"
                            + " ровно тот разъезд «по значениям», о котором предупреждает"
                            + " докстрока `appendRow`")
                    .doesNotContain("…");
        }
    }

    @Test
    @DisplayName("UI-22: «документ ничего не называет» — тоже текст для человека")
    void theSentenceSaidWhenTheDocumentNamesNothingIsNotMachineSet() {
        try (BrowserlessShell shell = deployment()
                .answeringInstead("GET", "/api/console/health", 200,
                        "[" + health(NAMED, "\"Продукты\"") + ","
                                + "{\"flowId\":\"" + UNNAMED + "\",\"name\":null"
                                + ",\"sideConnectors\":[],\"selectionKeys\":[]"
                                + ",\"desiredState\":\"STOPPED\",\"configVersion\":7"
                                + ",\"incidentsOpen\":0,\"incidentsOpenFlowLevel\":0"
                                + ",\"causesOpen\":0,\"worstCausePairs\":0"
                                + ",\"thresholdPairsPerCause\":null,\"decisionsPending\":0"
                                + ",\"pairs\":0,\"pairsByState\":{},\"recordsRead\":0"
                                + ",\"recordsWritten\":0,\"sidesDrained\":0,\"sidesWithProgress\":0"
                                + ",\"oldestWatermark\":null,\"lastPolledAt\":null"
                                + ",\"stoppedByPlatform\":false}]")
                .loaded()
                .loggedIn()) {

            assertThat(shell.rowText("health-tbody", 1)).contains("документ ничего не называет");
            assertThat(shell.monoTextsIn("health-tbody"))
                    .doesNotContain("документ ничего не называет");
        }
    }

    @Test
    @DisplayName("UI-22: тот же ярлык набран тем же шрифтом и в заголовке экрана потока")
    void theSameLabelIsSetInTheSameFontOnTheFlowScreen() {
        try (BrowserlessShell shell = deployment().loaded().loggedIn()) {
            shell.clickInRow("health-tbody", 1, "Открыть");
            assertThat(shell.text("flow-title")).isEqualTo(LABEL);
            assertThat(shell.monoTextsIn("flow-title"))
                    .as("склейка одна (UI-22), и разный набор говорил бы «машинное значение» на"
                            + " одном экране и «имя человека» на другом про одну и ту же строку —"
                            + " там, где ярлык крупнее всего")
                    .containsExactly(LABEL);

            shell.click("nav-health");
            shell.clickInRow("health-tbody", 0, "Открыть");
            assertThat(shell.text("flow-title")).isEqualTo("Продукты");
            assertThat(shell.monoTextsIn("flow-title"))
                    .as("имя, данное человеком, машинным не становится и на этом экране")
                    .isEmpty();
        }
    }

    // ------------------------------------------------- колонки таблиц

    @Test
    @DisplayName("UI-22: в списке инцидентов машинным набраны причина, обе записи и подробность")
    void theIncidentListMarksTheCauseTheRecordsAndTheDetail() {
        try (BrowserlessShell shell = openedFlowWithIncidents()) {
            assertThat(shell.monoTextsIn("incidents-tbody"))
                    .as("код причины и идентификатор записи — то, с чем оператор уходит в psql")
                    .contains("VALUE_NOT_MAPPED", "OWN-7")
                    .as("уровень инцидента — подпись: «пара» и «поток» в psql не ищут")
                    .doesNotContain("пара", "поток")
                    .as("«когда» — не машинное значение: watermark копируют, отметку времени"
                            + " инцидента читают")
                    .doesNotContain("2026-09-07T13:00:00Z");
        }
    }

    @Test
    @DisplayName("UI-22: в журнале машинным набран код действия, а «версия N» — нет")
    void theJournalMarksTheActionCodeAndNotTheVersionLine() {
        try (BrowserlessShell shell = openedFlowWithIncidents()) {
            shell.click("tab-journal");

            assertThat(shell.monoTextsIn("journal-tbody"))
                    .as("`operator_journal.action` — код с закрытым check-ограничением, и в каждой"
                            + " другой таблице этого же экрана такой код набран моноширинным")
                    .contains("FLOW_STOPPED_BY_PLATFORM")
                    .as("колонка СМЕШАННАЯ: у строк истории документа в ней стоит текст для"
                            + " человека, и разметка здесь построчная, а не на таблицу")
                    .doesNotContain("версия 7")
                    .as("действующее лицо и источник строки — подписи")
                    .doesNotContain("(платформа)", "журнал", "история документа");
        }
    }

    @Test
    @DisplayName("UI-22: в раскладке пар машинным набрано состояние, а не число пар")
    void theStateBreakdownMarksTheStateAndNotTheCount() {
        try (BrowserlessShell shell = openedFlowWithIncidents()) {
            shell.click("tab-progress");

            assertThat(shell.monoTextsIn("pairs-tbody"))
                    .contains("SYNCED")
                    .as("число пар в psql не переносят")
                    .doesNotContain("41");
        }
    }

    @Test
    @DisplayName("UI-22: на карточке пары машинным набраны каноническое поле и его значение")
    void thePairCardMarksTheCanonicalFieldAndItsValue() {
        try (BrowserlessShell shell = openedCard()) {
            assertThat(shell.monoTextsIn("pair-snapshot-tbody"))
                    .as("имя канонического поля и его значение сверяют с жалобой инцидента рядом")
                    .containsExactly("title", "\"веха\"");
            assertThat(shell.monoTextsIn("pair-incidents-tbody"))
                    .contains("FIELD_MISSING")
                    .as("«когда» — не машинное значение")
                    .doesNotContain("2026-09-07T11:00:00Z");
        }
    }

    @Test
    @DisplayName("UI-22: во вложениях машинным набраны сторона, имя файла и идентификатор")
    void thePairAttachmentsMarkTheSideTheFileNameAndTheIdentifier() {
        try (BrowserlessShell shell = openedCard()) {
            assertThat(shell.monoTextsIn("pair-attachments-tbody"))
                    .as("строку `attachment_ref` в psql ищут по стороне и идентификатору, а имя"
                            + " файла сверяют с тем, что показывает внешняя система")
                    .containsExactly("A", "waiting.log", "storage-1")
                    .as("размер и состояние — текст для человека: «система не сообщила» и «ждёт"
                            + " переноса» переносить некуда")
                    .noneMatch(text -> text.contains("Б") || text.contains("ждёт"));
        }
    }

    // ------------------------------------------------------------------ сцена

    private static BrowserlessShell openedFlowWithIncidents() {
        BrowserlessShell shell = deployment()
                .answering("GET", "/api/console/flows/" + NAMED + "/incidents", 200, INCIDENTS)
                .answering("GET", "/api/console/flows/" + NAMED + "/progress", 200, PROGRESS)
                .answering("GET", "/api/console/flows/" + NAMED + "/journal", 200, JOURNAL)
                .answering("GET", "/api/admin/flows/" + NAMED + "/configuration/revisions",
                        200, REVISIONS)
                .loaded()
                .loggedIn();
        shell.clickInRow("health-tbody", 0, "Открыть");
        shell.click("tab-incidents");
        return shell;
    }

    private static BrowserlessShell openedCard() {
        BrowserlessShell shell = deployment()
                .answering("GET", "/api/console/pairs?identifier=WI-48213", 200, FOUND)
                .answering("GET", "/api/console/pairs/" + PAIR, 200, CARD)
                .loaded()
                .loggedIn();
        shell.type("pair-search-input", "WI-48213");
        shell.click("pair-search-button");
        shell.clickInRow("pair-search-tbody", 0, "Карточка");
        return shell;
    }

    private static BrowserlessShell deployment() {
        return BrowserlessShell.served()
                .answering("GET", "/api/console/health", 200,
                        "[" + health(NAMED, "\"Продукты\"") + "," + health(UNNAMED, "null") + "]")
                .answering("GET", "/api/admin/flows", 200,
                        "[" + summary(NAMED, "\"Продукты\"") + "," + summary(UNNAMED, "null") + "]")
                .answering("GET", "/api/admin/flows/" + NAMED, 200, summary(NAMED, "\"Продукты\""))
                .answering("GET", "/api/admin/flows/" + UNNAMED, 200, summary(UNNAMED, "null"))
                .answering("GET", "/api/admin/flows/" + NAMED + "/configuration", 200, DOCUMENT,
                        "X-Flow-Config-Version", "7")
                .answering("GET", "/api/admin/flows/" + UNNAMED + "/configuration", 200, DOCUMENT,
                        "X-Flow-Config-Version", "7");
    }

    private static final String DOCUMENT = """
            {"sides":{"A":{"connector":"sferaTasks","own":true},"B":{"connector":"msTfs"}},\
"selections":{"products":{}}}""";

    private static final String INCIDENTS = "[{\"id\":\"11111111-1111-1111-1111-111111111111\","
            + "\"flowId\":\"" + NAMED + "\",\"selection\":\"products\",\"pairId\":\"" + PAIR + "\","
            + "\"side\":\"A\",\"externalIdA\":\"OWN-7\",\"externalIdB\":\"WI-48213\","
            + "\"classifier\":\"VALUE_NOT_MAPPED\","
            + "\"detail\":{\"fields\":{\"nativeField\":\"titel\"}},\"occurrences\":3,"
            + "\"firstSeenAt\":\"2026-09-07T10:00:00Z\",\"lastSeenAt\":\"2026-09-07T13:00:00Z\","
            + "\"open\":true,\"closedAt\":null,\"configVersion\":7}]";

    private static final String PROGRESS = "{\"flowId\":\"" + NAMED + "\","
            + "\"pairsByState\":{\"SYNCED\":41},"
            + "\"loads\":[],\"watermarks\":[],\"linksWaitForEverySelection\":true}";

    private static final String JOURNAL = "[{\"id\":\"44444444-4444-4444-4444-444444444444\","
            + "\"flowId\":\"" + NAMED + "\",\"at\":\"2026-09-05T12:06:00Z\","
            + "\"action\":\"FLOW_STOPPED_BY_PLATFORM\",\"actor\":null,"
            + "\"reason\":\"one cause on too many records\"}]";

    private static final String REVISIONS =
            "[{\"version\":7,\"createdAt\":\"2026-09-05T11:00:00Z\"}]";

    private static final String FOUND = "{\"identifier\":\"WI-48213\",\"total\":1,"
            + "\"pairs\":[{\"pairId\":\"" + PAIR + "\",\"flowId\":\"" + NAMED + "\","
            + "\"selection\":\"products\",\"matchedSides\":[\"B\"],\"externalIdA\":\"OWN-7\","
            + "\"externalIdB\":\"WI-48213\",\"state\":\"SYNCED\"}],"
            + "\"incidents\":[],\"searchedIn\":[\"PAIRS_OF_EVERY_FLOW\"],"
            + "\"limitations\":[],\"readAt\":\"2026-09-07T12:00:00Z\"}";

    private static final String CARD = "{\"pairId\":\"" + PAIR + "\",\"flowId\":\"" + NAMED + "\","
            + "\"selection\":\"products\",\"state\":\"SYNCED\",\"deferredFrom\":null,"
            + "\"stateEnteredAt\":\"2026-09-06T10:00:00Z\",\"flowIsRunning\":true,"
            + "\"sideA\":{\"side\":\"A\",\"externalId\":\"OWN-7\",\"url\":null,\"urlAtIncident\":null},"
            + "\"sideB\":{\"side\":\"B\",\"externalId\":\"WI-48213\",\"url\":null,\"urlAtIncident\":null},"
            + "\"snapshot\":{\"canonVersion\":1,\"fields\":{\"title\":\"веха\"}},"
            + "\"waits\":[],\"links\":null,"
            + "\"attachments\":[{\"side\":\"A\",\"externalId\":\"storage-1\","
            + "\"fileName\":\"waiting.log\",\"contentType\":\"text/plain\","
            + "\"sizeBytes\":25,\"sha256\":\"abc\",\"state\":\"WAITING\","
            + "\"closedReason\":null,\"observedSize\":null}],"
            + "\"openIncidents\":[{\"id\":\"55555555-5555-5555-5555-555555555555\","
            + "\"classifier\":\"FIELD_MISSING\",\"occurrences\":2,"
            + "\"lastSeenAt\":\"2026-09-07T11:00:00Z\","
            + "\"detail\":{\"fields\":{\"nativeField\":\"titel\"}}}],"
            + "\"closedIncidents\":0,\"skipReevaluation\":null,"
            + "\"pendingReadings\":[],\"addressesDeclared\":true,"
            + "\"readAt\":\"2026-09-07T12:00:00Z\"}";

    private static String health(String flowId, String name) {
        return "{\"flowId\":\"" + flowId + "\",\"name\":" + name
                + ",\"sideConnectors\":[\"sferaTasks\",\"msTfs\"],\"selectionKeys\":[\"products\"]"
                + ",\"desiredState\":\"STOPPED\",\"configVersion\":7"
                + ",\"incidentsOpen\":1,\"incidentsOpenFlowLevel\":0,\"causesOpen\":1"
                + ",\"worstCausePairs\":1,\"thresholdPairsPerCause\":null"
                + ",\"decisionsPending\":0,\"pairs\":41"
                + ",\"pairsByState\":{\"SYNCED\":41}"
                + ",\"recordsRead\":41,\"recordsWritten\":41"
                + ",\"sidesDrained\":2,\"sidesWithProgress\":2"
                + ",\"oldestWatermark\":null,\"lastPolledAt\":null,\"stoppedByPlatform\":false}";
    }

    private static String summary(String flowId, String name) {
        return "{\"flowId\":\"" + flowId + "\",\"name\":" + name
                + ",\"desiredState\":\"STOPPED\",\"configured\":true,\"configVersion\":7"
                + ",\"schedule\":[]}";
    }
}
