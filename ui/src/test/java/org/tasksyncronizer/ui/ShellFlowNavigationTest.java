package org.tasksyncronizer.ui;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Переходы между потоками и между экранами: что оболочка забывает, открывая
 * следующий поток, и что она предлагает сделать на экране сравнения.
 *
 * <p>Ни один из проверяемых здесь отказов не виден: чужой документ под чужим
 * идентификатором выглядит как свой, а кнопка «Подать снова», ничего не
 * подающая, выглядит как нажатая.
 */
class ShellFlowNavigationTest {

    private static final String A = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
    private static final String B = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb";

    private static final String DOCUMENT_OF_A = """
            {"selections":{"task":{"mappings":{"title":"поток A"}}}}""";

    @Test
    @DisplayName("UI-6.1: неудачное чтение конфигурации следующего потока не оставляет в редакторе документ предыдущего")
    void aFailedReadOfTheNextFlowLeavesNoDocumentOfThePreviousOne() {
        try (BrowserlessShell shell = twoFlows()
                .answering("GET", "/flows/" + A + "/configuration", 200, DOCUMENT_OF_A,
                        "X-Flow-Config-Version", "1")
                // Поток B: чтение конфигурации отказывает — 500 на сбое базы.
                .answering("GET", "/api/admin/flows/" + B, 200, summary(B))
                .answering("GET", "/flows/" + B + "/configuration", 500,
                        "{\"reason\":\"INTERNAL_ERROR\"}")
                .loaded()
                .loggedIn()) {

            shell.clickInRow("flows-tbody", 0, "Открыть");
            assertThat(shell.editorText()).contains("поток A");

            shell.click("back-to-flows-button");
            shell.clickInRow("flows-tbody", 1, "Открыть");

            assertThat(shell.editorText())
                    .as("иначе «Сохранить» отправило бы документ потока A в конфигурацию потока B,"
                            + " и поверхность приняла бы это: она не знает, чей это документ")
                    .isEmpty();
            // Заголовок с UI-22 несёт имя потока, а идентификатор стоит рядом с
            // ним: у этого потока имени нет и документ не прочитался, так что
            // выводить ярлык не из чего, — и именно идентификатор остаётся тем,
            // по чему видно, что открыт B, а не A.
            assertThat(shell.text("flow-id")).isEqualTo(B);
            assertThat(shell.text("flow-title")).doesNotContain(A);
            assertThat(shell.hidden("flow-action-error")).isFalse();
        }
    }

    @Test
    @DisplayName("UI-4.1: пока состояние следующего потока не прочитано, сохранение недоступно и причина названа")
    void theStateBarDescribesNoFlowUntilTheNextOnesStateIsRead() {
        try (BrowserlessShell shell = twoFlows()
                .answering("GET", "/flows/" + A + "/configuration", 200, DOCUMENT_OF_A,
                        "X-Flow-Config-Version", "1")
                // Сводка потока B не читается — учётные данные сменились между
                // двумя запросами; конфигурация при этом читается штатно.
                .answering("GET", "/api/admin/flows/" + B, 401, "")
                .answering("GET", "/flows/" + B + "/configuration", 404,
                        "{\"reason\":\"FLOW_NOT_CONFIGURED\"}")
                .loaded()
                .loggedIn()) {

            shell.clickInRow("flows-tbody", 0, "Открыть");
            assertThat(shell.disabled("save-button"))
                    .as("поток A остановлен — сохранение доступно")
                    .isFalse();

            shell.click("back-to-flows-button");
            shell.clickInRow("flows-tbody", 1, "Открыть");

            assertThat(shell.text("flow-state-label"))
                    .as("сводка потока B не прочиталась; подпись, продолжающая описывать A,"
                            + " утверждала бы про B то, чего никто не проверял")
                    .contains("не прочитано");
            assertThat(shell.disabled("start-flow-button")).isTrue();
            assertThat(shell.disabled("stop-flow-button")).isTrue();
            assertThat(shell.disabled("save-button")).isTrue();
        }
    }

