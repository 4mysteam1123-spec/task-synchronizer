package org.tasksyncronizer.ui;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Стартовый экран оболочки — здоровье потоков развёртывания (UI-16, OPS-21).
 *
 * <p>Оператор приходит, не зная, какой поток его ждёт. Экран, требующий сначала
 * выбрать поток, требует у него тот самый ответ, за которым он пришёл, — то же
 * основание, по которому UI-15 вынес поиск пары на верхний уровень.
 *
 * <p>Вторая половина проверяемого — то, о чём экран обязан <b>не</b> умолчать
 * (OPS-21): число «требует человека» без оговорки читается как очередь, которую
 * платформа разбирает, а это ровно та ошибка, ради избегания которой
 * {@code v_flow_health} выехало без колонки master-разрешения (D73).
 */
class ShellHealthTest {

    private static final String BURNING = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
    private static final String QUIET = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb";

    @Test
    @DisplayName("UI-16.1: оболочка открывается строкой на поток, и по ней видно, какой поток ждёт человека")
    void theShellOpensOnARowPerFlow() {
        try (BrowserlessShell shell = deployment().loaded().loggedIn()) {
            assertThat(shell.hidden("view-health"))
                    .as("стартовый экран — здоровье развёртывания, а не перечень потоков")
                    .isFalse();
            assertThat(shell.rowCount("health-tbody")).isEqualTo(2);
            assertThat(shell.rowText("health-tbody", 0))
                    .as("имя задано человеком — показано оно")
                    .contains("Продукты")
                    .as("идентификатор стоит рядом: представления PostgreSQL и runbook имени не знают")
                    .contains(BURNING);
            assertThat(shell.rowText("health-tbody", 1))
                    .as("имя не задано — ярлык собран из составных строки здоровья")
                    .contains("sferaTasks ↔ msTfs · defects")
                    .contains("имя не задано");
            assertThat(shell.requestPaths())
                    .as("ярлык безымянного потока не стоит чтения его документа: экран"
                            + " обновляется сам, и цена платилась бы на каждой перерисовке")
                    .noneSatisfy(path -> assertThat(path).contains("/configuration"));
        }
    }

    @Test
    @DisplayName("UI-16.2: поток, остановленный порогом, отличим от обычного остановленного")
    void aFlowStoppedByTheThresholdIsNotAnOrdinaryStoppedFlow() {
        try (BrowserlessShell shell = deployment().loaded().loggedIn()) {
            assertThat(shell.rowText("health-tbody", 0))
                    .as("оператор, не различивший «я остановил» и «платформа остановила», нажмёт"
                            + " «запустить» и получит остановку снова")
                    .contains("остановлен порогом");
            assertThat(shell.rowText("health-tbody", 1))
                    .doesNotContain("остановлен порогом");
        }
    }

    @Test
    @DisplayName("UI-16.3: не объявленный порог сказан словами, а не пустым местом в колонке")
    void anUndeclaredThresholdIsSaidInWords() {
        try (BrowserlessShell shell = deployment().loaded().loggedIn()) {
            assertThat(shell.rowText("health-tbody", 1))
                    .as("такой поток не будет остановлен платформой ни при каком числе"
                            + " инцидентов (D131), и это норма развёртывания, а не отказ")
                    .contains("порог не объявлен");
        }
    }

    @Test
    @DisplayName("UI-2.2: активный поток с пустым расписанием показан расхождением и на дашборде")
    void anUnderActivatedFlowIsShownAsADivergenceOnTheDashboardToo() {
        try (BrowserlessShell shell = deployment().loaded().loggedIn()) {
            assertThat(shell.rowText("health-tbody", 1))
                    .as("активный поток с пустым расписанием — единственный наблюдаемый признак"
                            + " потока, активированного не полностью (FAPI-5)")
                    .contains("расхождение");
        }
    }

    @Test
    @DisplayName("UI-16.4: в развёртывании нет ни одного потока — сказано, что гореть нечему, и есть переход к заведению")
    void anEmptyDeploymentSaysThereIsNothingToBurnAndLeadsToCreatingAFlow() {
        try (BrowserlessShell shell = BrowserlessShell.served()
                .answering("GET", "/api/console/health", 200, "[]")
                .answering("GET", "/api/admin/flows", 200, "[]")
                .loaded()
                .loggedIn()) {

            assertThat(shell.hidden("health-empty")).isFalse();
            assertThat(shell.text("health-empty"))
                    .as("пустая таблица не объясняет ни что такое поток, ни откуда он берётся")
                    .contains("поток");
            assertThat(shell.hidden("create-flow-button"))
                    .as("переход к заведению потока — на том же экране")
                    .isFalse();
            assertThat(shell.rowCount("health-tbody")).isZero();
        }
    }

