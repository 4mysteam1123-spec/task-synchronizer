package org.tasksyncronizer.ui;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Вкладка покрытия маппинга (UI-23, UI-24).
 *
 * <p>Собственное правило оболочки здесь одно — <b>асимметрия двух
 * утверждений</b>: найденное показывается с первой страницы, «непокрытого нет»
 * не показывается, пока перечисление не доведено до конца. Счётчик «перечислено
 * N» — её форма, а не второе правило.
 *
 * <p>Дефект здесь того же класса, что нашлись у трёх предыдущих собственных
 * механик: пустой перечень на незавершённом перечислении, прочитанный как «всё
 * покрыто», — это ложь, которой не видно ни в одном журнале, и стоит она дороже
 * всего именно потому, что выглядит как хорошая новость.
 */
class ShellCoverageTest {

    private static final String FLOW = "11111111-1111-1111-1111-111111111111";

    private static final String STORED_DOCUMENT = """
            {"sides":{"A":{"connector":"sferaTasks","own":true},"B":{"connector":"msTfs"}},\
"selections":{"milestone":{"mappings":{\
"A":{"canonFields":{"title":{"kind":"scalar"}},"read":{},"write":{"title":"name"}},\
"B":{"canonFields":{"title":{"kind":"scalar"}},\
"read":{"title":[{"when":"a = 'b'","nativeField":"EpicName"},{"nativeField":"System.Title"}]},\
"write":{}}}}}}""";

    private static final String CAVEATS = """
            [{"code":"COVERS_ONLY_THE_DECLARED_SCOPE","text":"Перечислено только то, что попало в объявленный скоуп."},
             {"code":"COVERAGE_IS_NOT_CORRECTNESS","text":"Покрытие не есть корректность."},
             {"code":"SPEAKS_OF_THE_DATA_AT_THE_TIME_OF_THE_PASS","text":"Отчёт утверждает о данных на момент перечисления."},
             {"code":"SAYS_NOTHING_ABOUT_WHETHER_THE_PATCH_IS_ACCEPTED","text":"Покрытие ничего не обещает о том, примет ли приёмная система патч."}]""";

    private static String report(boolean complete, String uncovered) {
        return """
                {"selection":"milestone","side":"B","configVersion":1,
                 "enumeratedAt":"2026-09-15T12:00:00Z","completedAt":%s,
                 "enumerationComplete":%s,"noUncoveredValuesFound":%s,
                 "recordsEnumerated":600,"recordsSkipped":40,
                 "uncoveredValues":%s,"absences":[],"documentSites":[],
                 "fieldsSubstitutingADefault":[],"caveats":%s}"""
                .formatted(complete ? "\"2026-09-15T12:05:00Z\"" : "null",
                        complete, complete && "[]".equals(uncovered), uncovered, CAVEATS);
    }

    private static final String ONE_UNCOVERED = """
            [{"form":"ENUM_VALUE","side":"B","canonField":"status","reversed":false,"detail":"",
              "nativeValue":"frozen","pointer":"/selections/milestone/mappings/B/read/title/1",
              "records":312,"exampleExternalId":"EXT-7"}]""";

    @Test
    @DisplayName("UI-24.1: перечисление идёт и ничего пока не найдено — это не «непокрытого нет»")
    void anUnfinishedEnumerationNeverSaysThereIsNothingUncovered() {
        try (BrowserlessShell shell = openedFlowWithCoverage(report(false, "[]"))) {
            shell.click("tab-coverage");
            shell.type("coverage-selection", "milestone");
            shell.type("coverage-side", "B");
            shell.click("coverage-refresh-button");

            assertThat(shell.text("coverage-status"))
                    .as("сколько перечислено — есть; сколько всего — нет и быть не может:"
                            + " контракт коннектора общего числа не несёт (COV-4)")
                    .contains("600")
                    .contains("НЕ завершено")
                    .doesNotContainPattern("из \\d");
            assertThat(shell.text("coverage-nothing-found"))
                    .as("молчание о полноте читается как полнота — тот же довод, по которому"
                            + " фильтр инцидентов обязан называть охват (UI-18)")
                    .contains("Пока ничего не найдено")
                    .doesNotContain("Непокрытых значений не найдено");
        }
    }