    @Test
    @DisplayName("UI-5.1: нарушения предыдущего потока не переживают открытие потока без конфигурации")
    void violationsOfThePreviousFlowDoNotSurviveOpeningAnUnconfiguredOne() {
        try (BrowserlessShell shell = twoFlows()
                .answering("GET", "/flows/" + A + "/configuration", 200, DOCUMENT_OF_A,
                        "X-Flow-Config-Version", "1")
                .answering("GET", "/api/admin/flows/" + B, 200, summary(B))
                .answering("GET", "/flows/" + B + "/configuration", 404,
                        "{\"reason\":\"FLOW_NOT_CONFIGURED\"}")
                .answering("POST", "/configuration/validate", 422, """
                        {"reason":"DOCUMENT_REJECTED","violations":[
                         {"source":"envelope","path":"/selections/task/mappings/title","message":"не то"}]}""")
                .loaded()
                .loggedIn()) {

            shell.clickInRow("flows-tbody", 0, "Открыть");
            shell.click("validate-button");
            assertThat(shell.hidden("violations-panel")).isFalse();
            assertThat(shell.markers()).contains("startLineNumber");

            shell.click("back-to-flows-button");
            shell.clickInRow("flows-tbody", 1, "Открыть");

            assertThat(shell.hidden("violations-panel")).isTrue();
            assertThat(shell.text("violations-list"))
                    .as("панель, спрятанная руками, сохранила бы внутри нарушения потока A —"
                            + " и следующая проверка показала бы их снова")
                    .isEmpty();
            assertThat(shell.markers())
                    .as("а маркеры остались бы стоять на модели, красными подчёркиваниями по"
                            + " пустому документу")
                    .isEqualTo("[]");
        }
    }

    @Test
    @DisplayName("UI-5.2: отклонённое сохранение показывает все нарушения сразу, документ остаётся в редакторе")
    void aRejectedSaveShowsEveryViolationAndKeepsTheDocument() {
        try (BrowserlessShell shell = oneFlow()
                .answering("PUT", "/configuration", 422, """
                        {"reason":"DOCUMENT_REJECTED","violations":[
                         {"source":"envelope","path":"/sides","message":"нужны обе стороны"},
                         {"source":"scope","path":"/selections/task/mappings/title","message":"не то"}]}""")
                .loaded()
                .loggedIn()) {

            shell.clickInRow("flows-tbody", 0, "Открыть");
            String edited = """
                    {
                      "selections": {
                        "task": {
                          "mappings": {
                            "title": "поток A"
                          }
                        }
                      }
                    }""";
            shell.edit(edited);
            shell.click("save-button");

            assertThat(shell.hidden("violations-panel")).isFalse();
            assertThat(shell.text("violations-list"))
                    .as("все нарушения сразу, а не первое из них")
                    .contains("нужны обе стороны")
                    .contains("не то");
            assertThat(shell.markers())
                    .as("каждое — на своём месте в документе")
                    .contains("startLineNumber");
            assertThat(shell.editorText())
                    .as("документ остаётся в редакторе: правки не потеряны")
                    .isEqualTo(edited);
        }
    }

    @Test
    @DisplayName("UI-6.2: уход с несохранёнными правками задерживается предупреждением")
    void leavingWithUnsavedEditsIsHeldBackByAWarning() {
        try (BrowserlessShell shell = oneFlow().loaded().loggedIn()) {
            shell.clickInRow("flows-tbody", 0, "Открыть");

            assertThat(shell.leavingThePageIsHeldBack())
                    .as("без правок уходу мешать незачем")
                    .isFalse();

            shell.edit("{\n  \"selections\": {}\n}");

            assertThat(shell.leavingThePageIsHeldBack())
                    .as("закрытая вкладка уносит несохранённое (Р10) — единственное, что стоит"
                            + " между правками и их потерей, это предупреждение")
                    .isTrue();

            shell.answerConfirmations(false);
            shell.click("back-to-flows-button");
            assertThat(shell.hidden("view-flow"))
                    .as("уход внутри страницы спрашивает о том же и, получив отказ, остаётся")
                    .isFalse();
            assertThat(shell.editorText()).contains("\"selections\"");
        }
    }

