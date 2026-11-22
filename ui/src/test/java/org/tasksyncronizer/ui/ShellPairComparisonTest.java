package org.tasksyncronizer.ui;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The comparison block of the pair card (OCC-5, task 3.4): the outcome and the
 * tick's verdict per field, shown as the surface computed them — the shell
 * derives neither (D135) — and a side that did not answer named rather than
 * compared against (OCC-5.3).
 */
class ShellPairComparisonTest {

    private static final String FLOW = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
    private static final String PAIR = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb";

    private static final String CARD = "{\"pairId\":\"" + PAIR + "\",\"flowId\":\"" + FLOW + "\","
            + "\"selection\":\"task\",\"state\":\"NEEDS_ATTENTION\",\"deferredFrom\":null,"
            + "\"stateEnteredAt\":\"2026-09-06T10:00:00Z\",\"flowIsRunning\":true,"
            + "\"sideA\":{\"side\":\"A\",\"externalId\":\"OWN-7\",\"url\":null,\"urlAtIncident\":null},"
            + "\"sideB\":{\"side\":\"B\",\"externalId\":\"WI-7\",\"url\":null,\"urlAtIncident\":null},"
            + "\"snapshot\":{\"canonVersion\":1,\"fields\":{\"title\":\"веха\"},"
            + "\"linksWritten\":false,\"links\":null},"
            + "\"waits\":[],\"links\":[],\"attachments\":[],\"openIncidents\":[],"
            + "\"closedIncidents\":0,\"skipReevaluation\":null,\"pendingReadings\":[],"
            + "\"addressesDeclared\":false,\"readAt\":\"2026-09-07T12:00:00Z\"}";

    private static final String SIDES = "\"sideA\":{\"side\":\"A\",\"outcome\":\"ANSWERED\","
            + "\"externalId\":\"OWN-7\",\"updatedAt\":\"2026-09-06T10:00:00Z\",\"payload\":{}},"
            + "\"sideB\":{\"side\":\"B\",\"outcome\":\"ANSWERED\",\"externalId\":\"WI-7\","
            + "\"updatedAt\":\"2026-09-06T10:00:00Z\",\"payload\":{}},"
            + "\"readAt\":\"2026-09-07T12:05:00Z\"";

    private static final String COMPARED = "{\"pairId\":\"" + PAIR + "\"," + SIDES + ","
            + "\"comparison\":{\"status\":\"COMPARED\",\"reason\":null,\"unanswered\":{},"
            + "\"pairState\":\"NEEDS_ATTENTION\",\"carriedByTheTick\":false,\"master\":null,"
            + "\"fields\":["
            + row("title", "DIVERGED", null, "RESIDUAL", null, null, "\"NoMasterDeclared\"", null, true)
            + "," + row("status", "CHANGED_ON_ONE_SIDE", "\"B\"", "CARRY", "\"B\"", "\"A\"", null, null, false)
            + "," + row("product", "IN_AGREEMENT", null, "NOTHING", null, null, null, null, false)
            + "]}}";

    private static final String NOT_READ = "{\"pairId\":\"" + PAIR + "\"," + SIDES + ","
            + "\"comparison\":{\"status\":\"NOT_COMPARED\",\"reason\":\"SIDE_NOT_READ\","
            + "\"unanswered\":{\"B\":\"ACCESS_DENIED\"},\"pairState\":null,"
            + "\"carriedByTheTick\":false,\"master\":null,\"fields\":[]}}";

    @Test
    @DisplayName("OCC-5: before a live read the block says it needs one, and shows no table")
    void beforeALiveReadTheBlockWaits() {
        try (BrowserlessShell shell = card(COMPARED)) {
            assertThat(shell.hidden("pair-comparison-table")).isTrue();
            assertThat(shell.text("pair-comparison-note")).contains("Прочитать обе стороны");
        }
    }

    @Test
    @DisplayName("OCC-5.1: each field shows the outcome and the tick's verdict, a residue with its reason")
    void eachFieldShowsItsOutcomeAndVerdict() {
        try (BrowserlessShell shell = card(COMPARED)) {
            shell.click("pair-live-button");

            assertThat(shell.hidden("pair-comparison-table")).isFalse();
            assertThat(shell.rowCount("pair-comparison-tbody")).isEqualTo(3);
            assertThat(shell.rowText("pair-comparison-tbody", 0))
                    .contains("title").contains("разошлись").contains("остаток")
                    .contains("NoMasterDeclared");
            assertThat(shell.rowText("pair-comparison-tbody", 1))
                    .contains("status").contains("B → A");
            assertThat(shell.text("pair-comparison-note"))
                    .as("a pair held by an incident is compared, and the tick carries it only once"
                            + " it is released")
                    .contains("NEEDS_ATTENTION");
        }
    }

    @Test
    @DisplayName("OCC-5.3: a side that did not answer is named, and nothing is shown as compared")
    void aSideThatDidNotAnswerIsNamed() {
        try (BrowserlessShell shell = card(NOT_READ)) {
            shell.click("pair-live-button");

            assertThat(shell.hidden("pair-comparison-table")).isTrue();
            assertThat(shell.text("pair-comparison-note"))
                    .contains("B").contains("ACCESS_DENIED").contains("не сравнивалось");
        }
    }

    private static String row(String field, String outcome, String moved, String verdict,
            String from, String to, String because, String closure, boolean presented) {
        return "{\"canonField\":\"" + field + "\",\"link\":false,\"outcome\":\"" + outcome + "\","
                + "\"movedSide\":" + moved + ",\"verdict\":\"" + verdict + "\",\"from\":" + from
                + ",\"to\":" + to + ",\"because\":" + because + ",\"closure\":" + closure
                + ",\"presented\":" + presented + ",\"snapshotHash\":\"h0\",\"hashA\":\"h1\","
                + "\"knownA\":true,\"hashB\":\"h2\",\"knownB\":true}";
    }

    private static BrowserlessShell card(String live) {
        BrowserlessShell shell = BrowserlessShell.served()
                .answering("GET", "/api/admin/flows", 200, "[]")
                .answering("GET", "/api/console/pairs?identifier=WI-7", 200, found())
                .answering("GET", "/api/console/pairs/" + PAIR + "/live", 200, live)
                .answering("GET", "/api/console/pairs/" + PAIR, 200, CARD)
                .loaded()
                .loggedIn();
        shell.type("pair-search-input", "WI-7");
        shell.click("pair-search-button");
        shell.clickInRow("pair-search-tbody", 0, "Карточка");
        return shell;
    }

    private static String found() {
        return "{\"identifier\":\"WI-7\",\"total\":1,\"pairs\":[{\"pairId\":\"" + PAIR + "\","
                + "\"flowId\":\"" + FLOW + "\",\"selection\":\"task\",\"matchedSides\":[\"B\"],"
                + "\"externalIdA\":\"OWN-7\",\"externalIdB\":\"WI-7\",\"state\":\"NEEDS_ATTENTION\"}],"
                + "\"incidents\":[],\"searchedIn\":[\"PAIRS_OF_EVERY_FLOW\"],\"limitations\":[],"
                + "\"readAt\":\"2026-09-07T12:00:00Z\"}";
    }
}
