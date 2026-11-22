package org.tasksyncronizer.ui;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The master-resolution and restore columns of the health screen (OCC-2, OCC-6,
 * task 2.7): the surface's numbers shown as they arrive, an undeclared threshold
 * said in words, and only the crossed threshold coloured (UI-21).
 */
class ShellMasterHealthTest {

    private static final String CROSSED = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
    private static final String UNDECLARED = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb";
    /** The column after "worst cause / threshold". */
    private static final int MASTER_COLUMN = 4;

    @Test
    @DisplayName("OCC-2.1: the worst field, its count against the threshold and the window are named, and the crossing is coloured")
    void aCrossedThresholdIsNamedAndColoured() {
        try (BrowserlessShell shell = deployment()) {
            assertThat(shell.rowText("health-tbody", 0))
                    .contains("status").contains("3 из 2").contains("P7D")
                    .contains("восстановлений: 1");
            assertThat(shell.classesInCell("health-tbody", 0, MASTER_COLUMN))
                    .as("a threshold crossed is a disagreement somebody has to settle (UI-21)")
                    .contains("signal-attention");
        }
    }

    @Test
    @DisplayName("OCC-2.2: an undeclared master threshold is said in words and not coloured")
    void anUndeclaredThresholdIsSaidInWords() {
        try (BrowserlessShell shell = deployment()) {
            assertThat(shell.rowText("health-tbody", 1))
                    .contains("порог master не объявлен")
                    .contains("4 событий");
            assertThat(shell.classesInCell("health-tbody", 1, MASTER_COLUMN))
                    .doesNotContain("signal-attention");
        }
    }

    private static BrowserlessShell deployment() {
        return BrowserlessShell.served()
                .answering("GET", "/api/console/health", 200, "["
                        + health(CROSSED, "\"status\"", 3, "2", "\"P7D\"", true, 5, 1) + ","
                        + health(UNDECLARED, "\"title\"", 2, "null", "null", false, 4, 0) + "]")
                .answering("GET", "/api/admin/flows", 200,
                        "[" + summary(CROSSED) + "," + summary(UNDECLARED) + "]")
                .loaded()
                .loggedIn();
    }

    private static String health(String flowId, String worstField, int worstEvents,
            String threshold, String window, boolean exceeded, int events, int restores) {
        return "{\"flowId\":\"" + flowId + "\",\"name\":\"Поток\""
                + ",\"sideConnectors\":[\"sferaTasks\",\"msTfs\"],\"selectionKeys\":[\"task\"]"
                + ",\"desiredState\":\"STOPPED\",\"configVersion\":7"
                + ",\"incidentsOpen\":0,\"incidentsOpenFlowLevel\":0,\"causesOpen\":0"
                + ",\"worstCausePairs\":0,\"thresholdPairsPerCause\":null"
                + ",\"decisionsPending\":0,\"pairs\":10"
                + ",\"pairsByState\":{\"PENDING\":0,\"SYNCED\":10,\"SKIPPED\":0,\"DEFERRED\":0,"
                + "\"ERROR\":0,\"NEEDS_ATTENTION\":0,\"DELETED\":0}"
                + ",\"recordsRead\":10,\"recordsWritten\":10,\"sidesDrained\":1,\"sidesWithProgress\":1"
                + ",\"oldestWatermark\":null,\"lastPolledAt\":null,\"stoppedByPlatform\":false"
                + ",\"leastRecentlyPolledAt\":null"
                + ",\"masterEvents\":" + events + ",\"worstMasterField\":" + worstField
                + ",\"worstMasterFieldEvents\":" + worstEvents
                + ",\"masterAlertEventsPerField\":" + threshold
                + ",\"masterAlertWindow\":" + window
                + ",\"masterAlertExceeded\":" + exceeded + ",\"restores\":" + restores + "}";
    }

    private static String summary(String flowId) {
        return "{\"flowId\":\"" + flowId + "\",\"name\":\"Поток\",\"desiredState\":\"STOPPED\""
                + ",\"configured\":true,\"configVersion\":7,\"schedule\":[]}";
    }
}
