package org.tasksyncronizer.ui;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Исследование пары в оболочке: поиск верхнего уровня и карточка (UI-15,
 * INSP-1 — INSP-13, OPS-19).
 *
 * <p>Проверяется здесь по той же причине, по которой вообще заведён стенд:
 * отказы этих правил не видны. Карточка, обновившаяся сама, уводит переход на
 * строку, которой уже нет, а переходы отсюда ведут во внешние системы — то есть
 * промах стоит открытой не той записи. Живое чтение, случившееся при открытии
 * карточки, ломает её ровно в том случае, ради которого её открыли.
 */
class ShellPairInspectionTest {

    private static final String FLOW = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
    private static final String PAIR = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb";
    private static final String OTHER_PAIR = "cccccccc-cccc-cccc-cccc-cccccccccccc";

    private static final String FOUND = "{\"identifier\":\"WI-48213\",\"total\":2,"
            + "\"pairs\":[{\"pairId\":\"" + PAIR + "\",\"flowId\":\"" + FLOW + "\","
            + "\"selection\":\"task\",\"matchedSides\":[\"B\"],\"externalIdA\":\"OWN-7\","
            + "\"externalIdB\":\"WI-48213\",\"state\":\"DEFERRED\"},"
            + "{\"pairId\":\"" + OTHER_PAIR + "\",\"flowId\":\"" + FLOW + "\","
            + "\"selection\":\"task\",\"matchedSides\":[\"A\"],\"externalIdA\":\"WI-48213\","
            + "\"externalIdB\":null,\"state\":\"PENDING\"}],"
            + "\"incidents\":[],\"searchedIn\":[\"PAIRS_OF_EVERY_FLOW\",\"OPEN_INCIDENTS\"],"
            + "\"limitations\":[\"FLOW_LEVEL_INCIDENTS_CARRY_NO_IDENTIFIER\","
            + "\"CLOSED_INCIDENTS_ARE_NOT_SEARCHED\"],\"readAt\":\"2026-09-07T12:00:00Z\"}";

    private static final String NOTHING = "{\"identifier\":\"WI-1\",\"total\":0,\"pairs\":[],"
            + "\"incidents\":[],\"searchedIn\":[\"PAIRS_OF_EVERY_FLOW\",\"OPEN_INCIDENTS\"],"
            + "\"limitations\":[\"FLOW_LEVEL_INCIDENTS_CARRY_NO_IDENTIFIER\"],"
            + "\"readAt\":\"2026-09-07T12:00:00Z\"}";

    private static final String CARD = "{\"pairId\":\"" + PAIR + "\",\"flowId\":\"" + FLOW + "\","
            + "\"selection\":\"task\",\"state\":\"DEFERRED\",\"deferredFrom\":\"PENDING\","
            + "\"stateEnteredAt\":\"2026-09-06T10:00:00Z\",\"flowIsRunning\":true,"
            + "\"sideA\":{\"side\":\"A\",\"externalId\":\"OWN-7\","
            + "\"url\":\"https://sfera.example.com/tasks/OWN-7\",\"urlAtIncident\":null},"
            + "\"sideB\":{\"side\":\"B\",\"externalId\":\"WI-48213\",\"url\":null,"
            + "\"urlAtIncident\":null},"
            + "\"snapshot\":{\"canonVersion\":1,\"fields\":{\"title\":\"веха\"},"
            + "\"linksWritten\":true,\"links\":{\"written\":true,"
            + "\"targets\":{\"parent\":[\"11111111-1111-1111-1111-111111111111\"]}}},"
            + "\"waits\":[{\"id\":\"44444444-4444-4444-4444-444444444444\",\"pairId\":\"" + PAIR
            + "\",\"dependency\":\"link:B:WI-77\",\"recordedAt\":\"2026-09-06T10:00:00Z\"}],"
            + "\"links\":[{\"sourceSide\":\"A\",\"origin\":\"LOAD\","
            + "\"owed\":{\"parent\":[\"OWN-77\"]}}],"
            + "\"attachments\":["
            + "{\"side\":\"A\",\"externalId\":\"storage-1\",\"fileName\":\"waiting.log\","
            + "\"contentType\":\"text/plain\",\"sizeBytes\":25,\"sha256\":\"abc\","
            + "\"state\":\"WAITING\",\"closedReason\":null,\"observedSize\":null},"
            + "{\"side\":\"A\",\"externalId\":\"storage-2\",\"fileName\":\"held.log\","
            + "\"contentType\":\"text/plain\",\"sizeBytes\":30,\"sha256\":\"def\","
            + "\"state\":\"HELD_BY_AN_INCIDENT\",\"closedReason\":null,\"observedSize\":null},"
            + "{\"side\":\"A\",\"externalId\":\"storage-3\",\"fileName\":\"huge.bin\","
            + "\"contentType\":\"application/octet-stream\",\"sizeBytes\":-1,\"sha256\":null,"
            + "\"state\":\"CLOSED_BY_THE_LIMIT\",\"closedReason\":\"TOO_LARGE\","
            + "\"observedSize\":300000000}],"
            + "\"openIncidents\":[],\"closedIncidents\":2,\"skipReevaluation\":null,"
            + "\"pendingReadings\":[],\"addressesDeclared\":true,"
            + "\"readAt\":\"2026-09-07T12:00:00Z\"}";

