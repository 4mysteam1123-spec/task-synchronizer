package org.tasksyncronizer.ui;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The journal of destroyed values in the shell (OCC-1): a block on the pair card,
 * and a tab of the flow listing it by field.
 *
 * <p>Two display rules are pinned here because both fail silently: an
 * unconfirmed row shown as a destroyed value sends an operator to restore a
 * value nobody lost (CR-8.2), and a row whose pair is gone shown with a link
 * leads to "no such pair" exactly when the row is being looked for (CR-8.3).
 */
class ShellDiscardedValuesTest {

    private static final String FLOW = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
    private static final String PAIR = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb";
    private static final String GONE = "dddddddd-dddd-dddd-dddd-dddddddddddd";

    private static final String CARD = "{\"pairId\":\"" + PAIR + "\",\"flowId\":\"" + FLOW + "\","
            + "\"selection\":\"task\",\"state\":\"SYNCED\",\"deferredFrom\":null,"
            + "\"stateEnteredAt\":\"2026-09-06T10:00:00Z\",\"flowIsRunning\":true,"
            + "\"sideA\":{\"side\":\"A\",\"externalId\":\"OWN-7\",\"url\":null,\"urlAtIncident\":null},"
            + "\"sideB\":{\"side\":\"B\",\"externalId\":\"WI-7\",\"url\":null,\"urlAtIncident\":null},"
            + "\"snapshot\":{\"canonVersion\":1,\"fields\":{\"title\":\"веха\"},"
            + "\"linksWritten\":false,\"links\":null},"
            + "\"waits\":[],\"links\":[],\"attachments\":[],\"openIncidents\":[],"
            + "\"closedIncidents\":0,\"skipReevaluation\":null,\"pendingReadings\":[],"
            + "\"addressesDeclared\":false,\"readAt\":\"2026-09-07T12:00:00Z\"}";

    private static final String JOURNAL_OF_THE_PAIR = "["
            + "{\"pairId\":\"" + PAIR + "\",\"selection\":\"task\",\"canonField\":\"status\","
            + "\"at\":\"2026-09-07T11:00:00Z\",\"kind\":\"MASTER_RESOLUTION\",\"value\":\"in work\","
            + "\"confirmedAt\":null,\"pairExists\":true,\"confirmed\":false},"
            + "{\"pairId\":\"" + PAIR + "\",\"selection\":\"task\",\"canonField\":\"title\","
            + "\"at\":\"2026-09-07T10:00:00Z\",\"kind\":\"MASTER_RESOLUTION\",\"value\":\"старое\","
            + "\"confirmedAt\":\"2026-09-07T10:00:01Z\",\"pairExists\":true,\"confirmed\":true}]";

    private static final String JOURNAL_OF_THE_FLOW = "{\"flowId\":\"" + FLOW + "\","
            + "\"since\":\"2026-08-08T12:00:00Z\",\"totalRows\":2,\"truncated\":false,"
            + "\"fields\":[{\"canonField\":\"title\",\"rows\":2,\"entries\":["
            + "{\"pairId\":\"" + GONE + "\",\"selection\":\"task\",\"canonField\":\"title\","
            + "\"at\":\"2026-09-07T11:00:00Z\",\"kind\":\"MASTER_DELETION\",\"value\":\"удалено\","
            + "\"confirmedAt\":\"2026-09-07T11:00:01Z\",\"pairExists\":false,\"confirmed\":true},"
            + "{\"pairId\":\"" + PAIR + "\",\"selection\":\"task\",\"canonField\":\"title\","
            + "\"at\":\"2026-09-07T10:00:00Z\",\"kind\":\"MASTER_RESOLUTION\",\"value\":\"старое\","
            + "\"confirmedAt\":\"2026-09-07T10:00:01Z\",\"pairExists\":true,\"confirmed\":true}]}]}";

