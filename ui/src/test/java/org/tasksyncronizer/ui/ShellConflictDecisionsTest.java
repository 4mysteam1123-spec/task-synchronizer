package org.tasksyncronizer.ui;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The operator's decisions about one pair on the card (DEC-2 … DEC-7, INSP-13,
 * tasks 4.1–4.3).
 *
 * <p>The rule this file pins is the one the destructive forms rest on: a
 * decision carries the hashes of what the comparison block <em>showed</em>
 * (DEC-6), taken from the answer the block was drawn from — never from a read
 * made at the moment of the click, which would be a decision over values the
 * operator never saw. The shell offers; the surface refuses, and its refusal is
 * shown as it is (D133).
 */
class ShellConflictDecisionsTest {

    private static final String FLOW = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
    private static final String PAIR = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb";
    private static final String DIVERGED = "dddddddd-dddd-dddd-dddd-000000000001";
    private static final String CONTESTED = "dddddddd-dddd-dddd-dddd-000000000002";

    private static final String SIDES = "\"sideA\":{\"side\":\"A\",\"outcome\":\"ANSWERED\","
            + "\"externalId\":\"OWN-7\",\"updatedAt\":\"2026-09-06T10:00:00Z\",\"payload\":{}},"
            + "\"sideB\":{\"side\":\"B\",\"outcome\":\"ANSWERED\",\"externalId\":\"WI-7\","
            + "\"updatedAt\":\"2026-09-06T10:00:00Z\",\"payload\":{}},"
            + "\"readAt\":\"2026-09-07T12:05:00Z\"";

    private static final String COMPARED = "{\"pairId\":\"" + PAIR + "\"," + SIDES + ","
            + "\"comparison\":{\"status\":\"COMPARED\",\"reason\":null,\"unanswered\":{},"
            + "\"pairState\":\"NEEDS_ATTENTION\",\"carriedByTheTick\":false,\"master\":null,"
            + "\"survivorSide\":null,\"survivorHash\":null,\"fields\":["
            + "{\"canonField\":\"title\",\"link\":false,\"outcome\":\"DIVERGED\",\"movedSide\":null,"
            + "\"verdict\":\"RESIDUAL\",\"from\":null,\"to\":null,\"because\":\"NoMasterDeclared\","
            + "\"closure\":null,\"presented\":true,\"snapshotHash\":\"shown-s\",\"hashA\":\"shown-a\","
            + "\"knownA\":true,\"hashB\":\"shown-b\",\"knownB\":true},"
            + "{\"canonField\":\"status\",\"link\":false,\"outcome\":\"IN_AGREEMENT\",\"movedSide\":null,"
            + "\"verdict\":\"NOTHING\",\"from\":null,\"to\":null,\"because\":null,\"closure\":null,"
            + "\"presented\":false,\"snapshotHash\":\"x\",\"hashA\":\"x\",\"knownA\":true,"
            + "\"hashB\":\"x\",\"knownB\":true}]}}";

    private static final String RECORD_GONE = "{\"pairId\":\"" + PAIR + "\"," + SIDES + ","
            + "\"comparison\":{\"status\":\"NOT_COMPARED\",\"reason\":\"RECORD_NOT_SERVED\","
            + "\"unanswered\":{\"A\":\"EMPTY_ANSWER\"},\"pairState\":\"NEEDS_ATTENTION\","
            + "\"carriedByTheTick\":false,\"master\":null,\"fields\":[],"
            + "\"survivorSide\":\"B\",\"survivorHash\":\"shown-survivor\"}}";

    private static final String ACCEPTED = "{\"id\":\"eeeeeeee-eeee-eeee-eeee-eeeeeeeeeeee\","
            + "\"flowIsRunning\":false,\"status\":\"accepted, and it will not be applied until this flow"
            + " is started\"}";