    private static final String LIVE = "{\"pairId\":\"" + PAIR + "\","
            + "\"sideA\":{\"side\":\"A\",\"outcome\":\"ANSWERED\",\"externalId\":\"OWN-7\","
            + "\"updatedAt\":\"2026-09-06T10:00:00Z\",\"payload\":{\"name\":\"веха\"}},"
            + "\"sideB\":{\"side\":\"B\",\"outcome\":\"ACCESS_DENIED\",\"externalId\":\"WI-48213\","
            + "\"detail\":\"403\"},\"readAt\":\"2026-09-07T12:05:00Z\"}";

    /**
     * Ответ, о котором разобранный объект JavaScript соврал бы дважды: вынес бы
     * вперёд ключи, похожие на целые числа, и округлил бы целое длиннее 2^53.
     */
    private static final String LIVE_IN_SYSTEM_ORDER = "{\"pairId\":\"" + PAIR + "\","
            + "\"sideA\":{\"side\":\"A\",\"outcome\":\"ANSWERED\",\"externalId\":\"OWN-7\","
            + "\"updatedAt\":\"2026-09-06T10:00:00Z\","
            + "\"payload\":{\"name\":\"веха\",\"10\":\"десять\",\"2\":\"два\","
            + "\"id\":9007199254740993}},"
            + "\"sideB\":{\"side\":\"B\",\"outcome\":\"ACCESS_DENIED\",\"externalId\":\"WI-48213\","
            + "\"detail\":\"403\"},\"readAt\":\"2026-09-07T12:05:00Z\"}";

    private static final String LIVE_REFUSED = "{\"pairId\":\"" + PAIR + "\","
            + "\"sideA\":{\"side\":\"A\",\"outcome\":\"ACCESS_DENIED\",\"externalId\":\"OWN-7\","
            + "\"detail\":\"403\"},"
            + "\"sideB\":{\"side\":\"B\",\"outcome\":\"SYSTEM_UNAVAILABLE\",\"externalId\":\"WI-48213\"},"
            + "\"readAt\":\"2026-09-07T12:10:00Z\"}";

    @Test
    @DisplayName("UI-15.1: поиск доступен, не требуя сначала выбрать поток")
    void theSearchIsReachableWithoutOpeningAFlow() {
        try (BrowserlessShell shell = shell()) {
            shell.type("pair-search-input", "WI-48213");
            shell.click("pair-search-button");

            assertThat(shell.rowCount("pair-search-tbody")).isEqualTo(2);
            assertThat(shell.rowText("pair-search-tbody", 0)).contains("WI-48213").contains("DEFERRED");
            assertThat(shell.text("pair-search-summary"))
                    .as("молчание о полноте на экране поиска читается как полнота (INSP-2)")
                    .contains("2");
            assertThat(shell.text("pair-search-summary"))
                    .as("ответ обязан называть, где искали, и чего этот путь не находит")
                    .contains("инцидент")
                    .contains("уровня потока");
        }
    }

