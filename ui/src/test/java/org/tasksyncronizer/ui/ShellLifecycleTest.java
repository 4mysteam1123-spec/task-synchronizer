package org.tasksyncronizer.ui;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * То, чем оболочка управляет и чего она намеренно не делает: вход, перечень
 * потоков, запуск и остановка, отсутствие опроса по таймеру и отсутствие
 * какого бы то ни было взгляда на ход синхронизации.
 */
class ShellLifecycleTest {

    private static final String STOPPED = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
    private static final String HALF_ACTIVATED = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb";
    private static final String ACTIVE = "cccccccc-cccc-cccc-cccc-cccccccccccc";

    private static final String DOCUMENT = """
            {"selections":{"task":{"mappings":{"title":"a"}}}}""";

    @Test
    @DisplayName("UI-3.1: без учётных данных оболочка показывает собственную форму входа и ничего не запрашивает")
    void withoutCredentialsTheShellShowsItsOwnLoginFormAndAsksTheSurfaceNothing() {
        try (BrowserlessShell shell = BrowserlessShell.served().loaded()) {
            assertThat(shell.hidden("view-login")).isFalse();
            assertThat(shell.hidden("view-health")).isTrue();
            assertThat(shell.hidden("view-flow")).isTrue();
            assertThat(shell.hidden("topbar"))
                    .as("до входа не показано ничего, кроме самой формы")
                    .isTrue();
            assertThat(shell.requestPaths())
                    .as("ни одного запроса до ввода учётных данных: запрос, ответивший 401, — это"
                            + " то, на что браузер и предложил бы свой диалог (FAPI-11.3)")
                    .isEmpty();
        }
    }

    @Test
    @DisplayName("UI-3.2: отвергнутые учётные данные оставляют оболочку на форме входа, не показав ни одного факта о потоке")
    void refusedCredentialsLeaveTheShellOnTheLoginFormShowingNoFlow() {
        try (BrowserlessShell shell = BrowserlessShell.served()
                .answering("GET", "/api/admin/flows", 401, "")
                .loaded()
                .loggedIn()) {

            assertThat(shell.hidden("login-error")).isFalse();
            assertThat(shell.text("login-error")).contains("Неверные имя пользователя или пароль");
            assertThat(shell.hidden("view-login")).as("оболочка осталась на форме входа").isFalse();
            assertThat(shell.hidden("view-health")).isTrue();
            assertThat(shell.rowCount("flows-tbody"))
                    .as("ни одного факта о потоке не показано")
                    .isZero();
        }
    }

    @Test
    @DisplayName("UI-2.1: перечень показывает по каждому потоку состояние, конфигурацию, версию и расписание")
    void theListShowsEachFlowsStateConfigurationVersionAndSchedule() {
        try (BrowserlessShell shell = threeFlows().loaded().loggedIn()) {
            assertThat(shell.rowCount("flows-tbody")).isEqualTo(3);
            assertThat(shell.rowText("flows-tbody", 0))
                    .contains(STOPPED)
                    .contains("остановлен")
                    .contains("да")
                    .contains("7");
            assertThat(shell.rowText("flows-tbody", 2))
                    .as("задания, стоящие в расписании, названы, а не сведены к «активен»")
                    .contains("активен")
                    .contains("первичная загрузка");
        }
    }

    @Test
    @DisplayName("UI-2.2: активный поток с пустым расписанием показан как расхождение, а не как обычный активный")
    void anActiveFlowWithAnEmptyScheduleIsShownAsADivergence() {
        try (BrowserlessShell shell = threeFlows().loaded().loggedIn()) {
            assertThat(shell.rowText("flows-tbody", 1))
                    .as("недоактивированный поток — единственный наблюдаемый признак того, что"
                            + " активация прошла не до конца (FAPI-5)")
                    .contains("расхождение");
            assertThat(shell.rowText("flows-tbody", 2))
                    .as("а поток, у которого расписание есть, расхождением не помечается")
                    .doesNotContain("расхождение");

            shell.clickInRow("flows-tbody", 1, "Открыть");
            assertThat(shell.hidden("flow-divergence")).isFalse();
        }
    }

