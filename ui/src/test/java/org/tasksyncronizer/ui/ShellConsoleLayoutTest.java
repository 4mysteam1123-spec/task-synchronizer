package org.tasksyncronizer.ui;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Раскладка операторских экранов после пересмотра консоли: поиск в шапке
 * (UI-15), карточка в две колонки (UI-17), фильтр инцидентов (UI-18), заметка о
 * пороге (UI-20) и палитра сигналов (UI-21).
 *
 * <p>Каждое из этих правил — собственное правило оболочки, и потому обязано
 * иметь тест: правило, добавленное без него, возвращает оболочку туда, где её
 * застало ревью PR #43, — два дефекта, оба невидимые и оба молчаливые.
 */
class ShellConsoleLayoutTest {

    private static final String FLOW = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
    private static final String PAIR = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb";

    // ------------------------------------------------ UI-15: поиск в шапке

    @Test
    @DisplayName("UI-15.5: поиск доступен с вкладки документа, не требуя перехода куда-либо")
    void searchIsAvailableFromTheDocumentTab() {
        try (BrowserlessShell shell = deployment().loaded().loggedIn()) {
            shell.clickInRow("health-tbody", 0, "Открыть");
            assertThat(shell.hidden("view-flow")).isFalse();

            shell.type("pair-search-input", "WI-48213");
            shell.click("pair-search-button");

            assertThat(shell.hidden("view-search"))
                    .as("оператор приходит с идентификатором записи откуда угодно")
                    .isFalse();
            assertThat(shell.rowCount("pair-search-tbody")).isEqualTo(1);
        }
    }

    @Test
    @DisplayName("UI-15.5: поиск доступен и с карточки пары — оттуда, где чаще всего берут второй идентификатор")
    void searchIsAvailableFromThePairCard() {
        try (BrowserlessShell shell = openedCard()) {
            shell.type("pair-search-input", "WI-48213");
            shell.click("pair-search-button");

            assertThat(shell.hidden("view-search")).isFalse();
            assertThat(shell.hidden("view-pair")).isTrue();
        }
    }

    @Test
    @DisplayName("UI-15.3: «Назад» с поиска возвращает тот экран, с которого искали, целиком")
    void backFromSearchReturnsTheScreenItWasStartedFrom() {
        try (BrowserlessShell shell = deployment().loaded().loggedIn()) {
            shell.clickInRow("health-tbody", 0, "Открыть");
            shell.type("pair-search-input", "WI-48213");
            shell.click("pair-search-button");

            shell.click("back-from-search-button");

            assertThat(shell.hidden("view-flow"))
                    .as("экран потока без открытого потока — экран, на котором не работает ни"
                            + " запуск, ни остановка, ни сохранение, и отказ его молчалив")
                    .isFalse();
            assertThat(shell.text("flow-title")).contains("Продукты");
            assertThat(shell.click("start-flow-button"))
                    .as("действия над потоком работают: идентификатор вернулся вместе с экраном")
                    .isTrue();
        }
    }

    // ------------------------------------------------ UI-17: карточка пары

    @Test
    @DisplayName("UI-17.1: жалоба и значение поля в снапшоте читаются вместе, а не прокруткой от одного к другому")
    void theComplaintAndTheSnapshotAreReadTogether() {
        try (BrowserlessShell shell = openedCard()) {
            assertThat(shell.rowCount("pair-incidents-tbody")).isEqualTo(1);
            assertThat(shell.rowText("pair-incidents-tbody", 0)).contains("FIELD_MISSING");
            assertThat(shell.rowText("pair-snapshot-tbody", 0)).contains("title");
            assertThat(BrowserlessShell.declaredInside("pair-column-left", "pair-incidents-tbody"))
                    .as("инциденты — слева (чем пара является), снапшот — справа (что платформа"
                            + " о ней помнит); в одной колонке они читаются прокруткой")
                    .isTrue();
            assertThat(BrowserlessShell.declaredInside("pair-column-right", "pair-snapshot-tbody"))
                    .isTrue();
        }
    }