    @Test
    @DisplayName("UI-24.2: доведённое до конца перечисление вправе сказать, что непокрытого нет")
    void aFinishedEnumerationMaySayThereIsNothingUncovered() {
        try (BrowserlessShell shell = openedFlowWithCoverage(report(true, "[]"))) {
            shell.click("tab-coverage");
            shell.type("coverage-selection", "milestone");
            shell.type("coverage-side", "B");
            shell.click("coverage-refresh-button");

            assertThat(shell.text("coverage-nothing-found"))
                    .contains("Непокрытых значений не найдено");
            assertThat(shell.text("coverage-status"))
                    .as("и называет, сколько перечислено и сколько отсеяли правила пропуска")
                    .contains("600")
                    .contains("40");
        }
    }

    @Test
    @DisplayName("UI-24: найденное показано с первой же страницы, вместе с примером записи")
    void foundIsShownFromTheFirstPage() {
        try (BrowserlessShell shell = openedFlowWithCoverage(report(false, ONE_UNCOVERED))) {
            shell.click("tab-coverage");
            shell.type("coverage-selection", "milestone");
            shell.type("coverage-side", "B");
            shell.click("coverage-refresh-button");

            assertThat(shell.rowCount("coverage-uncovered-tbody")).isEqualTo(1);
            assertThat(shell.rowText("coverage-uncovered-tbody", 0))
                    .contains("frozen")
                    .contains("312")
                    .contains("EXT-7");
            assertThat(shell.hidden("coverage-nothing-found"))
                    .as("найдено — значит есть: это утверждение верно с первой страницы")
                    .isTrue();
        }
    }

    @Test
    @DisplayName("UI-17/UI-23: четыре оговорки показаны и приходят с поверхности")
    void theFourCaveatsAreShownAsTheSurfaceWordedThem() {
        try (BrowserlessShell shell = openedFlowWithCoverage(report(true, ONE_UNCOVERED))) {
            shell.click("tab-coverage");
            shell.type("coverage-selection", "milestone");
            shell.type("coverage-side", "B");
            shell.click("coverage-refresh-button");

            assertThat(shell.rowCount("coverage-caveats")).isEqualTo(4);
            assertThat(shell.rowText("coverage-caveats", 0))
                    .as("текст — ядра, а не оболочки: четыре предложения, написанные в браузере,"
                            + " были бы суждением оболочки о платформе (D133, D135)")
                    .contains("объявленный скоуп");
        }
    }

    @Test
    @DisplayName("UI-23.1: идущее перечисление объясняет отключённое сохранение — до нажатия")
    void aRunningEnumerationExplainsTheDisabledSaveButton() {
        try (BrowserlessShell shell = openedFlowEnumerating()) {
            assertThat(shell.disabled("save-button"))
                    .as("документ неподвижен на время прохода по построению (D146)")
                    .isTrue();
            assertThat(shell.text("save-disabled-reason"))
                    .as("причина названа до нажатия, а не после отказа поверхности")
                    .contains("перечисление покрытия")
                    .contains("milestone");

            shell.click("tab-coverage");
            assertThat(shell.hidden("coverage-running")).isFalse();
            assertThat(shell.disabled("coverage-cancel-button"))
                    .as("отмена предъявлена оттуда же, где назван признак (UI-23)")
                    .isFalse();
        }
    }