    @Test
    @DisplayName("UI-2.4: ход синхронизации и разбор — в той же оболочке и из той же поверхности")
    void theShellShowsSyncProgressAndIncidentsFromTheSameSurface() {
        try (BrowserlessShell shell = openedStoppedFlowWithConsole()) {
            shell.click("tab-progress");
            shell.click("tab-incidents");

            assertThat(shell.requestPaths())
                    .as("прежний запрет снят: его довод — «второй, частичный взгляд разошёлся бы"
                            + " с operator-console» — перестал применяться потому, что взгляд стал"
                            + " один (UI-2, OPS-1)")
                    .anySatisfy(path -> assertThat(path).contains("/api/console/flows"))
                    .anySatisfy(path -> assertThat(path).contains("/incidents"));
            assertThat(shell.hidden("tab-panel-incidents")).isFalse();
            assertThat(shell.rowCount("pairs-tbody"))
                    .as("раскладка пар по состояниям D12 — то, что оператор спрашивает первым,"
                            + " запустив поток")
                    .isEqualTo(2);
        }
    }

    @Test
    @DisplayName("UI-4.1: у активного потока сохранение недоступно, причина названа, остановка предложена здесь же")
    void savingAnActiveFlowIsUnavailableWithTheReasonNamedAndStopOfferedAlongside() {
        try (BrowserlessShell shell = openedActiveFlow()) {
            assertThat(shell.disabled("save-button")).isTrue();
            assertThat(shell.hidden("save-disabled-reason")).isFalse();
            assertThat(shell.text("save-disabled-reason"))
                    .as("названа именно причина, а не «недоступно»")
                    .contains("поток активен");
            assertThat(shell.disabled("stop-flow-button"))
                    .as("остановка предложена отдельным действием здесь же (D127)")
                    .isFalse();
        }
    }

    @Test
    @DisplayName("UI-4.2: составного действия «остановить, сохранить, запустить» оболочка не предлагает")
    void theShellOffersNoCompoundStopSaveStartAction() {
        try (BrowserlessShell shell = openedActiveFlow()) {
            int before = shell.requestPaths().size();

            assertThat(shell.click("save-button"))
                    .as("сохранение активного потока оператору просто недоступно")
                    .isFalse();
            shell.click("validate-button");
            shell.click("reload-document-button");

            assertThat(shell.requestPaths().subList(before, shell.requestPaths().size()))
                    .as("ни одно доступное действие вкладки документа не меняет состояние потока:"
                            + " составное действие, прервавшись на середине, оставило бы поток"
                            + " остановленным — в состоянии, в которое привела оболочка, а не"
                            + " оператор, и без следа о том, почему")
                    .isNotEmpty()
                    .noneSatisfy(path -> assertThat(path).contains("/state"));
        }
    }

    @Test
    @DisplayName("UI-8.1: запуск показывает новое состояние из ответа на запуск, без дополнительных запросов")
    void startingAFlowShowsTheNewStateFromTheAnswerToTheStart() {
        try (BrowserlessShell shell = openedStoppedFlow()
                .answering("PUT", "/state", 200, scheduledSummary(STOPPED))) {

            int before = shell.requestPaths().size();
            shell.click("start-flow-button");

            assertThat(shell.requestPaths().subList(before, shell.requestPaths().size()))
                    .as("ровно один запрос — само действие")
                    .hasSize(1);
            assertThat(shell.text("flow-state-label")).contains("активен");
            assertThat(shell.disabled("start-flow-button")).isTrue();
            assertThat(shell.disabled("stop-flow-button")).isFalse();
        }
    }

    @Test
    @DisplayName("UI-8.1: сохранение показывает новую версию из ответа на сохранение, без перечитывания потока")
    void savingShowsTheNewVersionFromTheAnswerToTheSave() {
        try (BrowserlessShell shell = openedStoppedFlow()
                .answering("PUT", "/configuration", 200, summary(STOPPED, "STOPPED", 8, true),
                        "X-Flow-Config-Version", "8")) {

            shell.edit("{\n  \"selections\": {}\n}");
            int before = shell.requestPaths().size();
            shell.click("save-button");

            assertThat(shell.requestPaths().subList(before, shell.requestPaths().size()))
                    .as("тело успешного сохранения — то же представление потока, что отдаёт чтение,"
                            + " поэтому перечитывать поток отдельным запросом незачем; а строка"
                            + " здоровья несёт то, чего не несёт ни ответ на сохранение, ни"
                            + " представление потока, — объявленный порог (OPS-20), заметку о"
                            + " котором вывести из текста в редакторе запрещено (UI-20)")
                    .containsExactly(
                            "PUT http://localhost:8080/api/admin/flows/" + STOPPED
                                    + "/configuration",
                            "GET http://localhost:8080/api/console/health");
            assertThat(shell.text("document-version-label")).contains("версия документа: 8");
            assertThat(shell.disabled("save-button"))
                    .as("состояние потока после сохранения известно из того же ответа")
                    .isFalse();
        }
    }