    @Test
    @DisplayName("UI-16.5: из строки потока оператор попадает на экран этого потока")
    void aFlowsRowLeadsToThatFlowsScreen() {
        try (BrowserlessShell shell = deployment().loaded().loggedIn()) {
            shell.clickInRow("health-tbody", 0, "Открыть");

            assertThat(shell.hidden("view-flow")).isFalse();
            assertThat(shell.text("flow-title")).contains("Продукты");
        }
    }

    @Test
    @DisplayName("OPS-21.1: рядом с watermark сказано, что продвинутый курсор не означает перенесённого")
    void theWatermarkCaveatIsOnTheDashboard() {
        try (BrowserlessShell shell = deployment().loaded().loggedIn()) {
            assertThat(shell.text("health-caveat-watermark"))
                    .as("курсор идёт дальше независимо от того, чем кончилось применение,"
                            + " включая запись, оставленную в NEEDS_ATTENTION (CD-19, APL-8)")
                    .contains("не означает");
        }
    }

    @Test
    @DisplayName("OPS-21.2: экран говорит, что расхождения предъявляются, а не разрешаются платформой")
    void divergencesArePresentedAndNotResolved() {
        try (BrowserlessShell shell = deployment().loaded().loggedIn()) {
            assertThat(shell.text("health-caveat-divergence"))
                    .as("без этой строки колонка «требует человека» читается как очередь,"
                            + " которую платформа разбирает, — ровно та ошибка, ради избегания"
                            + " которой v_flow_health выехало без колонки master-разрешения (D73)")
                    .contains("не разреша");
        }
    }

    @Test
    @DisplayName("OPS-21.3: ни один поток не объявил порога — экран называет это состоянием развёртывания")
    void aDeploymentWhereNoFlowDeclaresAThresholdSaysSo() {
        try (BrowserlessShell shell = BrowserlessShell.served()
                .answering("GET", "/api/console/health", 200,
                        "[" + health(QUIET, "null", "null", "STOPPED", false) + "]")
                .answering("GET", "/api/admin/flows", 200, "[" + summary(QUIET, "STOPPED") + "]")
                .loaded()
                .loggedIn()) {

            assertThat(shell.text("health-caveat-threshold"))
                    .as("платформа не остановит ни один поток этого развёртывания — это состояние,"
                            + " а не отказ, и молчать о нём нельзя")
                    .contains("ни один поток");
        }
    }

    @Test
    @DisplayName("UI-2.2: тик обновляет и расписание — иначе расхождение показано там, где его нет")
    void theTickRereadsTheScheduleTheDivergenceIsDerivedFrom() {
        try (BrowserlessShell shell = deployment().loaded().loggedIn()) {
            assertThat(shell.rowText("health-tbody", 1)).contains("расхождение");
            int settled = shell.requestPaths().size();

            // Поток запустили из соседней вкладки: расписание появилось,
            // здоровье говорит то же самое.
            shell.answeringInstead("GET", "/api/admin/flows", 200,
                    "[" + summary(BURNING, "STOPPED") + "," + scheduled(QUIET) + "]");
            shell.tick();

            assertThat(shell.requestPaths().subList(settled, shell.requestPaths().size()))
                    .as("строка здоровья собирается из ДВУХ ответов: расписание живёт в таблице"
                            + " планировщика и спрашивается через его же API, а v_flow_health его"
                            + " не несёт")
                    .anySatisfy(path -> assertThat(path).contains("/api/console/health"))
                    .anySatisfy(path -> assertThat(path).endsWith("/api/admin/flows"));
            assertThat(shell.rowText("health-tbody", 1))
                    .as("свежая половина плюс половина, снятая при последнем ручном обновлении,"
                            + " дают расхождение, которого нет, — и держится оно до следующего"
                            + " ручного обновления, то есть как угодно долго")
                    .doesNotContain("расхождение");
        }
    }