    @Test
    @DisplayName("UI-26.3: карточка называет сторону и момент долга, и что у остановленного потока его не исполнят")
    void anOwedRereadIsNotedOnTheCardAndAStoppedFlowIsSaid() {
        String owed = CARD
                .replace("\"flowIsRunning\":true", "\"flowIsRunning\":false")
                .replace("\"skipReevaluation\":null,", "\"skipReevaluation\":null,\"rereadsOwed\":["
                        + "{\"side\":\"B\",\"since\":\"2026-09-07T12:04:00Z\",\"flowIsRunning\":false,"
                        + "\"willBeReread\":false,\"waitsForTheFlowToStart\":true}],");
        try (BrowserlessShell shell = shell(owed)) {
            shell.type("pair-search-input", "WI-48213");
            shell.click("pair-search-button");
            shell.clickInRow("pair-search-tbody", 0, "Карточка");

            assertThat(shell.hidden("pair-state-note")).isFalse();
            assertThat(shell.text("pair-state-note"))
                    .contains("B")
                    .contains("2026-09-07T12:04:00Z")
                    .contains("Перечитывания не будет, пока поток не запустят");
        }
    }

    @Test
    @DisplayName("INSP-15.1: три состояния вложения различимы, потому что ведут в разные места")
    void theThreeStatesOfAnAttachmentAreToldApart() {
        try (BrowserlessShell shell = shell()) {
            shell.type("pair-search-input", "WI-48213");
            shell.click("pair-search-button");
            shell.clickInRow("pair-search-tbody", 0, "Карточка");

            assertThat(shell.rowCount("pair-attachments-tbody")).isEqualTo(3);
            assertThat(shell.rowText("pair-attachments-tbody", 0))
                    .contains("waiting.log")
                    .contains("ждёт переноса");
            assertThat(shell.rowText("pair-attachments-tbody", 1))
                    .as("не переедет, пока инцидент не решён — и решение оператора его чинит")
                    .contains("инцидент");
            assertThat(shell.rowText("pair-attachments-tbody", 2))
                    .as("не переедет, пока предел РАЗВЁРТЫВАНИЯ не поднимут выше наблюдённого"
                            + " размера, и решением оператора это не чинится — показанное так же,"
                            + " как предыдущее, оно отправило бы ждать того, чего не будет")
                    .contains("предел")
                    .contains("300000000");
        }
    }

    @Test
    @DisplayName("INSP-15.2: вложения показаны сторонами, и карточка не сводит их в соответствия")
    void attachmentsAreShownBySideAndNotReducedToCorrespondences() {
        try (BrowserlessShell shell = shell()) {
            shell.type("pair-search-input", "WI-48213");
            shell.click("pair-search-button");
            shell.clickInRow("pair-search-tbody", 0, "Карточка");

            assertThat(shell.text("pair-attachments-note"))
                    .as("соответствие вычисляется по хэшу и не хранится, так что сведённый показ"
                            + " был бы вторым вычислением того, что вычисляет задание")
                    .contains("хэш");
            assertThat(shell.requestPaths())
                    .as("тем же одним ответом, что и остальная карточка (INSP-5)")
                    .filteredOn(path -> path.contains("attachment"))
                    .isEmpty();
        }
    }

    @Test
    @DisplayName("INSP-2: несколько попаданий поданы обычным результатом, без инцидентной лексики")
    void severalHitsAreNotCalledAnAmbiguity() {
        try (BrowserlessShell shell = shell()) {
            shell.type("pair-search-input", "WI-48213");
            shell.click("pair-search-button");

            assertThat(shell.text("pair-search-summary").toUpperCase())
                    .doesNotContain("AMBIGU")
                    .doesNotContain("НЕОДНОЗНАЧ");
        }
    }

    @Test
    @DisplayName("INSP-3.1: ничего не найдено — сказано, где искали, и предложен прогон")
    void nothingFoundNamesWhereItLookedAndOffersTheDryRun() {
        try (BrowserlessShell shell = shell()) {
            shell.type("pair-search-input", "WI-1");
            shell.click("pair-search-button");

            assertThat(shell.hidden("pair-search-empty")).isFalse();
            assertThat(shell.text("pair-search-empty"))
                    .contains("пробн")
                    .contains("прогон");
        }
    }