    @Test
    @DisplayName("UI-8: само не обновляется ничто, на что оператор может нажать")
    void nothingRefreshesItselfWhereTheOperatorCanAct() {
        try (BrowserlessShell shell = openedStoppedFlowWithConsole()) {
            shell.click("tab-incidents");
            int settled = shell.requestPaths().size();

            shell.tick();

            assertThat(shell.requestPaths().stream()
                    .skip(settled)
                    .filter(path -> path.contains("/configuration"))
                    .toList())
                    .as("документ сам не перечитывается: страница, меняющаяся под руками во время"
                            + " правки на тысячи строк, — цена без выгоды")
                    .isEmpty();
            assertThat(shell.rowCount("incidents-tbody"))
                    .as("и список с действиями не перерисовывается: страница, перестроившаяся под"
                            + " курсором, приводит к действию по строке, которая только что уехала")
                    .isEqualTo(1);
        }
    }

    /**
     * UI-8.3: граница проходит по действиям, а не по экранам. Панель прогресса
     * нажимать не по чему, а наблюдение за многочасовой загрузкой без обновления
     * превращается в долбёж по кнопке — тот самый сценарий, ради которого экран
     * и заведён (OPS-14).
     */
    @Test
    @DisplayName("UI-8.3: панель прогресса тянется сама, а о новых инцидентах сообщает признак")
    void panelsWithoutActionsRefreshThemselvesAndNewIncidentsAreAnnounced() {
        try (BrowserlessShell shell = openedStoppedFlowWithConsole()) {
            shell.click("tab-progress");
            int settled = shell.requestPaths().size();

            shell.tick();

            assertThat(shell.requestPaths().stream().skip(settled).toList())
                    .as("прогресс перечитан сам")
                    .anySatisfy(path -> assertThat(path).contains("/progress"));
            assertThat(shell.hidden("incidents-new-badge"))
                    .as("инцидент один, показан ноль — значит он новый, и об этом сказано признаком,"
                            + " а не перерисовкой списка")
                    .isFalse();
            assertThat(shell.text("incidents-new-badge")).contains("есть новые: 1");
        }
    }

    /** Таймер, переживший уход с экрана, опрашивает поток, на который никто не смотрит. */
    @Test
    @DisplayName("UI-8.3: обновление останавливается вместе с уходом с экрана потока")
    void theRefreshStopsWhenTheFlowScreenIsLeft() {
        try (BrowserlessShell shell = openedStoppedFlowWithConsole()) {
            assertThat(shell.liveTimers())
                    .as("на экране потока живёт ровно его таймер: дашборд свой снял, уйдя с него")
                    .isEqualTo(1);

            shell.click("back-to-flows-button");
            int settled = shell.requestPaths().size();
            shell.tick();

            assertThat(shell.requestPaths().stream().skip(settled).toList())
                    .as("таймер потока снят вместе с уходом с его экрана; то, что вместо него"
                            + " завёлся таймер стартового экрана, — не он, и поток он не"
                            + " опрашивает")
                    .noneSatisfy(path -> assertThat(path).contains("/progress"))
                    .noneSatisfy(path -> assertThat(path).contains("/incidents"));
            assertThat(shell.liveTimers())
                    .as("ровно один живой таймер — дашборда, на котором оператор теперь стоит")
                    .isEqualTo(1);
        }
    }

    /**
     * OPS-8.2: решение фиксирует намерение, а применяет его такт потока под его
     * локом (D34) — и у остановленного потока тактов нет вовсе. Показать
     * «готово» значило бы, что оператор будет ждать вечно.
     */
    @Test
    @DisplayName("OPS-8.2: решение показано принятым и ждущим применения, а не исполненным")
    void aDecisionIsShownAsAcceptedAndWaitingRatherThanDone() {
        try (BrowserlessShell shell = openedStoppedFlowWithConsole()) {
            shell.click("tab-incidents");

            shell.clickInRow("incidents-tbody", 0, "Причина устранена");

            assertThat(shell.hidden("incidents-decision-note")).isFalse();
            assertThat(shell.text("incidents-decision-note"))
                    .contains("accepted")
                    .contains("not be applied until this flow is started");
            assertThat(shell.rowCount("incidents-tbody"))
                    .as("инцидент не исчезает: закрывает его успех повторной обработки, а не"
                            + " вставка решения (OPS-9)")
                    .isEqualTo(1);
        }
    }