    @Test
    @DisplayName("UI-7.1: история идёт от новой версии к старой, и любую можно открыть в редакторе")
    void theHistoryRunsNewestFirstAndAnyVersionOpensInTheEditor() {
        try (BrowserlessShell shell = oneFlow()
                .answering("GET", "/configuration/revisions", 200,
                        "[{\"version\":3,\"createdAt\":\"2026-09-03T10:00:00Z\"},"
                                + "{\"version\":2,\"createdAt\":\"2026-09-02T10:00:00Z\"},"
                                + "{\"version\":1,\"createdAt\":\"2026-09-01T10:00:00Z\"}]")
                .answering("GET", "/configuration/revisions/1", 200,
                        "{\"selections\":{\"самая\":\"старая\"}}", "X-Flow-Config-Version", "1")
                .loaded()
                .loggedIn()) {

            shell.clickInRow("flows-tbody", 0, "Открыть");
            shell.click("tab-history");

            assertThat(shell.rowCount("revisions-tbody")).isEqualTo(3);
            assertThat(shell.rowText("revisions-tbody", 0)).startsWith("3");
            assertThat(shell.rowText("revisions-tbody", 2))
                    .as("от новой к старой — так их отдаёт поверхность (FAPI-8), и оболочка"
                            + " не переупорядочивает")
                    .startsWith("1");

            shell.clickInRow("revisions-tbody", 2, "Открыть в редакторе");

            assertThat(shell.editorText()).contains("самая");
            assertThat(shell.hidden("tab-panel-document")).isFalse();
            assertThat(shell.text("document-version-label"))
                    .as("открытая версия не сохранена — подать её можно обычным сохранением (UI-7.2)")
                    .contains("версия 1")
                    .contains("не сохранена");
        }
    }

    @Test
    @DisplayName("UI-7.2: сравнение версии с текущим документом не предлагает «Подать снова»")
    void comparingARevisionOffersNoResubmit() {
        try (BrowserlessShell shell = oneFlow()
                .answering("GET", "/configuration/revisions", 200,
                        "[{\"version\":2,\"createdAt\":\"2026-09-01T10:00:00Z\"},"
                                + "{\"version\":1,\"createdAt\":\"2026-08-01T10:00:00Z\"}]")
                .answering("GET", "/configuration/revisions/1", 200,
                        "{\"selections\":{\"task\":{}}}", "X-Flow-Config-Version", "1")
                .loaded()
                .loggedIn()) {

            shell.clickInRow("flows-tbody", 0, "Открыть");
            shell.click("tab-history");
            shell.clickInRow("revisions-tbody", 1, "Сравнить с текущим");

            assertThat(shell.hidden("view-diff")).isFalse();
            assertThat(shell.hidden("diff-resubmit-button"))
                    .as("подавать здесь нечего: кнопка возвращала бы на вкладку документа и"
                            + " читалась бы как «восстановить», которого UI-7.2 не предусматривает")
                    .isTrue();
        }
    }

    @Test
    @DisplayName("UI-6.1: отказ по одновременному сохранению показывает сравнение и предлагает подать снова")
    void aConcurrentSaveShowsTheComparisonAndOffersToResubmit() {
        try (BrowserlessShell shell = oneFlow()
                .answering("PUT", "/configuration", 409, "{\"reason\":\"CONCURRENT_SAVE\"}")
                .loaded()
                .loggedIn()) {

            shell.clickInRow("flows-tbody", 0, "Открыть");
            shell.edit("{\n  \"selections\": {}\n}");
            shell.click("save-button");

            assertThat(shell.hidden("view-diff")).isFalse();
            assertThat(shell.hidden("diff-resubmit-button")).isFalse();
            assertThat(shell.diffTexts())
                    .as("слева правки оператора, справа хранящийся документ")
                    .contains("\"original\":\"{\\n  \\\"selections\\\": {}\\n}\"")
                    .contains("\"modified\":");

            shell.click("diff-resubmit-button");
            assertThat(shell.hidden("view-flow")).isFalse();
            assertThat(shell.editorText())
                    .as("правки не потеряны — «Сохранить» повторяет попытку с ними")
                    .contains("\"selections\"");
        }
    }

    @Test
    @DisplayName("UI-15.3: возврат с поиска на сравнение возвращает и поток — иначе «Назад» ведёт на flows/null")
    void returningFromTheSearchToTheComparisonRestoresTheFlowToo() {
        try (BrowserlessShell shell = oneFlow()
                .answering("GET", "/configuration/revisions", 200,
                        "[{\"version\":1,\"createdAt\":\"2026-08-01T10:00:00Z\"}]")
                .answering("GET", "/configuration/revisions/1", 200,
                        "{\"selections\":{\"task\":{}}}", "X-Flow-Config-Version", "1")
                .answering("GET", "/api/console/pairs?identifier=WI-1", 200, NOTHING_FOUND)
                .answering("PUT", "/state", 200, summary(A))
                .loaded()
                .loggedIn()) {

            shell.clickInRow("flows-tbody", 0, "Открыть");
            shell.click("tab-history");
            shell.clickInRow("revisions-tbody", 0, "Сравнить с текущим");
            assertThat(shell.hidden("view-diff")).isFalse();

            // Поиск доступен из шапки на каждом экране (UI-15), сравнение — не
            // исключение; уход гасит открытый поток.
            shell.type("pair-search-input", "WI-1");
            shell.click("pair-search-button");
            assertThat(shell.hidden("view-search")).isFalse();

            shell.click("back-from-search-button");
            assertThat(shell.hidden("view-diff"))
                    .as("«Назад» возвращает тот экран, откуда пришли, а не соседний")
                    .isFalse();

            assertThat(shell.click("close-diff-button")).isTrue();
            assertThat(shell.hidden("view-flow")).isFalse();
            int before = shell.requestPaths().size();
            assertThat(shell.click("start-flow-button")).isTrue();

            assertThat(shell.requestPaths().subList(before, shell.requestPaths().size()))
                    .as("экран потока показан, а идентификатора у него нет — запуск, остановка,"
                            + " удаление и сохранение собирают /api/admin/flows/null/…, и отказ"
                            + " читается как «поток не найден» про поток, который оператор"
                            + " только что смотрел")
                    .noneSatisfy(path -> assertThat(path).contains("/flows/null"))
                    .anySatisfy(path -> assertThat(path).contains("/flows/" + A + "/state"));
        }
    }