    @Test
    @DisplayName("DEC-6, 4.3: a side taken carries the hashes the block showed, and nothing is read again first")
    void aSideTakenCarriesWhatWasShown() {
        try (BrowserlessShell shell = card(divergedIncident(), COMPARED)) {
            shell.click("pair-live-button");
            int reads = liveReads(shell);
            shell.type("pair-decision-reason", "A is the agreed wording");

            shell.clickInRow("pair-comparison-tbody", 0, "Оставить A");

            String requests = shell.requests();
            assertThat(liveReads(shell))
                    .as("the decision is over what was shown; a read at the click would be over"
                            + " values nobody saw (DEC-6)")
                    .isEqualTo(reads);
            assertThat(requests).contains("/api/console/incidents/" + DIVERGED + "/take-side");
            assertThat(requests)
                    .contains("shown-s").contains("shown-a").contains("shown-b")
                    .contains("A is the agreed wording");
            assertThat(shell.text("pair-decision-note"))
                    .as("accepted is not done, and a stopped flow applies nothing (OPS-8.2)")
                    .contains("will not be applied until");
        }
    }

    @Test
    @DisplayName("DEC-2: a field nobody can take a side on offers no button")
    void aFieldWithoutADivergenceOffersNothing() {
        try (BrowserlessShell shell = card(divergedIncident(), COMPARED)) {
            shell.click("pair-live-button");

            assertThat(shell.rowText("pair-comparison-tbody", 1)).doesNotContain("Оставить");
        }
    }

    @Test
    @DisplayName("DEC-3, DEC-6: a contested deletion is carried with the surviving record's hash as shown")
    void aDeletionCarriesTheSurvivorAsShown() {
        try (BrowserlessShell shell = card(contestedIncident(), RECORD_GONE)) {
            shell.click("pair-live-button");
            shell.type("pair-decision-reason", "closed on purpose");

            assertThat(shell.hidden("pair-carry-deletion-button")).isFalse();
            shell.click("pair-carry-deletion-button");

            assertThat(shell.requests())
                    .contains("/api/console/incidents/" + CONTESTED + "/carry-deletion")
                    .contains("shown-survivor")
                    .contains("closed on purpose");
        }
    }

    @Test
    @DisplayName("DEC-4: a record is restored from the incident's row on the card")
    void aRecordIsRestoredFromTheCard() {
        try (BrowserlessShell shell = card(contestedIncident(), RECORD_GONE)) {
            shell.clickInRow("pair-incidents-tbody", 0, "Восстановить запись");

            assertThat(shell.requests())
                    .contains("/api/console/incidents/" + CONTESTED + "/restore-record");
        }
    }

    @Test
    @DisplayName("DEC-5: a pair is re-read from the card")
    void aPairIsRereadFromTheCard() {
        try (BrowserlessShell shell = card("", COMPARED)) {
            shell.click("pair-reread-button");

            assertThat(shell.requests()).contains("/api/console/pairs/" + PAIR + "/reread");
        }
    }

    @Test
    @DisplayName("DEC-7: the card shows each decision with its outcome and the outcome's reason")
    void theCardShowsTheOutcome() {
        try (BrowserlessShell shell = card(divergedIncident(), COMPARED, "[" + decision(
                DIVERGED, "TAKE_SIDE", "\"STALE\"", "\"ShownStateChanged\"") + "]")) {
            assertThat(shell.hidden("pair-decisions-table")).isFalse();
            assertThat(shell.rowText("pair-decisions-tbody", 0))
                    .contains("TAKE_SIDE").contains("STALE").contains("ShownStateChanged");
            assertThat(shell.rowText("pair-incidents-tbody", 0))
                    .as("the last decision stands beside the incident it was about (DEC-7)")
                    .contains("STALE");
        }
    }

    private static int liveReads(BrowserlessShell shell) {
        return (int) shell.requestPaths().stream().filter(path -> path.endsWith("/live")).count();
    }