    @Test
    @DisplayName("UI-8: перечень потоков по таймеру не перерисовывается, а его устаревание названо признаком")
    void theFlowListIsNotRebuiltByTheTimerAndItsStalenessIsSaidOutLoud() {
        try (BrowserlessShell shell = deployment().loaded().loggedIn()) {
            assertThat(shell.rowText("flows-tbody", 1)).contains("активен");
            assertThat(shell.hidden("flows-stale")).isTrue();

            // Платформа остановила поток порогом между двумя обновлениями.
            shell.answeringInstead("GET", "/api/console/health", 200,
                    "[" + health(BURNING, "\"Продукты\"", "5", "STOPPED", true)
                            + "," + health(QUIET, "null", "null", "STOPPED", true) + "]");
            shell.answeringInstead("GET", "/api/admin/flows", 200,
                    "[" + summary(BURNING, "STOPPED") + "," + summary(QUIET, "STOPPED") + "]");
            shell.tick();

            assertThat(shell.rowText("health-tbody", 1)).contains("остановлен порогом");
            assertThat(shell.rowText("flows-tbody", 1))
                    .as("строка, перестроившаяся под курсором, приводит к действию по потоку,"
                            + " который только что уехал, — а в этой строке «Удалить»; нажатие,"
                            + " попавшее на тик, не доходит вовсе")
                    .contains("активен");
            assertThat(shell.hidden("flows-stale"))
                    .as("две таблицы одного экрана расходятся штатно, и молчание об этом читается"
                            + " как согласие: ни одна строка не говорит, которой верить")
                    .isFalse();

            shell.click("refresh-flows-button");

            assertThat(shell.rowText("flows-tbody", 1))
                    .as("обновление — явное действие оператора, и оно приводит перечень в"
                            + " соответствие целиком")
                    .contains("остановлен");
            assertThat(shell.hidden("flows-stale")).isTrue();
        }
    }

    @Test
    @DisplayName("UI-8: признак устаревания зажигает и переименование потока — перечень берёт ярлык из той же строки здоровья")
    void aRenameMadeElsewhereMarksTheListStaleToo() {
        try (BrowserlessShell shell = deployment().loaded().loggedIn()) {
            assertThat(shell.rowText("flows-tbody", 1)).contains("sferaTasks ↔ msTfs · defects");

            // Поток назвали из соседней вкладки: перечень потоков ответил тем
            // же, изменилась только строка здоровья.
            shell.answeringInstead("GET", "/api/console/health", 200,
                    "[" + health(BURNING, "\"Продукты\"", "5", "STOPPED", true)
                            + "," + health(QUIET, "\"Дефекты\"", "null", "ACTIVE", false) + "]");
            shell.tick();

            assertThat(shell.rowText("health-tbody", 1)).contains("Дефекты");
            assertThat(shell.hidden("flows-stale"))
                    .as("перечень, молчащий о второй половине, называет поток прежним ярлыком"
                            + " прямо под свежим именем в таблице выше")
                    .isFalse();
        }
    }

    /**
     * #90. Такт, падающий каждый интервал, watermark не двигает, как и тихий
     * источник, — на экране это было одно и то же. Счёт падений подряд приходит
     * строкой расписания (у планировщика, как и само расписание) и сказан
     * словами в состоянии потока.
     */
    @Test
    @DisplayName("#90: такт опроса, падающий подряд, назван в строке потока")
    void aPollTickFailingInARowIsSaidOnTheFlowsRow() {
        try (BrowserlessShell shell = deployment().loaded().loggedIn()) {
            assertThat(shell.rowText("health-tbody", 1)).doesNotContain("такт опроса падает");

            shell.answeringInstead("GET", "/api/admin/flows", 200,
                    "[" + summary(BURNING, "STOPPED") + "," + failing(QUIET, 6) + "]");
            shell.tick();

            assertThat(shell.rowText("health-tbody", 1))
                    .as("иначе поток, который стоит, неотличим от потока, которому нечего нести")
                    .contains("такт опроса падает 6 раз подряд");
        }
    }

    @Test
    @DisplayName("#90: такт, который проходит, ничем не помечен")
    void aPollTickThatPassesIsNotMarked() {
        try (BrowserlessShell shell = deployment().loaded().loggedIn()) {
            shell.answeringInstead("GET", "/api/admin/flows", 200,
                    "[" + summary(BURNING, "STOPPED") + "," + failing(QUIET, 0) + "]");
            shell.tick();

            assertThat(shell.rowText("health-tbody", 1)).doesNotContain("падает");
        }
    }

    @Test
    @DisplayName("#90: рядом с watermark — самый давний опрос стороны, а не самый свежий")
    void theDashboardShowsTheLeastRecentlyPolledSide() {
        try (BrowserlessShell shell = deployment().loaded().loggedIn()) {
            assertThat(shell.rowText("health-tbody", 0))
                    .as("максимум по сторонам прячет сторону, которая встала, за той, что идёт")
                    .contains("2026-09-05T11:20:00Z")
                    .doesNotContain("2026-09-05T12:05:00Z");
        }
    }