    /**
     * OPS-26: повтор, которого поверхность не примет, не предлагается вовсе — по
     * признаку из чтения инцидента, а не по списку классификаторов оболочки.
     */
    @Test
    @DisplayName("OPS-26: у причины, которую повтор не исправляет, кнопки повтора нет")
    void aCauseNoRetryCanFixOffersNoRetry() {
        try (BrowserlessShell shell = openedStoppedFlowWithConsole(UNCONFIRMED_INCIDENTS)) {
            shell.click("tab-incidents");

            assertThat(shell.rowText("incidents-tbody", 0))
                    .as("the surface answers 409 to it (OPS-26.1); a button that is always refused is"
                            + " the button-that-does-nothing")
                    .doesNotContain("Причина устранена");
        }
    }

    /**
     * OPS-2.2: пустая сторона-двойника — не изъян денормализации, а предмет
     * части инцидентов: CREATE_UNCONFIRMED и CREATE_REFUSED — пары, не называющие двойника.
     */
    @Test
    @DisplayName("OPS-2.2: строка без двойника показана как «двойник неизвестен», а не пустым полем")
    void anIncidentWithNoCounterpartSaysSoRatherThanShowingAnEmptyCell() {
        try (BrowserlessShell shell = openedStoppedFlowWithConsole()) {
            shell.click("tab-incidents");

            assertThat(shell.rowText("incidents-tbody", 0)).contains("двойник неизвестен");
        }
    }

    /** OPS-12.2: журнал и принятые сохранения — одной лентой, с указанием источника. */
    @Test
    @DisplayName("OPS-12.2: журнал и история документа на одной ленте, каждая запись названа")
    void theJournalAndTheDocumentHistoryShareOneTimeline() {
        try (BrowserlessShell shell = openedStoppedFlowWithConsole()) {
            shell.click("tab-journal");

            assertThat(shell.rowCount("journal-tbody")).isEqualTo(2);
            String platformStop = shell.rowText("journal-tbody", 0) + shell.rowText("journal-tbody", 1);
            assertThat(platformStop)
                    .as("остановку выполнила платформа, и поле действующего лица это говорит, а не"
                            + " называет учётную запись, которой никто не пользовался (OPS-12.1)")
                    .contains("FLOW_STOPPED_BY_PLATFORM")
                    .contains("(платформа)")
                    .contains("журнал")
                    .contains("история документа");
        }
    }

    @Test
    @DisplayName("UI-10.1: отказ показан русским пояснением, рядом с ним — код причины как есть")
    void aRefusalIsShownInRussianAlongsideTheReasonCodeItself() {
        try (BrowserlessShell shell = openedStoppedFlow()
                .answering("PUT", "/state", 409, "{\"reason\":\"CONCURRENT_STATE_CHANGE\"}")) {

            shell.click("start-flow-button");

            assertThat(shell.hidden("flow-action-error")).isFalse();
            assertThat(shell.text("flow-action-error"))
                    .as("по коду человек ищет причину в спецификации и в журнале, и перевод"
                            + " разорвал бы эту связь — поэтому код стоит рядом, а не вместо")
                    .contains("Состояние потока изменил кто-то другой")
                    .contains("[CONCURRENT_STATE_CHANGE]");
        }
    }

    // ------------------------------------------------------------------ сцена

    private static BrowserlessShell threeFlows() {
        return BrowserlessShell.served()
                .answering("GET", "/api/admin/flows", 200,
                        "[" + summary(STOPPED, "STOPPED", 7, true)
                                + "," + summary(HALF_ACTIVATED, "ACTIVE", 2, false)
                                + "," + scheduledSummary(ACTIVE) + "]")
                .answering("GET", "/api/admin/flows/" + STOPPED, 200, summary(STOPPED, "STOPPED", 7, true))
                .answering("GET", "/api/admin/flows/" + HALF_ACTIVATED, 200,
                        summary(HALF_ACTIVATED, "ACTIVE", 2, false))
                .answering("GET", "/api/admin/flows/" + ACTIVE, 200, scheduledSummary(ACTIVE))
                .answering("GET", "/configuration", 200, DOCUMENT, "X-Flow-Config-Version", "7");
    }

    private static BrowserlessShell openedStoppedFlow() {
        BrowserlessShell shell = threeFlows().loaded().loggedIn();
        shell.clickInRow("flows-tbody", 0, "Открыть");
        return shell;
    }

    /** Тот же поток, с ответами поверхности разбора. */
    private static BrowserlessShell openedStoppedFlowWithConsole() {
        return openedStoppedFlowWithConsole(INCIDENTS);
    }