    @Test
    @DisplayName("UI-17.2: состояние пары и обе отметки времени стоят в липкой шапке")
    void theStateAndBothMomentsLiveInTheStickyHeader() {
        try (BrowserlessShell shell = openedCard()) {
            assertThat(BrowserlessShell.declaredInside("pair-sticky", "pair-state"))
                    .as("прокрутка до нижних разделов не должна уносить состояние пары")
                    .isTrue();
            assertThat(BrowserlessShell.declaredInside("pair-sticky", "pair-stored-at")).isTrue();
            assertThat(shell.text("pair-stored-at"))
                    .as("INSP-10: половины набираются в разные моменты, и общая отметка соврала"
                            + " бы про обе")
                    .contains("хранимое прочитано");
            assertThat(BrowserlessShell.declaredInside("pair-sticky", "pair-live-at"))
                    .as("живая отметка — при живом чтении, а не в шапке: в шапке она читалась бы"
                            + " как общая")
                    .isFalse();
        }
    }

    @Test
    @DisplayName("UI-17.3: каждая таблица оболочки прокручивается своей обёрткой, без перечня исключений")
    void everyTableScrollsInsideItsOwnWrapper() {
        List<String> unwrapped = tablesOutsideAScrollWrapper();

        assertThat(unwrapped)
                .as("широкое содержимое прокручивается ВНУТРИ своего места, а не страницей, и"
                        + " делает это ОБЁРТКА: `overflow` на боксе таблицы браузер не исполняет"
                        + " вовсе — таблица вырастает и уводит страницу вбок, а `display: block`"
                        + " на ней заворачивает группы строк в анонимную таблицу шириной по"
                        + " содержимому, и строки ложатся ýже карточки")
                .as("проверка стоит здесь потому, что таблицу приносит КАЖДОЕ изменение"
                        + " поверхности, а таблица стилей перечня исключений не держит: без"
                        + " этого теста необёрнутая таблица приезжает молча — сборка зелена, и"
                        + " узнают о ней по уехавшей вбок странице")
                .isEmpty();
    }

    /**
     * Таблицы разметки, не накрытые {@code .table-scroll}, — по их идентификатору.
     *
     * <p>Читается по {@code index.html}, а не по DOM стенда: модель стенда
     * плоская, вложенности между элементами в ней нет, — а «таблица лежит в
     * обёртке» есть утверждение именно о вложенности.
     */
    private static List<String> tablesOutsideAScrollWrapper() {
        String markup = BrowserlessShell.shellSource("index.html");
        List<int[]> wrappers = scrollWrappersOf(markup);
        List<String> outside = new ArrayList<>();
        Matcher tables = Pattern.compile("<table\\b([^>]*)>").matcher(markup);
        while (tables.find()) {
            int at = tables.start();
            boolean covered = wrappers.stream().anyMatch(span -> at > span[0] && at < span[1]);
            if (!covered) {
                Matcher id = Pattern.compile("id=\"([^\"]+)\"").matcher(tables.group(1));
                outside.add(id.find() ? id.group(1) : "таблица без идентификатора в позиции " + at);
            }
        }
        return outside;
    }

    /** Границы каждой обёртки прокрутки: от её тега до парного ему закрывающего. */
    private static List<int[]> scrollWrappersOf(String markup) {
        List<int[]> spans = new ArrayList<>();
        Matcher wrappers = Pattern.compile("<div class=\"table-scroll\">").matcher(markup);
        while (wrappers.find()) {
            spans.add(new int[] {wrappers.start(), closingDivOf(markup, wrappers.start())});
        }
        return spans;
    }

    private static int closingDivOf(String markup, int openingTag) {
        Matcher divs = Pattern.compile("<(/?)div\\b").matcher(markup);
        int depth = 0;
        int cursor = openingTag;
        while (divs.find(cursor)) {
            if (divs.group(1).isEmpty()) {
                depth++;
            } else if (--depth == 0) {
                return divs.start();
            }
            cursor = divs.end();
        }
        return markup.length();
    }

    @Test
    @DisplayName("INSP-13: над парой нет ни одного действия, и второго адреса у карточки нет")
    void thereIsNoActionOverThePairAndNoSecondAddress() {
        try (BrowserlessShell shell = openedCard()) {
            assertThat(shell.text("pair-address"))
                    .as("адрес вида «поток плюс запись» был бы вторым местом, где решается, что"
                            + " считать состоянием пары (UI-15)")
                    .contains(PAIR)
                    .contains("Второго адреса");
            assertThat(BrowserlessShell.markupOf("view-pair"))
                    .as("пара постоянна (F13), а решение оператора уже имеет единственный путь —"
                            + " вставку resolution (D57, D71)")
                    .doesNotContain("Разорвать")
                    .doesNotContain("Пересоздать")
                    .doesNotContain("Удалить")
                    .doesNotContain("Спарить");
        }
    }

    // -------------------------------------------- UI-18: фильтр инцидентов