    @Test
    @DisplayName("UI-2.1: перечень потоков стал разделом стартового экрана, а не отдельным входом")
    void theFlowListIsASectionOfTheStartScreen() {
        try (BrowserlessShell shell = deployment().loaded().loggedIn()) {
            assertThat(shell.hidden("flows-section")).isFalse();
            assertThat(shell.rowCount("flows-tbody")).isEqualTo(2);
        }
    }

    // ------------------------------------------------------------------ сцена

    /** Два потока: горящий и тихий. */
    private static BrowserlessShell deployment() {
        return BrowserlessShell.served()
                .answering("GET", "/api/console/health", 200,
                        "[" + health(BURNING, "\"Продукты\"", "5", "STOPPED", true)
                                + "," + health(QUIET, "null", "null", "ACTIVE", false) + "]")
                .answering("GET", "/api/admin/flows", 200,
                        "[" + summary(BURNING, "STOPPED") + "," + summary(QUIET, "ACTIVE") + "]")
                .answering("GET", "/api/admin/flows/" + BURNING, 200, summary(BURNING, "STOPPED"))
                .answering("GET", "/api/admin/flows/" + BURNING + "/configuration", 200,
                        "{\"sides\":{\"A\":{\"connector\":\"sferaTasks\",\"own\":true},"
                                + "\"B\":{\"connector\":\"msTfs\"}},\"selections\":{\"products\":{}}}",
                        "X-Flow-Config-Version", "7");
    }

    private static String health(
            String flowId, String name, String threshold, String state, boolean stoppedByPlatform) {

        return "{\"flowId\":\"" + flowId + "\",\"name\":" + name
                + ",\"sideConnectors\":[\"sferaTasks\",\"msTfs\"]"
                + ",\"selectionKeys\":[\"" + (name.equals("null") ? "defects" : "products") + "\"]"
                + ",\"desiredState\":\"" + state + "\",\"configVersion\":7"
                + ",\"incidentsOpen\":3,\"incidentsOpenFlowLevel\":1,\"causesOpen\":2"
                + ",\"worstCausePairs\":5,\"thresholdPairsPerCause\":" + threshold
                + ",\"decisionsPending\":1,\"pairs\":10"
                + ",\"pairsByState\":{\"PENDING\":1,\"SYNCED\":6,\"SKIPPED\":1,\"DEFERRED\":0,"
                + "\"ERROR\":1,\"NEEDS_ATTENTION\":1,\"DELETED\":0}"
                + ",\"recordsRead\":100,\"recordsWritten\":90"
                + ",\"sidesDrained\":2,\"sidesWithProgress\":2"
                + ",\"oldestWatermark\":\"2026-09-05T12:00:00Z\""
                + ",\"lastPolledAt\":\"2026-09-05T12:05:00Z\""
                + ",\"stoppedByPlatform\":" + stoppedByPlatform
                + ",\"leastRecentlyPolledAt\":\"2026-09-05T11:20:00Z\"}";
    }

    /** Тихий поток активен, а в расписании пусто — расхождение UI-2.2. */
    private static String summary(String flowId, String state) {
        return "{\"flowId\":\"" + flowId + "\",\"name\":"
                + (flowId.equals(BURNING) ? "\"Продукты\"" : "null")
                + ",\"desiredState\":\"" + state
                + "\",\"configured\":true,\"configVersion\":7,\"schedule\":[]}";
    }

    /** Поток активен, такт опроса стоит в расписании и падает столько раз подряд. */
    private static String failing(String flowId, int failuresInARow) {
        return "{\"flowId\":\"" + flowId + "\",\"name\":null,\"desiredState\":\"ACTIVE\""
                + ",\"configured\":true,\"configVersion\":7"
                + ",\"schedule\":[{\"kind\":\"POLL_MERGE_TICK\""
                + ",\"nextExecution\":\"2026-09-05T12:10:00Z\""
                + ",\"failuresInARow\":" + failuresInARow
                + ",\"lastFailureAt\":" + (failuresInARow > 0 ? "\"2026-09-05T12:09:00Z\"" : "null")
                + "}]}";
    }

    /** Тот же поток, но задание для него в расписании уже стоит. */
    private static String scheduled(String flowId) {
        return "{\"flowId\":\"" + flowId + "\",\"name\":null,\"desiredState\":\"ACTIVE\""
                + ",\"configured\":true,\"configVersion\":7"
                + ",\"schedule\":[{\"kind\":\"POLL_MERGE_TICK\""
                + ",\"nextExecution\":\"2026-09-05T12:10:00Z\"}]}";
    }
}