    @Test
    @DisplayName("UI-15: из строки поиска открывается карточка, адресованная идентификатором пары")
    void aSearchRowOpensTheCardByPairId() {
        try (BrowserlessShell shell = shell()) {
            shell.type("pair-search-input", "WI-48213");
            shell.click("pair-search-button");

            shell.clickInRow("pair-search-tbody", 0, "Карточка");

            assertThat(shell.hidden("view-pair")).isFalse();
            assertThat(shell.text("pair-title")).contains(PAIR);
            assertThat(shell.text("pair-state")).contains("DEFERRED");
            assertThat(shell.rowCount("pair-waits-tbody")).isEqualTo(1);
            assertThat(shell.rowText("pair-waits-tbody", 0)).contains("link:B:WI-77");
            assertThat(shell.rowCount("pair-snapshot-tbody")).isEqualTo(1);
            assertThat(shell.requestPaths()).anySatisfy(path ->
                    assertThat(path).contains("/api/console/pairs/" + PAIR));
        }
    }

    @Test
    @DisplayName("INSP-5: связи пары и то, что паре причитается, названы разными словами")
    void thePairsLinksAndWhatItIsOwedAreNamedApart() {
        try (BrowserlessShell shell = openedCard()) {
            assertThat(shell.text("pair-links-note"))
                    .as("две разные вещи: последнее взаимно согласованное состояние — и набор,"
                            + " который ещё не записан на противоположной стороне (LINK-24)")
                    .contains("Связи пары")
                    .contains("11111111-1111-1111-1111-111111111111")
                    .contains("Причитается")
                    .contains("OWN-77");
        }
    }

    @Test
    @DisplayName("INSP-5.3: связи, которых ещё не записывали, не показываются пустым набором")
    void linksThatWereNeverWrittenAreSaidInWordsRatherThanShownEmpty() {
        try (BrowserlessShell shell = openedCard(CARD.replace(
                "\"linksWritten\":true,\"links\":{\"written\":true,"
                        + "\"targets\":{\"parent\":[\"11111111-1111-1111-1111-111111111111\"]}}",
                "\"linksWritten\":false,\"links\":{\"written\":false,\"targets\":{}}"))) {

            assertThat(shell.text("pair-links-note"))
                    .as("пустой показ здесь — та же ошибка, ради которой карточка отказалась"
                            + " показывать пустые version_a/version_b")
                    .contains("ещё не записаны");
        }
    }

    @Test
    @DisplayName("INSP-11: адрес записи — ссылка; сторона без шаблона названа словом")
    void theRecordAddressIsALinkAndAMissingTemplateIsSaidInWords() {
        try (BrowserlessShell shell = openedCard()) {
            assertThat(shell.hrefsIn("pair-side-a"))
                    .containsExactly("https://sfera.example.com/tasks/OWN-7");
            assertThat(shell.text("pair-side-b"))
                    .as("пустое место читается как «адреса нет», а не как «шаблона для стороны нет»")
                    .contains("адрес не отрисован");
        }
    }

    @Test
    @DisplayName("UI-15.2/INSP-10: ни поиск, ни карточка не заводят таймера, и обе половины датированы")
    void neitherPanelRegistersATimerAndBothHalvesAreDated() {
        try (BrowserlessShell shell = openedCard()) {
            assertThat(shell.liveTimers())
                    .as("карточку открывают ответить на вопрос; перестроившись под курсором, она"
                            + " уводит переход на строку, которой уже нет")
                    .isZero();
            assertThat(shell.text("pair-stored-at")).contains("2026");

            int settled = shell.requestPaths().size();
            shell.tick();
            assertThat(shell.requestPaths()).hasSize(settled);
        }
    }