    @Test
    @DisplayName("UI-18.1: сужение по причине показывает строки одной причины и число из числа")
    void narrowingByCauseShowsHowManyOfHowMany() {
        try (BrowserlessShell shell = openedFlowWithIncidents()) {
            assertThat(shell.rowCount("incidents-tbody")).isEqualTo(3);
            assertThat(shell.text("incidents-shown")).contains("Показано 3 из 3");

            shell.choose("incidents-filter-cause", "VALUE_NOT_MAPPED");

            assertThat(shell.rowCount("incidents-tbody")).isEqualTo(2);
            assertThat(shell.text("incidents-shown"))
                    .as("молчание о полноте читается как полнота — тот же довод, которым INSP-2"
                            + " обязывает поиск называть охват")
                    .contains("Показано 2 из 3");
        }
    }

    @Test
    @DisplayName("UI-18.2: смена условия фильтра не выполняет запроса к поверхности")
    void changingTheFilterAsksTheSurfaceNothing() {
        try (BrowserlessShell shell = openedFlowWithIncidents()) {
            int settled = shell.requestPaths().size();

            shell.choose("incidents-filter-level", "FLOW");
            shell.choose("incidents-sort", "occurrences");

            assertThat(shell.requestPaths())
                    .as("список и так приезжает целиком; серверная фильтрация была бы второй"
                            + " дорогой к тому же вопросу")
                    .hasSize(settled);
            assertThat(shell.rowCount("incidents-tbody")).isEqualTo(1);
        }
    }

    // ------------------------------ UI-20: заметка о пороге — с поверхности

    @Test
    @DisplayName("UI-20.1: о необъявленном пороге сказано заметкой с поверхности, и ни одно место в тексте не помечено")
    void theThresholdNoteComesFromTheSurfaceAndMarksNothing() {
        try (BrowserlessShell shell = deployment().loaded().loggedIn()) {
            shell.clickInRow("health-tbody", 1, "Открыть");

            assertThat(shell.hidden("threshold-note")).isFalse();
            assertThat(shell.text("threshold-note"))
                    .contains("не объявляет порога")
                    .as("не объявленный порог нарушением НЕ является: документ без него"
                            + " поверхность принимает")
                    .contains("Нарушением это не является");
            assertThat(shell.markers())
                    .as("разбор текста в браузере ради вывода о документе — второе вычисление"
                            + " (D135), а показанный вывод — вердикт оболочки о документе (D133)")
                    .isEqualTo("[]");
        }
    }

    @Test
    @DisplayName("UI-20.1: у потока с объявленным порогом заметки нет")
    void aFlowThatDeclaresAThresholdGetsNoNote() {
        try (BrowserlessShell shell = deployment().loaded().loggedIn()) {
            shell.clickInRow("health-tbody", 0, "Открыть");

            assertThat(shell.hidden("threshold-note")).isTrue();
        }
    }

    @Test
    @DisplayName("UI-20.2: документ без порога сохраняется, и строки о пороге в нарушениях нет")
    void aDocumentWithNoThresholdIsSaved() {
        try (BrowserlessShell shell = deployment()
                .answering("PUT", "/api/admin/flows/" + OTHER_FLOW + "/configuration", 200,
                        summary(OTHER_FLOW), "X-Flow-Config-Version", "8")
                .loaded()
                .loggedIn()) {

            shell.clickInRow("health-tbody", 1, "Открыть");
            shell.edit(DOCUMENT);

            assertThat(shell.click("save-button")).isTrue();

            assertThat(shell.hidden("violations-panel"))
                    .as("порог, которого нет, нарушением не является: документ без него"
                            + " поверхность принимает")
                    .isTrue();
            assertThat(shell.text("violations-list")).doesNotContain("incidentThreshold");
            assertThat(shell.hidden("threshold-note"))
                    .as("заметка остаётся: она говорит о свойстве документа, а не об отказе")
                    .isFalse();
        }
    }