    private static String divergedIncident() {
        return incident(DIVERGED, "BOTH_SIDES_DIVERGED",
                "{\"canonField\":\"title\",\"errorType\":\"NoMasterDeclared\"}");
    }

    private static String contestedIncident() {
        return incident(CONTESTED, "DELETE_CONTESTED", "{\"errorType\":\"SurvivorMoved\"}");
    }

    private static String incident(String id, String classifier, String fields) {
        return "{\"id\":\"" + id + "\",\"flowId\":\"" + FLOW + "\",\"selection\":\"task\","
                + "\"pairId\":\"" + PAIR + "\",\"side\":\"B\",\"externalIdA\":\"OWN-7\","
                + "\"externalIdB\":\"WI-7\",\"classifier\":\"" + classifier + "\","
                + "\"detail\":{\"classifier\":\"" + classifier + "\",\"fields\":" + fields
                + ",\"fingerprint\":\"fp\"},\"occurrences\":1,"
                + "\"firstSeenAt\":\"2026-09-06T10:00:00Z\",\"lastSeenAt\":\"2026-09-06T10:00:00Z\","
                + "\"open\":true,\"closedAt\":null,\"configVersion\":1,\"retryable\":true}";
    }

    static String decision(String incidentId, String action, String outcome, String reason) {
        return "{\"id\":\"ffffffff-ffff-ffff-ffff-ffffffffffff\",\"incidentId\":\"" + incidentId + "\","
                + "\"pairId\":\"" + PAIR + "\",\"flowId\":\"" + FLOW + "\",\"action\":\"" + action + "\","
                + "\"detail\":{},\"actor\":\"operator\",\"acceptedAt\":\"2026-09-07T12:06:00Z\","
                + "\"appliedAt\":\"2026-09-07T12:07:00Z\",\"outcome\":" + outcome
                + ",\"outcomeReason\":" + reason + "}";
    }

    private static BrowserlessShell card(String incidents, String live) {
        return card(incidents, live, "[]");
    }

    private static BrowserlessShell card(String incidents, String live, String decisions) {
        String card = "{\"pairId\":\"" + PAIR + "\",\"flowId\":\"" + FLOW + "\","
                + "\"selection\":\"task\",\"state\":\"NEEDS_ATTENTION\",\"deferredFrom\":null,"
                + "\"stateEnteredAt\":\"2026-09-06T10:00:00Z\",\"flowIsRunning\":false,"
                + "\"sideA\":{\"side\":\"A\",\"externalId\":\"OWN-7\",\"url\":null,\"urlAtIncident\":null},"
                + "\"sideB\":{\"side\":\"B\",\"externalId\":\"WI-7\",\"url\":null,\"urlAtIncident\":null},"
                + "\"snapshot\":{\"canonVersion\":1,\"fields\":{\"title\":\"веха\"},"
                + "\"linksWritten\":false,\"links\":null},"
                + "\"waits\":[],\"links\":[],\"attachments\":[],\"openIncidents\":[" + incidents + "],"
                + "\"closedIncidents\":0,\"skipReevaluation\":null,\"pendingReadings\":[],"
                + "\"addressesDeclared\":false,\"readAt\":\"2026-09-07T12:00:00Z\"}";
        BrowserlessShell shell = BrowserlessShell.served()
                .answering("GET", "/api/admin/flows", 200, "[]")
                .answering("GET", "/api/console/pairs?identifier=WI-7", 200, found())
                .answering("GET", "/api/console/pairs/" + PAIR + "/live", 200, live)
                .answering("GET", "/api/console/pairs/" + PAIR + "/decisions", 200, decisions)
                .answering("GET", "/api/console/pairs/" + PAIR, 200, card)
                .answering("POST", "/take-side", 202, ACCEPTED)
                .answering("POST", "/carry-deletion", 202, ACCEPTED)
                .answering("POST", "/restore-record", 202, ACCEPTED)
                .answering("POST", "/reread", 202, ACCEPTED)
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