    @Test
    @DisplayName("UI-23.1: отменённое перечисление возвращает сохранение")
    void cancellingGivesTheDocumentBack() {
        try (BrowserlessShell shell = openedFlowEnumerating()) {
            shell.click("tab-coverage");
            shell.answeringInstead("GET", "/coverage", 200,
                    "{\"running\":[],\"nextPageReadsAtMost\":500}");
            shell.answering("DELETE", "/coverage/milestone/B", 204, "");
            shell.type("coverage-selection", "milestone");
            shell.type("coverage-side", "B");

            shell.click("coverage-cancel-button");

            shell.click("tab-document");
            assertThat(shell.disabled("save-button")).isFalse();
            assertThat(shell.hidden("save-disabled-reason")).isTrue();
        }
    }

    @Test
    @DisplayName("UI-23.2: строка отчёта переводит к месту документа и не ставит в нём пометок")
    void aReportRowNavigatesToTheDocumentWithoutMarkingIt() {
        try (BrowserlessShell shell = openedFlowWithCoverage(report(true, ONE_UNCOVERED))) {
            shell.click("tab-coverage");
            shell.type("coverage-selection", "milestone");
            shell.type("coverage-side", "B");
            shell.click("coverage-refresh-button");

            shell.clickRow("coverage-uncovered-tbody", 0);

            assertThat(shell.revealedLine()).isGreaterThan(0);
            assertThat(shell.markers())
                    .as("непокрытое значение нарушением не является, и пометка от вкладки была бы"
                            + " вторым вердиктом о документе (D133, UI-5)")
                    .isEqualTo("[]");
        }
    }

    @Test
    @DisplayName("COV-8: от непокрытого значения — к пробному прогону по примеру записи")
    void fromAnUncoveredValueToTheDryRunOverTheExampleRecord() {
        try (BrowserlessShell shell = openedFlowWithCoverage(report(true, ONE_UNCOVERED))) {
            shell.click("tab-coverage");
            shell.type("coverage-selection", "milestone");
            shell.type("coverage-side", "B");
            shell.click("coverage-refresh-button");

            shell.clickInRow("coverage-uncovered-tbody", 0, "EXT-7");

            assertThat(shell.hidden("tab-panel-document"))
                    .as("ответ о выборке кончается там, где начинается «покажи такую запись"
                            + " целиком», и отвечает на это прогон (COV-8)")
                    .isFalse();
            assertThat(shell.value("dry-run-record-id")).isEqualTo("EXT-7");
            assertThat(shell.value("dry-run-selection")).isEqualTo("milestone");
        }
    }

    @Test
    @DisplayName("UI-19/UI-8: вкладка покрытия таймеров не заводит — перечисление идёт по действию")
    void theCoverageTabRegistersNoTimer() {
        try (BrowserlessShell shell = openedFlowWithCoverage(report(false, "[]"))) {
            int before = shell.liveTimers();
            shell.click("tab-coverage");
            shell.type("coverage-selection", "milestone");
            shell.type("coverage-side", "B");
            shell.click("coverage-refresh-button");

            assertThat(shell.liveTimers())
                    .as("страница перечисления — обращение к чужой системе, и делается оно только"
                            + " явным действием оператора")
                    .isEqualTo(before);

            shell.tick();
            assertThat(shell.requestPaths().stream()
                    .filter(path -> path.contains("/coverage/milestone/B")))
                    .as("на срабатывание чужого таймера вкладка не перечитывает ничего")
                    .hasSize(1);
        }
    }

    @Test
    @DisplayName("COV-14: результата нет — это не «непокрытого нет»")
    void noResultIsNotAnAllClear() {
        try (BrowserlessShell shell = openedFlow()
                .answering("GET", "/coverage/milestone/B", 404,
                        "{\"reason\":\"NO_COVERAGE_RESULT\",\"message\":\"nothing has run\"}")) {

            shell.click("tab-coverage");
            shell.type("coverage-selection", "milestone");
            shell.type("coverage-side", "B");
            shell.click("coverage-refresh-button");

            assertThat(shell.text("coverage-status"))
                    .contains("перечисление по этой выборке и стороне ещё не выполнялось");
            assertThat(shell.hidden("coverage-nothing-found"))
                    .as("«не выполнялось» и «непокрытого нет» — разные ответы")
                    .isTrue();
        }
    }