    @Test
    @DisplayName("UI-20.1: объявленный порог снимает заметку сразу после сохранения, а не после возврата на дашборд")
    void declaringAThresholdRemovesTheNoteOnTheSaveItself() {
        try (BrowserlessShell shell = deployment()
                .answering("PUT", "/api/admin/flows/" + OTHER_FLOW + "/configuration", 200,
                        summary(OTHER_FLOW), "X-Flow-Config-Version", "8")
                .loaded()
                .loggedIn()) {

            shell.clickInRow("health-tbody", 1, "Открыть");
            assertThat(shell.hidden("threshold-note")).isFalse();

            // Аналитик объявил порог и сохранил документ: поверхность отвечает
            // про этот поток иначе.
            shell.answeringInstead("GET", "/api/console/health", 200,
                    "[" + health(FLOW, "\"Продукты\"", "5") + ","
                            + health(OTHER_FLOW, "\"Вехи\"", "3") + "]");
            shell.edit(DOCUMENT);
            assertThat(shell.click("save-button")).isTrue();

            assertThat(shell.hidden("threshold-note"))
                    .as("на экране потока таймер здоровья погашен, и заметка, не перечитанная по"
                            + " самому действию, говорит о документе, которого больше нет — до"
                            + " возврата на дашборд и обратно")
                    .isTrue();
            assertThat(shell.markers())
                    .as("перечитана она с поверхности, а не выведена из текста в редакторе:"
                            + " в документе по-прежнему не помечено ни одного места (D133, D135)")
                    .isEqualTo("[]");
        }
    }

    // ------------------------------------------------- UI-21: палитра сигналов

    @Test
    @DisplayName("UI-21.1: окрашено только то, что требует человека; SKIPPED не окрашен как отказ")
    void onlyWhatWaitsForAHumanIsColoured() {
        try (BrowserlessShell shell = deployment().loaded().loggedIn()) {
            assertThat(shell.classesIn("health-tbody"))
                    .as("подавление намеренно и штатно: окрашенное как отказ, оно отправляет"
                            + " оператора разбираться с тем, что работает как задумано")
                    .doesNotContain("signal-skipped", "signal-deleted", "signal-pending",
                            "signal-deferred")
                    .as("окрашены два рода вещей, и оба — «требует человека»: сумма ждущих"
                            + " человека пар и достигнутый порог, за которым поток дальше не"
                            + " идёт никуда")
                    .contains("signal-attention");

            String styles = BrowserlessShell.shellSource("app.css");
            assertThat(styles)
                    .as("семь цветов на одной колонке — семь вещей, которые надо помнить, чтобы"
                            + " прочитать таблицу, тогда как вопрос один")
                    .doesNotContain(".signal-skipped")
                    .doesNotContain(".signal-deleted");
        }
    }

    // ------------------------------------------------------------------ сцена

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

    private static BrowserlessShell openedFlowWithIncidents() {
        BrowserlessShell shell = deployment()
                .answering("GET", "/api/console/flows/" + FLOW + "/incidents", 200, INCIDENTS)
                .loaded()
                .loggedIn();
        shell.clickInRow("health-tbody", 0, "Открыть");
        shell.click("tab-incidents");
        return shell;
    }

    private static BrowserlessShell deployment() {
        return BrowserlessShell.served()
                .answering("GET", "/api/console/health", 200,
                        "[" + health(FLOW, "\"Продукты\"", "5") + ","
                                + health(OTHER_FLOW, "\"Вехи\"", "null") + "]")
                .answering("GET", "/api/admin/flows", 200,
                        "[" + summary(FLOW) + "," + summary(OTHER_FLOW) + "]")
                .answering("GET", "/api/admin/flows/" + FLOW, 200, summary(FLOW))
                .answering("GET", "/api/admin/flows/" + OTHER_FLOW, 200, summary(OTHER_FLOW))
                .answering("GET", "/api/admin/flows/" + FLOW + "/configuration", 200, DOCUMENT,
                        "X-Flow-Config-Version", "7")
                .answering("GET", "/api/admin/flows/" + OTHER_FLOW + "/configuration", 200, DOCUMENT,
                        "X-Flow-Config-Version", "7")
                .answering("GET", "/api/console/pairs?identifier=WI-48213", 200, FOUND);
    }

    private static final String OTHER_FLOW = "dddddddd-dddd-dddd-dddd-dddddddddddd";

    private static final String DOCUMENT = """
            {"sides":{"A":{"connector":"sferaTasks","own":true},"B":{"connector":"msTfs"}},\
"selections":{"products":{}}}""";

    private static final String FOUND = "{\"identifier\":\"WI-48213\",\"total\":1,"
            + "\"pairs\":[{\"pairId\":\"" + PAIR + "\",\"flowId\":\"" + FLOW + "\","
            + "\"selection\":\"task\",\"matchedSides\":[\"B\"],\"externalIdA\":\"OWN-7\","
            + "\"externalIdB\":\"WI-48213\",\"state\":\"SYNCED\"}],"
            + "\"incidents\":[],\"searchedIn\":[\"PAIRS_OF_EVERY_FLOW\"],"
            + "\"limitations\":[],\"readAt\":\"2026-09-07T12:00:00Z\"}";

