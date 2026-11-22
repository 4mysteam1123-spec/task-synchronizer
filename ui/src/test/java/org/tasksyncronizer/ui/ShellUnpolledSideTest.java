package org.tasksyncronizer.ui;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Строка вотермарки стороны, которую поток не опрашивает (OPS-14.4).
 *
 * <p>Правило оболочки, и потому с тестом здесь: строка такой стороны
 * <b>показывается</b> — это единственное видимое свидетельство того, с какой
 * отметки продолжится опрос, когда признак вернут, — но с пометкой, и её время
 * не предъявляется как отставание. Молча показанная, замороженная строка
 * читается как поток, переставший работать.
 *
 * <p>Признак приходит с поверхности вместе со строкой. Документ, который здесь
 * отдаётся, признака не объявляет вовсе: оболочка, вычисляющая его из текста
 * документа, прошла бы мимо пометки — и это второе вычисление того, что считает
 * платформа (D135, UI-20).
 */
class ShellUnpolledSideTest {

    private static final String FLOW = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";

    @Test
    @DisplayName("OPS-14.4: строка неопрашиваемой стороны показана с пометкой, а её время — не отставание")
    void theRowOfAnUnpolledSideIsShownAndMarked() {
        try (BrowserlessShell shell = openedProgress()) {
            assertThat(shell.rowCount("watermarks-tbody"))
                    .as("строку не скрывают: с неё продолжится опрос после возврата признака")
                    .isEqualTo(2);
            assertThat(shell.rowText("watermarks-tbody", 0))
                    .as("сторона A объявлена неопрашиваемой, и экран говорит это словом")
                    .contains("сторона не опрашивается")
                    .contains("не отставание");
            assertThat(shell.rowText("watermarks-tbody", 1))
                    .as("опрашиваемая сторона показывается как прежде")
                    .doesNotContain("не опрашивается");
        }
    }

    private static BrowserlessShell openedProgress() {
        BrowserlessShell shell = BrowserlessShell.served()
                .answering("GET", "/api/console/health", 200, "[" + HEALTH + "]")
                .answering("GET", "/api/admin/flows", 200, "[" + SUMMARY + "]")
                .answering("GET", "/api/admin/flows/" + FLOW, 200, SUMMARY)
                .answering("GET", "/api/admin/flows/" + FLOW + "/configuration", 200, DOCUMENT,
                        "X-Flow-Config-Version", "7")
                .answering("GET", "/api/console/flows/" + FLOW + "/progress", 200, PROGRESS)
                .loaded()
                .loggedIn();
        shell.clickInRow("health-tbody", 0, "Открыть");
        shell.click("tab-progress");
        return shell;
    }

    /** Признака в документе нет: пометка обязана прийти из ответа поверхности. */
    private static final String DOCUMENT = """
            {"sides":{"A":{"connector":"sferaTasks","own":true},"B":{"connector":"msTfs"}},\
"selections":{"products":{}}}""";

    private static final String PROGRESS = "{\"flowId\":\"" + FLOW + "\","
            + "\"pairsByState\":{\"SYNCED\":41},\"loads\":[],"
            + "\"watermarks\":["
            + "{\"selection\":\"products\",\"side\":\"A\",\"scope\":\"default\","
            + "\"watermark\":\"2026-08-01T10:00:00Z\",\"advancedAt\":\"2026-08-01T10:05:00Z\","
            + "\"polled\":false},"
            + "{\"selection\":\"products\",\"side\":\"B\",\"scope\":\"default\","
            + "\"watermark\":\"2026-09-07T10:00:00Z\",\"advancedAt\":\"2026-09-07T10:05:00Z\","
            + "\"polled\":true}],"
            + "\"linksWaitForEverySelection\":false}";

    private static final String HEALTH = "{\"flowId\":\"" + FLOW + "\",\"name\":\"Продукты\""
            + ",\"sideConnectors\":[\"sferaTasks\",\"msTfs\"],\"selectionKeys\":[\"products\"]"
            + ",\"desiredState\":\"STOPPED\",\"configVersion\":7"
            + ",\"incidentsOpen\":0,\"incidentsOpenFlowLevel\":0,\"causesOpen\":0"
            + ",\"worstCausePairs\":null,\"thresholdPairsPerCause\":null"
            + ",\"decisionsPending\":0,\"pairs\":41"
            + ",\"pairsByState\":{\"SYNCED\":41}"
            + ",\"recordsRead\":41,\"recordsWritten\":41"
            + ",\"sidesDrained\":1,\"sidesWithProgress\":1"
            + ",\"oldestWatermark\":\"2026-09-07T10:00:00Z\""
            + ",\"lastPolledAt\":\"2026-09-07T10:05:00Z\",\"stoppedByPlatform\":false}";

    private static final String SUMMARY = "{\"flowId\":\"" + FLOW + "\",\"name\":\"Продукты\""
            + ",\"desiredState\":\"STOPPED\",\"configured\":true,\"configVersion\":7"
            + ",\"schedule\":[]}";
}
