package org.tasksyncronizer.ui;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Таймеры оболочки (UI-19): ни один не работает на невидимой вкладке, и период
 * каждого — константа оболочки.
 *
 * <p>Иначе цена платится за экран, на который никто не смотрит, и растёт с
 * числом забытых открытых вкладок, а не с числом операторов. Чтение здоровья
 * развёртывания (OPS-20) — самый дорогой запрос, который платформа выполняет по
 * таймеру, а не по действию человека.
 *
 * <p>Правило распространяется на <b>все</b> таймеры, включая уже существовавшую
 * панель хода синхронизации: два таймера с разными правилами про одно и то же
 * через полгода читаются как недосмотр в одном из них.
 */
class ShellTimersTest {

    private static final String FLOW = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";

    @Test
    @DisplayName("UI-19.1: вкладка ушла из вида — опрос поверхности прекращается")
    void aHiddenTabStopsPollingTheSurface() {
        try (BrowserlessShell shell = deployment().loaded().loggedIn()) {
            int settled = shell.requestPaths().size();

            shell.tabHidden();
            shell.tick();

            assertThat(shell.requestPaths())
                    .as("цена таймера растёт с числом забытых вкладок, а не с числом операторов")
                    .hasSize(settled);
        }
    }

    @Test
    @DisplayName("UI-19.2: вкладка вернулась — опрос возобновляется, и показанное приводится в соответствие")
    void aTabThatCameBackResumesPolling() {
        try (BrowserlessShell shell = deployment().loaded().loggedIn()) {
            shell.tabHidden();
            shell.tick();
            int settled = shell.requestPaths().size();

            shell.tabVisible();

            assertThat(shell.requestPaths())
                    .as("возвращение само по себе приводит показанное в соответствие: ждать"
                            + " следующего интервала значит показывать устаревшее")
                    .hasSizeGreaterThan(settled);
            int afterReturn = shell.requestPaths().size();
            shell.tick();
            assertThat(shell.requestPaths()).hasSizeGreaterThan(afterReturn);
        }
    }

    @Test
    @DisplayName("UI-19: панель хода синхронизации подчиняется тому же правилу, что и дашборд")
    void theProgressPanelObeysTheSameRule() {
        try (BrowserlessShell shell = deployment()
                .answering("GET", "/api/admin/flows/" + FLOW, 200, summary())
                .answering("GET", "/api/admin/flows/" + FLOW + "/configuration", 200,
                        DOCUMENT, "X-Flow-Config-Version", "7")
                .answering("GET", "/api/console/flows/" + FLOW + "/progress", 200, PROGRESS)
                .loaded()
                .loggedIn()) {

            shell.clickInRow("health-tbody", 0, "Открыть");
            shell.click("tab-progress");
            int settled = shell.requestPaths().size();

            shell.tabHidden();
            shell.tick();

            assertThat(shell.requestPaths())
                    .as("два таймера с разными правилами про одно и то же через полгода читаются"
                            + " как недосмотр в одном из них")
                    .hasSize(settled);
        }
    }

    @Test
    @DisplayName("UI-19: период самообновления — константа оболочки, а не настройка развёртывания")
    void theRefreshPeriodIsAConstantOfTheShell() {
        String source = BrowserlessShell.shellSource("app.js");

        assertThat(source)
                .as("ручка, которую никто не станет крутить, устаревает не будучи ни разу"
                        + " повёрнутой, — то же основание, по которому UI-1 отказал оболочке"
                        + " во второй настройке развёртывания")
                .contains("var HEALTH_REFRESH_MS =")
                .contains("var PROGRESS_REFRESH_MS =");
        assertThat(source)
                .as("период не приходит ни свойством развёртывания, ни числом из ответа"
                        + " поверхности")
                .doesNotContain("refreshIntervalMs")
                .doesNotContain("r.json.refreshInterval");
    }

    // ------------------------------------------------------------------ сцена

    private static final String DOCUMENT = """
            {"sides":{"A":{"connector":"sferaTasks","own":true},"B":{"connector":"msTfs"}},\
"selections":{"products":{}}}""";

    private static final String PROGRESS = """
            {"flowId":"aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa",\
"pairsByState":{"SYNCED":2},"loads":[],"watermarks":[],\
"linksWaitForEverySelection":false}""";

    private static BrowserlessShell deployment() {
        return BrowserlessShell.served()
                .answering("GET", "/api/console/health", 200, "[" + health() + "]")
                .answering("GET", "/api/admin/flows", 200, "[" + summary() + "]");
    }

    private static String health() {
        return "{\"flowId\":\"" + FLOW + "\",\"name\":\"Продукты\""
                + ",\"sideConnectors\":[\"sferaTasks\",\"msTfs\"],\"selectionKeys\":[\"products\"]"
                + ",\"desiredState\":\"ACTIVE\",\"configVersion\":7"
                + ",\"incidentsOpen\":0,\"incidentsOpenFlowLevel\":0,\"causesOpen\":0"
                + ",\"worstCausePairs\":0,\"thresholdPairsPerCause\":5"
                + ",\"decisionsPending\":0,\"pairs\":2"
                + ",\"pairsByState\":{\"PENDING\":0,\"SYNCED\":2,\"SKIPPED\":0,\"DEFERRED\":0,"
                + "\"ERROR\":0,\"NEEDS_ATTENTION\":0,\"DELETED\":0}"
                + ",\"recordsRead\":2,\"recordsWritten\":2"
                + ",\"sidesDrained\":2,\"sidesWithProgress\":2"
                + ",\"oldestWatermark\":null,\"lastPolledAt\":null,\"stoppedByPlatform\":false}";
    }

    private static String summary() {
        return "{\"flowId\":\"" + FLOW + "\",\"name\":\"Продукты\",\"desiredState\":\"ACTIVE\""
                + ",\"configured\":true,\"configVersion\":7"
                + ",\"schedule\":[{\"kind\":\"POLL_MERGE_TICK\",\"nextExecution\":null}]}";
    }
}