    @Test
    @DisplayName("OCC-1.1/OCC-1.2: the card's block names each row, and an unconfirmed one as a decision without a confirmed write")
    void theCardShowsThePairsJournal() {
        try (BrowserlessShell shell = card(JOURNAL_OF_THE_PAIR)) {
            assertThat(shell.rowCount("pair-discarded-tbody")).isEqualTo(2);
            assertThat(shell.rowText("pair-discarded-tbody", 0))
                    .contains("status").contains("in work")
                    .contains("решение без подтверждённой записи");
            assertThat(shell.rowText("pair-discarded-tbody", 1))
                    .contains("title").contains("старое")
                    .doesNotContain("без подтверждённой");
            assertThat(shell.hidden("pair-discarded-table")).isFalse();
        }
    }

    @Test
    @DisplayName("OCC-1.4: an empty journal is said in words, not shown as an empty table")
    void anEmptyJournalIsSaidInWords() {
        try (BrowserlessShell shell = card("[]")) {
            assertThat(shell.hidden("pair-discarded-table")).isTrue();
            assertThat(shell.text("pair-discarded-note"))
                    .contains("не уничтожила ни одного значения этой пары");
        }
    }

    @Test
    @DisplayName("OCC-1.3: the flow's list links a living pair and names one that is gone")
    void theFlowsListLinksALivingPairAndNamesAGoneOne() {
        try (BrowserlessShell shell = flowScreen()) {
            shell.click("tab-discarded");

            assertThat(shell.text("discarded-summary")).contains("title").contains("2");
            String gone = shell.rowText("discarded-tbody", 0);
            assertThat(gone).contains(GONE).contains("пары больше нет")
                    .doesNotContain("Карточка");
            assertThat(shell.rowText("discarded-tbody", 1)).contains("Карточка");

            shell.clickInRow("discarded-tbody", 1, "Карточка");

            assertThat(shell.requestPaths())
                    .anySatisfy(path -> assertThat(path).endsWith("/api/console/pairs/" + PAIR));
        }
    }

    private static BrowserlessShell card(String journal) {
        BrowserlessShell shell = BrowserlessShell.served()
                .answering("GET", "/api/admin/flows", 200, "[]")
                .answering("GET", "/api/console/pairs?identifier=WI-7", 200, found())
                .answering("GET", "/api/console/pairs/" + PAIR + "/discarded", 200, journal)
                .answering("GET", "/api/console/pairs/" + PAIR, 200, CARD)
                .loaded()
                .loggedIn();
        shell.type("pair-search-input", "WI-7");
        shell.click("pair-search-button");
        shell.clickInRow("pair-search-tbody", 0, "Карточка");
        return shell;
    }

    private static BrowserlessShell flowScreen() {
        BrowserlessShell shell = BrowserlessShell.served()
                .answering("GET", "/api/admin/flows", 200, "[" + summary() + "]")
                .answering("GET", "/api/admin/flows/" + FLOW, 200, summary())
                .answering("GET", "/api/admin/flows/" + FLOW + "/configuration", 200, "{}",
                        "X-Flow-Config-Version", "1")
                .answering("GET", "/api/admin/flows/" + FLOW + "/configuration/revisions", 200, "[]")
                .answering("GET", "/api/console/flows/" + FLOW + "/discarded", 200, JOURNAL_OF_THE_FLOW)
                .answering("GET", "/api/console/pairs/" + PAIR + "/discarded", 200, "[]")
                .answering("GET", "/api/console/pairs/" + PAIR, 200, CARD)
                .loaded()
                .loggedIn();
        shell.clickInRow("flows-tbody", 0, "Открыть");
        return shell;
    }

    private static String found() {
        return "{\"identifier\":\"WI-7\",\"total\":1,\"pairs\":[{\"pairId\":\"" + PAIR + "\","
                + "\"flowId\":\"" + FLOW + "\",\"selection\":\"task\",\"matchedSides\":[\"B\"],"
                + "\"externalIdA\":\"OWN-7\",\"externalIdB\":\"WI-7\",\"state\":\"SYNCED\"}],"
                + "\"incidents\":[],\"searchedIn\":[\"PAIRS_OF_EVERY_FLOW\"],\"limitations\":[],"
                + "\"readAt\":\"2026-09-07T12:00:00Z\"}";
    }

    private static String summary() {
        return "{\"flowId\":\"" + FLOW + "\",\"desiredState\":\"STOPPED\",\"configured\":true,"
                + "\"configVersion\":1,\"schedule\":[]}";
    }
}