    @Test
    @DisplayName("Р2: каждое сравнение освобождает модели предыдущего, а не накапливает их")
    void everyComparisonDisposesTheModelsOfThePreviousOne() {
        try (BrowserlessShell shell = oneFlow()
                .answering("GET", "/configuration/revisions", 200,
                        "[{\"version\":1,\"createdAt\":\"2026-08-01T10:00:00Z\"}]")
                .answering("GET", "/configuration/revisions/1", 200,
                        "{\"selections\":{\"task\":{}}}", "X-Flow-Config-Version", "1")
                .loaded()
                .loggedIn()) {

            shell.clickInRow("flows-tbody", 0, "Открыть");
            shell.click("tab-history");
            int afterOpening = shell.liveEditorModels();

            for (int comparison = 0; comparison < 5; comparison++) {
                shell.clickInRow("revisions-tbody", 0, "Сравнить с текущим");
                shell.click("close-diff-button");
            }

            assertThat(shell.liveEditorModels())
                    .as("модели Monaco живут до явного dispose(): без освобождения каждое сравнение"
                            + " оставляло бы пару моделей до перезагрузки страницы")
                    .isEqualTo(afterOpening + 2);
        }
    }

    @Test
    @DisplayName("Оболочка за обратным прокси обращается по префиксу, под которым её отдали")
    void behindAReverseProxyEveryAddressCarriesThePrefix() {
        try (BrowserlessShell shell = BrowserlessShell.servedUnder("/tasksync")
                .answering("GET", "/api/admin/flows", 200, "[]")
                .loaded()
                .loggedIn()) {

            assertThat(shell.requests())
                    .as("абсолютный от корня адрес ушёл бы мимо префикса — в 404, и ни одно"
                            + " действие оболочки не сработало бы")
                    .contains("https://ops.example.com/tasksync/api/admin/flows");
        }
    }

    // ------------------------------------------------------------------ сцена

    private static BrowserlessShell oneFlow() {
        return BrowserlessShell.served()
                .answering("GET", "/api/admin/flows", 200, "[" + summary(A) + "]")
                .answering("GET", "/api/admin/flows/" + A, 200, summary(A))
                .answering("GET", "/configuration", 200, DOCUMENT_OF_A, "X-Flow-Config-Version", "1");
    }

    /**
     * Два потока в перечне. Сводка потока B здесь <b>не</b> объявлена: тесты
     * расходятся именно в том, читается она или нет, и объявлять её сценой
     * значило бы прятать половину проверяемого. Порядок объявления ответов не
     * важен — стенд ищет ответ по окончанию пути.
     */
    private static BrowserlessShell twoFlows() {
        return BrowserlessShell.served()
                .answering("GET", "/api/admin/flows", 200, "[" + summary(A) + "," + summary(B) + "]")
                .answering("GET", "/api/admin/flows/" + A, 200, summary(A));
    }

    /** Поиск, ничего не нашедший: эта сцена про возврат, а не про ответ. */
    private static final String NOTHING_FOUND = """
            {"identifier":"WI-1","total":0,"pairs":[],"incidents":[],\
"searchedIn":["PAIRS_OF_EVERY_FLOW"],"limitations":[],"readAt":"2026-09-07T12:00:00Z"}""";

    private static String summary(String flowId) {
        return "{\"flowId\":\"" + flowId + "\",\"desiredState\":\"STOPPED\",\"configured\":true,"
                + "\"configVersion\":1,\"schedule\":[]}";
    }
}