    @Test
    @DisplayName("INSP-8: живое чтение случается только отдельным действием, и коды не переводятся")
    void theLiveReadHappensOnlyOnItsOwnActionAndItsCodesAreNotTranslated() {
        try (BrowserlessShell shell = openedCard()) {
            assertThat(shell.requestPaths())
                    .as("открытие, идущее в обе системы, падало бы ровно на том случае, ради"
                            + " которого его открыли (INSP-8)")
                    .noneSatisfy(path -> assertThat(path).endsWith("/live"));

            shell.click("pair-live-button");

            assertThat(shell.text("pair-live-a")).contains("ANSWERED");
            assertThat(shell.text("pair-live-b")).contains("ACCESS_DENIED");
            assertThat(shell.text("pair-live-b"))
                    .as("отказ по учётным данным не читается как отсутствие записи (CONN-21)")
                    .doesNotContain("удал");
            assertThat(shell.text("pair-live-at")).contains("2026");
        }
    }

    @Test
    @DisplayName("UI-17.4: ответ стороны — в редакторе JSON только для чтения, в том виде, в каком его"
            + " отдала система")
    void anAnsweredSideIsShownInAReadOnlyJsonEditorAsTheSystemGaveIt() {
        try (BrowserlessShell shell = openedCard()) {
            shell.answeringInstead("GET", "/api/console/pairs/" + PAIR + "/live", 200,
                    LIVE_IN_SYSTEM_ORDER);

            shell.click("pair-live-button");

            assertThat(shell.editorTextIn("pair-live-a-payload"))
                    .as("с отступами, но из текста ответа, а не из объекта JavaScript: порядок"
                            + " ключей и длинное целое — те, что отдала система")
                    .isEqualTo("{\n"
                            + "  \"name\": \"веха\",\n"
                            + "  \"10\": \"десять\",\n"
                            + "  \"2\": \"два\",\n"
                            + "  \"id\": 9007199254740993\n"
                            + "}");
            assertThat(shell.editorOptionsIn("pair-live-a-payload"))
                    .as("карточка не предлагает ни одного действия (INSP-13), правка ответа"
                            + " системы в том числе")
                    .contains("\"readOnly\":true")
                    .contains("\"language\":\"json\"");
            assertThat(shell.hidden("pair-live-a-payload")).isFalse();
            assertThat(shell.hidden("pair-live-b-payload"))
                    .as("отказавшая сторона записи не отдала — и места под запись у неё нет")
                    .isTrue();
            assertThat(shell.text("pair-live-a")).contains("ANSWERED");
        }
    }

    @Test
    @DisplayName("UI-17.4: запись прошлого чтения не остаётся под исходом следующего")
    void anEarlierAnswerDoesNotStayUnderALaterOutcome() {
        try (BrowserlessShell shell = openedCard()) {
            shell.click("pair-live-button");
            assertThat(shell.hidden("pair-live-a-payload")).isFalse();

            shell.answeringInstead("GET", "/api/console/pairs/" + PAIR + "/live", 200, LIVE_REFUSED);
            shell.click("pair-live-button");

            assertThat(shell.text("pair-live-a")).contains("ACCESS_DENIED");
            assertThat(shell.hidden("pair-live-a-payload"))
                    .as("запись под исходом «в доступе отказано» читается как то, что система"
                            + " отдала сейчас")
                    .isTrue();
        }
    }

    @Test
    @DisplayName("INSP-13.1: карточка не предлагает ни одного действия над парой")
    void theCardOffersNoActionOverThePair() {
        try (BrowserlessShell shell = openedCard()) {
            assertThat(BrowserlessShell.shellSource("index.html"))
                    .as("экран, показывающий пару целиком, — самое соблазнительное место для"
                            + " кнопки «разорвать» (F13)")
                    .doesNotContain("Разорвать")
                    .doesNotContain("Переспарить");
        }
    }

    @Test
    @DisplayName("OPS-19.1/19.2: переход в карточку из строки инцидента, и его нет у инцидента потока")
    void theIncidentRowLeadsToTheCardOnlyWhenItNamesAPair() {
        try (BrowserlessShell shell = consoleOfAFlow()) {
            shell.click("tab-incidents");

            assertThat(shell.rowText("incidents-tbody", 0)).contains("Карточка пары");
            assertThat(shell.rowText("incidents-tbody", 1))
                    .as("инцидент уровня потока не относится ни к одной записи, и колонка пары у"
                            + " него пуста по построению (OPS-3)")
                    .doesNotContain("Карточка пары");

            shell.clickInRow("incidents-tbody", 0, "Карточка пары");

            assertThat(shell.hidden("view-pair")).isFalse();
            assertThat(shell.text("pair-title")).contains(PAIR);
        }
    }