    private static BrowserlessShell openedStoppedFlowWithConsole(String incidents) {
        BrowserlessShell shell = threeFlows()
                .answering("GET", "/api/console/flows/" + STOPPED + "/progress", 200, PROGRESS)
                .answering("GET", "/api/console/flows/" + STOPPED + "/incidents", 200, incidents)
                .answering("GET", "/api/console/flows/" + STOPPED + "/journal", 200, JOURNAL)
                // Полный адрес, а не хвост «/revisions»: совпадение по хвосту
                // одинаково отвечает и на адрес поверхности, и на любой другой,
                // им заканчивающийся, — ровно так неверный адрес ленты журнала
                // прошёл проверку и отказывал 404 в работающем развёртывании.
                .answering("GET", "/api/admin/flows/" + STOPPED + "/configuration/revisions",
                        200, REVISIONS)
                .answering("POST", "/decisions", 202,
                        "{\"id\":\"11111111-1111-1111-1111-111111111111\",\"flowIsRunning\":false,"
                                + "\"status\":\"accepted, and it will not be applied until this flow"
                                + " is started\"}")
                .loaded()
                .loggedIn();
        shell.clickInRow("flows-tbody", 0, "Открыть");
        return shell;
    }

    private static BrowserlessShell openedActiveFlow() {
        BrowserlessShell shell = threeFlows().loaded().loggedIn();
        shell.clickInRow("flows-tbody", 2, "Открыть");
        return shell;
    }

    private static final String PROGRESS = "{\"flowId\":\"" + STOPPED + "\","
            + "\"pairsByState\":{\"SYNCED\":41,\"ERROR\":1},"
            + "\"loads\":[{\"selection\":\"task\",\"side\":\"B\",\"scope\":\"default\","
            + "\"drained\":false,\"recordsRead\":120,\"recordsWritten\":42}],"
            + "\"watermarks\":[],\"linksWaitForEverySelection\":true}";

    /** Один инцидент, у которого двойника нет, — самая частая форма (OPS-2.2). */
    private static final String INCIDENTS = "[{\"id\":\"22222222-2222-2222-2222-222222222222\","
            + "\"flowId\":\"" + STOPPED + "\",\"selection\":\"task\","
            + "\"pairId\":\"33333333-3333-3333-3333-333333333333\",\"side\":\"B\","
            + "\"externalIdA\":null,\"externalIdB\":\"EXT-1\",\"urlA\":null,\"urlB\":null,"
            + "\"classifier\":\"CREATE_REFUSED\",\"retryable\":true,"
            + "\"detail\":{\"fields\":{\"side\":\"A\",\"errorType\":\"CreateRefusedException\"}},"
            + "\"occurrences\":3,"
            + "\"firstSeenAt\":\"2026-09-05T12:00:00Z\",\"lastSeenAt\":\"2026-09-05T12:05:00Z\","
            + "\"open\":true,\"closedAt\":null,\"configVersion\":7}]";

    /** The same row, as an unconfirmed creation — a cause no retry can fix (OPS-26). */
    private static final String UNCONFIRMED_INCIDENTS = INCIDENTS
            .replace("\"classifier\":\"CREATE_REFUSED\",\"retryable\":true",
                    "\"classifier\":\"CREATE_UNCONFIRMED\",\"retryable\":false");

    private static final String JOURNAL = "[{\"id\":\"44444444-4444-4444-4444-444444444444\","
            + "\"flowId\":\"" + STOPPED + "\",\"at\":\"2026-09-05T12:06:00Z\","
            + "\"action\":\"FLOW_STOPPED_BY_PLATFORM\",\"actor\":null,"
            + "\"reason\":\"one cause on too many records\"}]";

    private static final String REVISIONS =
            "[{\"version\":7,\"createdAt\":\"2026-09-05T11:00:00Z\"}]";

    private static String summary(String flowId, String state, int version, boolean configured) {
        return "{\"flowId\":\"" + flowId + "\",\"desiredState\":\"" + state + "\",\"configured\":"
                + configured + ",\"configVersion\":" + version + ",\"schedule\":[]}";
    }

    private static String scheduledSummary(String flowId) {
        return "{\"flowId\":\"" + flowId + "\",\"desiredState\":\"ACTIVE\",\"configured\":true,"
                + "\"configVersion\":3,\"schedule\":[{\"kind\":\"INITIAL_LOAD_BATCH\","
                + "\"nextExecution\":\"2026-09-04T10:00:00Z\"}]}";
    }
}