    private static final String CARD = "{\"pairId\":\"" + PAIR + "\",\"flowId\":\"" + FLOW + "\","
            + "\"selection\":\"task\",\"state\":\"SYNCED\",\"deferredFrom\":null,"
            + "\"stateEnteredAt\":\"2026-09-06T10:00:00Z\",\"flowIsRunning\":true,"
            + "\"sideA\":{\"side\":\"A\",\"externalId\":\"OWN-7\",\"url\":null,\"urlAtIncident\":null},"
            + "\"sideB\":{\"side\":\"B\",\"externalId\":\"WI-48213\",\"url\":null,\"urlAtIncident\":null},"
            + "\"snapshot\":{\"canonVersion\":1,\"fields\":{\"title\":\"веха\"}},"
            + "\"waits\":[],\"links\":null,"
            + "\"openIncidents\":[{\"id\":\"55555555-5555-5555-5555-555555555555\","
            + "\"classifier\":\"FIELD_MISSING\",\"occurrences\":2,"
            + "\"lastSeenAt\":\"2026-09-07T11:00:00Z\","
            + "\"detail\":{\"fields\":{\"nativeField\":\"titel\"}}}],"
            + "\"closedIncidents\":0,\"skipReevaluation\":null,"
            + "\"pendingReadings\":[],\"addressesDeclared\":true,"
            + "\"readAt\":\"2026-09-07T12:00:00Z\"}";

    private static final String INCIDENTS = "["
            + incident("11111111-1111-1111-1111-111111111111", "VALUE_NOT_MAPPED", PAIR, "task", 3)
            + "," + incident("22222222-2222-2222-2222-222222222222", "VALUE_NOT_MAPPED", PAIR,
                    "task", 1)
            + "," + incident("33333333-3333-3333-3333-333333333333", "PERMISSION_DENIED", null,
                    "task", 7) + "]";

    private static String incident(
            String id, String classifier, String pairId, String selection, int occurrences) {

        return "{\"id\":\"" + id + "\",\"flowId\":\"" + FLOW + "\",\"selection\":\"" + selection
                + "\",\"pairId\":" + (pairId == null ? "null" : "\"" + pairId + "\"")
                + ",\"side\":\"A\",\"externalIdA\":\"OWN-7\",\"externalIdB\":null"
                + ",\"classifier\":\"" + classifier + "\""
                + ",\"detail\":{\"fields\":{\"nativeField\":\"titel\"}}"
                + ",\"occurrences\":" + occurrences
                + ",\"firstSeenAt\":\"2026-09-07T10:00:00Z\""
                + ",\"lastSeenAt\":\"2026-09-07T1" + occurrences + ":00:00Z\""
                + ",\"configVersion\":7,\"open\":true}";
    }

    private static String health(String flowId, String name, String threshold) {
        return "{\"flowId\":\"" + flowId + "\",\"name\":" + name
                + ",\"sideConnectors\":[\"sferaTasks\",\"msTfs\"],\"selectionKeys\":[\"products\"]"
                + ",\"desiredState\":\"STOPPED\",\"configVersion\":7"
                + ",\"incidentsOpen\":3,\"incidentsOpenFlowLevel\":1,\"causesOpen\":2"
                + ",\"worstCausePairs\":2,\"thresholdPairsPerCause\":" + threshold
                + ",\"decisionsPending\":0,\"pairs\":9"
                + ",\"pairsByState\":{\"PENDING\":1,\"SYNCED\":5,\"SKIPPED\":2,\"DEFERRED\":0,"
                + "\"ERROR\":0,\"NEEDS_ATTENTION\":1,\"DELETED\":0}"
                + ",\"recordsRead\":9,\"recordsWritten\":9"
                + ",\"sidesDrained\":2,\"sidesWithProgress\":2"
                + ",\"oldestWatermark\":null,\"lastPolledAt\":null,\"stoppedByPlatform\":false}";
    }

    private static String summary(String flowId) {
        return "{\"flowId\":\"" + flowId + "\",\"name\":"
                + (flowId.equals(FLOW) ? "\"Продукты\"" : "\"Вехи\"")
                + ",\"desiredState\":\"STOPPED\",\"configured\":true,\"configVersion\":7"
                + ",\"schedule\":[]}";
    }
}