    @Test
    @DisplayName("OPS-19: из раскладки пар по состояниям есть путь к карточке")
    void thePairsByStateRowLeadsToTheCard() {
        try (BrowserlessShell shell = consoleOfAFlow()) {
            shell.click("tab-progress");

            shell.clickInRow("pairs-tbody", 0, "Показать");

            assertThat(shell.rowCount("state-pairs-tbody")).isEqualTo(1);
            shell.clickInRow("state-pairs-tbody", 0, "Карточка");
            assertThat(shell.hidden("view-pair")).isFalse();
        }
    }

    @Test
    @DisplayName("Возврат с карточки возвращает и поток: иначе действия уходят на flows/null")
    void returningFromTheCardRestoresTheFlowTheOperatorCameFrom() {
        try (BrowserlessShell shell = consoleOfAFlow()) {
            shell.click("tab-incidents");
            shell.clickInRow("incidents-tbody", 0, "Карточка пары");

            shell.click("back-from-pair-button");

            assertThat(shell.hidden("view-flow")).isFalse();
            shell.click("start-flow-button");
            assertThat(shell.requestPaths())
                    .as("экран потока показан, а идентификатора у него нет — запуск, остановка,"
                            + " удаление и сохранение собирают /api/admin/flows/null/…")
                    .noneSatisfy(path -> assertThat(path).contains("/flows/null"))
                    .anySatisfy(path -> assertThat(path).contains("/flows/" + FLOW + "/state"));
        }
    }

    @Test
    @DisplayName("Возврат возвращает и самообновление хода, снятое уходом в карточку")
    void returningFromTheCardRestoresTheProgressRefresh() {
        try (BrowserlessShell shell = consoleOfAFlow()) {
            shell.click("tab-progress");
            shell.clickInRow("pairs-tbody", 0, "Показать");
            shell.clickInRow("state-pairs-tbody", 0, "Карточка");
            assertThat(shell.liveTimers())
                    .as("таймер, переживший уход с экрана, опрашивает поток, на который никто"
                            + " не смотрит (UI-8.3)")
                    .isZero();

            shell.click("back-from-pair-button");

            assertThat(shell.liveTimers()).isEqualTo(1);
        }
    }

    @Test
    @DisplayName("Раскрытый перечень пар переживает самообновление панели хода")
    void theExpandedListingSurvivesTheProgressPanelsOwnRefresh() {
        try (BrowserlessShell shell = consoleOfAFlow()) {
            shell.click("tab-progress");
            shell.clickInRow("pairs-tbody", 0, "Показать");

            shell.tick();

            assertThat(shell.hidden("state-pairs-table"))
                    .as("панель тянется каждые пять секунд, и список, схлопывающийся под"
                            + " курсором, — это ровно тот ряд, который уехал")
                    .isFalse();
            assertThat(shell.rowCount("state-pairs-tbody")).isEqualTo(1);
            assertThat(shell.text("state-pairs-note"))
                    .as("числа тянутся сами, строки — нет, и сказать это обязательно")
                    .contains("Показать");
        }
    }

    @Test
    @DisplayName("Отказ поиска гасит прошлый ответ: иначе он читается как ответ на новый вопрос")
    void aRefusedSearchDoesNotLeaveThePreviousAnswerOnTheScreen() {
        try (BrowserlessShell shell = shell()) {
            shell.type("pair-search-input", "WI-48213");
            shell.click("pair-search-button");
            assertThat(shell.rowCount("pair-search-tbody")).isEqualTo(2);

            shell.type("pair-search-input", "WI-500");
            shell.click("pair-search-button");

            assertThat(shell.hidden("pair-search-error")).isFalse();
            assertThat(shell.rowCount("pair-search-tbody")).isZero();
            assertThat(shell.hidden("pair-search-summary"))
                    .as("«найдено пар: 2» от прошлого идентификатора — ответ на вопрос, который"
                            + " не задавали")
                    .isTrue();
        }
    }