    @Test
    @DisplayName("UI-23: кнопки перечисления следуют за единицей, названной в форме")
    void theEnumerationButtonsFollowTheUnitNamedInTheForm() {
        try (BrowserlessShell shell = openedFlowEnumerating()) {
            shell.click("tab-coverage");
            shell.type("coverage-selection", "milestone");
            shell.type("coverage-side", "B");
            assertThat(shell.disabled("coverage-page-button")).isFalse();

            shell.type("coverage-selection", "product");

            assertThat(shell.disabled("coverage-page-button"))
                    .as("идёт перечисление по milestone/B, а кнопка действует на product/B:"
                            + " включённая, она уходит на чужую единицу и получает 404 — при"
                            + " баннере «идёт перечисление» прямо над ней")
                    .isTrue();
            assertThat(shell.disabled("coverage-cancel-button"))
                    .as("отмена — тот же случай: предложенный выход, который молча ничего не"
                            + " делает")
                    .isTrue();
            assertThat(shell.hidden("coverage-running"))
                    .as("а признак остаётся: перечисление по потоку действительно идёт")
                    .isFalse();
        }
    }

    @Test
    @DisplayName("UI-23.1: отказ D146 назван словами и выходом, а не «Запрос отклонён»")
    void theRefusalByARunningEnumerationNamesTheWayOut() {
        try (BrowserlessShell shell = openedFlow()
                .answeringInstead("GET", "/coverage", 200,
                        "{\"running\":[],\"nextPageReadsAtMost\":500}")
                .answering("PUT", "/configuration", 409,
                        "{\"reason\":\"COVERAGE_ENUMERATION_IN_PROGRESS\","
                                + "\"message\":\"Enumerating: milestone/B since ...\"}")) {

            shell.click("save-button");

            assertThat(shell.text("flow-action-error"))
                    .as("отказ с выходом, показанный как «Запрос отклонён», и есть тот тупик,"
                            + " ради выхода из которого поверхность пишет своё тело (D146)")
                    .doesNotContain("Запрос отклонён")
                    .contains("перечисление покрытия")
                    .contains("Покрытие");
            assertThat(shell.requestPaths().stream()
                    .filter(path -> path.endsWith("/coverage")))
                    .as("предпроверка устарела — значит, перечисление началось не здесь, и то,"
                            + " что оболочка о нём знает, перечитывается")
                    .hasSizeGreaterThan(1);
        }
    }

    @Test
    @DisplayName("UI-23.2: указатели отчёта не раскладываются по чужому тексту документа")
    void reportPointersAreNotLaidOverAnotherDocument() {
        try (BrowserlessShell shell = openedFlowWithCoverage(
                report(true, ONE_UNCOVERED).replace("\"configVersion\":1", "\"configVersion\":4"))) {

            shell.click("tab-coverage");
            shell.type("coverage-selection", "milestone");
            shell.type("coverage-side", "B");
            shell.click("coverage-refresh-button");
            shell.clickRow("coverage-uncovered-tbody", 0);

            assertThat(shell.revealedLine())
                    .as("отчёт посчитан против версии 4, а в редакторе версия 1: указатель"
                            + " уводит на столько строк мимо, сколько правок между ними")
                    .isEqualTo(-1);
            assertThat(shell.hidden("coverage-navigation-note"))
                    .as("молчание читалось бы как «переход сломан», и человек пошёл бы искать"
                            + " дефект в оболочке")
                    .isFalse();
            assertThat(shell.text("coverage-navigation-note"))
                    .contains("версии 4")
                    .contains("версия 1");
        }
    }