    @Test
    @DisplayName("INSP-2: пустой ввод не спрашивает поверхность и не отвечает «не нашлось»")
    void anEmptyInputAsksNothingAndClaimsNothing() {
        try (BrowserlessShell shell = shell()) {
            shell.type("pair-search-input", "   ");
            shell.click("pair-search-button");

            assertThat(shell.requestPaths())
                    .noneSatisfy(path -> assertThat(path).contains("/api/console/pairs"));
            assertThat(shell.hidden("pair-search-empty"))
                    .as("«ни одной пары по этому идентификатору» — утверждение о развёртывании,"
                            + " а искать было нечего")
                    .isTrue();
            assertThat(shell.text("pair-search-summary")).contains("не введён");
        }
    }

    @Test
    @DisplayName("UI-27.1: карточка перечисляет прежние номера с моментом и причиной, как их отдала поверхность")
    void theCardListsFormerNumbers() {
        String restored = CARD.replace("\"pendingReadings\":[],", "\"pendingReadings\":[],"
                + "\"formerNumbers\":["
                + "{\"side\":\"A\",\"externalId\":\"OWN-1\",\"at\":\"2026-09-01T10:00:00Z\","
                + "\"reason\":\"MASTER_RESTORE\"},"
                + "{\"side\":\"A\",\"externalId\":\"OWN-4\",\"at\":\"2026-09-05T10:00:00Z\","
                + "\"reason\":\"RECORD_RETURNED\"}],");
        try (BrowserlessShell shell = openedCard(restored)) {
            assertThat(shell.hidden("pair-former-numbers")).isFalse();
            assertThat(shell.text("pair-former-numbers"))
                    .contains("OWN-1").contains("2026-09-01T10:00:00Z").contains("MASTER_RESTORE")
                    .contains("OWN-4").contains("2026-09-05T10:00:00Z").contains("RECORD_RETURNED");
        }
    }

    @Test
    @DisplayName("UI-27: пару не восстанавливали — прежних номеров на карточке нет, и места под них тоже")
    void aPairNeverRestoredShowsNoFormerNumbers() {
        try (BrowserlessShell shell = openedCard()) {
            assertThat(shell.hidden("pair-former-numbers")).isTrue();
        }
    }

    @Test
    @DisplayName("UI-27.2: строка поиска говорит, что совпадение — по прежнему номеру")
    void aMatchOnAFormerNumberIsSaidToBeOne() {
        String byFormerNumber = FOUND.replace(
                "\"matchedSides\":[\"B\"],", "\"matchedSides\":[],\"formerlyMatchedSides\":[\"B\"],");
        try (BrowserlessShell shell = withPairPaths(BrowserlessShell.served()
                .answering("GET", "/api/admin/flows", 200, "[" + summary() + "]"), CARD)
                .answeringInstead("GET", "/api/console/pairs?identifier=WI-48213", 200, byFormerNumber)
                .loaded()
                .loggedIn()) {
            shell.type("pair-search-input", "WI-48213");
            shell.click("pair-search-button");

            assertThat(shell.rowText("pair-search-tbody", 0)).contains("B — прежний номер");
            assertThat(shell.rowText("pair-search-tbody", 1)).doesNotContain("прежний номер");
        }
    }

    private static BrowserlessShell openedCard() {
        return openedCard(CARD);
    }

    private static BrowserlessShell openedCard(String card) {
        BrowserlessShell shell = shell(card);
        shell.type("pair-search-input", "WI-48213");
        shell.click("pair-search-button");
        shell.clickInRow("pair-search-tbody", 0, "Карточка");
        return shell;
    }

    private static BrowserlessShell shell() {
        return shell(CARD);
    }

    private static BrowserlessShell shell(String card) {
        return withPairPaths(BrowserlessShell.served()
                .answering("GET", "/api/admin/flows", 200, "[" + summary() + "]"), card)
                .loaded()
                .loggedIn();
    }