    @Test
    @DisplayName("UI-23: отчёта нет — и заметка от прежней выборки с экрана уходит")
    void theDefaultsNoteDoesNotOutliveTheReportItBelongsTo() {
        try (BrowserlessShell shell = openedFlowWithCoverage(
                report(true, "[]").replace("\"fieldsSubstitutingADefault\":[]",
                        "\"fieldsSubstitutingADefault\":[\"status\"]"))) {

            shell.click("tab-coverage");
            shell.type("coverage-selection", "milestone");
            shell.type("coverage-side", "B");
            shell.click("coverage-refresh-button");
            assertThat(shell.hidden("coverage-defaults")).isFalse();

            shell.answering("GET", "/coverage/product/B", 404,
                    "{\"reason\":\"NO_COVERAGE_RESULT\",\"message\":\"nothing has run\"}");
            shell.type("coverage-selection", "product");
            shell.click("coverage-refresh-button");

            assertThat(shell.hidden("coverage-defaults"))
                    .as("оставшаяся от другой выборки, заметка читается как утверждение про ту,"
                            + " о которой отчёта нет")
                    .isTrue();
            assertThat(shell.text("coverage-status"))
                    .contains("ещё не выполнялось");
        }
    }

    // ------------------------------------------------------------------ сцена

    private static BrowserlessShell openedFlowWithCoverage(String report) {
        return openedFlow().answering("GET", "/coverage/milestone/B", 200, report);
    }

    private static BrowserlessShell openedFlowEnumerating() {
        BrowserlessShell shell = BrowserlessShell.served()
                .answering("GET", "/api/admin/flows", 200, flowsList())
                .answering("GET", "/api/admin/flows/" + FLOW, 200, flowSummary())
                .answering("GET", "/coverage", 200,
                        "{\"running\":[{\"selection\":\"milestone\",\"side\":\"B\","
                                + "\"startedAt\":\"2026-09-15T12:00:00Z\"}],"
                                + "\"nextPageReadsAtMost\":500}")
                .answering("GET", "/coverage/milestone/B", 200, report(false, "[]"))
                .answering("GET", "/configuration-schema", 200,
                        "{\"schema\":{\"type\":\"object\"},\"nativeFieldLocations\":[]}")
                .answering("GET", "/configuration", 200, STORED_DOCUMENT,
                        "X-Flow-Config-Version", "1")
                .answering("GET", "/field-catalogs/msTfs", 404, "{}")
                .answering("GET", "/field-catalogs/sferaTasks", 404, "{}")
                .loaded()
                .loggedIn();
        shell.clickInRow("flows-tbody", 0, "Открыть");
        assertThat(shell.unmatchedRoutes()).as("сцена описана не полностью").isEqualTo("[]");
        return shell;
    }

    private static BrowserlessShell openedFlow() {
        BrowserlessShell shell = BrowserlessShell.served()
                .answering("GET", "/api/admin/flows", 200, flowsList())
                .answering("GET", "/api/admin/flows/" + FLOW, 200, flowSummary())
                .answering("GET", "/configuration-schema", 200,
                        "{\"schema\":{\"type\":\"object\"},\"nativeFieldLocations\":[]}")
                .answering("GET", "/configuration", 200, STORED_DOCUMENT,
                        "X-Flow-Config-Version", "1")
                .answering("GET", "/field-catalogs/msTfs", 404, "{}")
                .answering("GET", "/field-catalogs/sferaTasks", 404, "{}")
                .loaded()
                .loggedIn();
        shell.clickInRow("flows-tbody", 0, "Открыть");
        assertThat(shell.unmatchedRoutes()).as("сцена описана не полностью").isEqualTo("[]");
        return shell;
    }

    private static String flowsList() {
        return "[" + flowSummary() + "]";
    }

    private static String flowSummary() {
        return "{\"flowId\":\"" + FLOW + "\",\"desiredState\":\"STOPPED\",\"configured\":true,"
                + "\"configVersion\":1,\"schedule\":[]}";
    }
}