    /** Экран потока с разбором — то же, что у {@code ShellLifecycleTest}, плюс пути пары. */
    private static BrowserlessShell consoleOfAFlow() {
        BrowserlessShell shell = withPairPaths(BrowserlessShell.served()
                .answering("GET", "/api/admin/flows", 200, "[" + summary() + "]")
                .answering("GET", "/api/admin/flows/" + FLOW, 200, summary())
                .answering("GET", "/api/admin/flows/" + FLOW + "/configuration", 200, "{}",
                        "X-Flow-Config-Version", "1")
                .answering("GET", "/api/admin/flows/" + FLOW + "/configuration/revisions", 200, "[]")
                .answering("GET", "/api/console/flows/" + FLOW + "/progress", 200, PROGRESS)
                .answering("GET", "/api/console/flows/" + FLOW + "/incidents", 200, INCIDENTS)
                .answering("GET", "/api/console/flows/" + FLOW + "/journal", 200, "[]")
                .answering("GET", "/pairs?state=DEFERRED&limit=50", 200, PAIRS_IN_STATE))
                .loaded()
                .loggedIn();
        shell.clickInRow("flows-tbody", 0, "Открыть");
        return shell;
    }

    private static BrowserlessShell withPairPaths(BrowserlessShell shell) {
        return withPairPaths(shell, CARD);
    }

    private static BrowserlessShell withPairPaths(BrowserlessShell shell, String card) {
        return shell
                .answering("GET", "/api/console/pairs?identifier=WI-48213", 200, FOUND)
                .answering("GET", "/api/console/pairs?identifier=WI-1", 200, NOTHING)
                .answering("GET", "/api/console/pairs?identifier=WI-500", 500,
                        "{\"reason\":\"INTERNAL_ERROR\"}")
                .answering("GET", "/api/console/pairs/" + PAIR, 200, card)
                .answering("GET", "/api/console/pairs/" + PAIR + "/live", 200, LIVE);
    }

    private static String summary() {
        return "{\"flowId\":\"" + FLOW + "\",\"desiredState\":\"STOPPED\",\"configured\":true,"
                + "\"configVersion\":1,\"schedule\":[]}";
    }

    private static final String PROGRESS = "{\"flowId\":\"" + FLOW + "\","
            + "\"pairsByState\":{\"DEFERRED\":3},\"loads\":[],\"watermarks\":[],"
            + "\"linksWaitForEverySelection\":false}";

    private static final String PAIRS_IN_STATE = "[{\"pairId\":\"" + PAIR + "\","
            + "\"selection\":\"task\",\"state\":\"DEFERRED\",\"externalIdA\":\"OWN-7\","
            + "\"externalIdB\":\"WI-48213\",\"stateEnteredAt\":\"2026-09-06T10:00:00Z\","
            + "\"waitingSince\":\"2026-09-06T10:00:00Z\"}]";

    /** Два инцидента: один по паре, один — уровня потока (OPS-3). */
    private static final String INCIDENTS = "[{\"id\":\"22222222-2222-2222-2222-222222222222\","
            + "\"flowId\":\"" + FLOW + "\",\"selection\":\"task\",\"pairId\":\"" + PAIR + "\","
            + "\"side\":\"B\",\"externalIdA\":null,\"externalIdB\":\"WI-48213\",\"urlA\":null,"
            + "\"urlB\":null,\"classifier\":\"CREATE_UNCONFIRMED\","
            + "\"detail\":{\"fields\":{\"side\":\"B\"}},\"occurrences\":3,"
            + "\"firstSeenAt\":\"2026-09-05T12:00:00Z\",\"lastSeenAt\":\"2026-09-05T12:05:00Z\","
            + "\"open\":true,\"closedAt\":null,\"configVersion\":1},"
            + "{\"id\":\"55555555-5555-5555-5555-555555555555\",\"flowId\":\"" + FLOW + "\","
            + "\"selection\":null,\"pairId\":null,\"side\":null,\"externalIdA\":null,"
            + "\"externalIdB\":null,\"urlA\":null,\"urlB\":null,"
            + "\"classifier\":\"PERMISSION_DENIED\",\"detail\":{\"fields\":{\"statusCode\":\"403\"}},"
            + "\"occurrences\":1,\"firstSeenAt\":\"2026-09-05T12:00:00Z\","
            + "\"lastSeenAt\":\"2026-09-05T12:05:00Z\",\"open\":true,\"closedAt\":null,"
            + "\"configVersion\":1}]";
}
