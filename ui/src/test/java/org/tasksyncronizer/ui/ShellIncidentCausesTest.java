package org.tasksyncronizer.ui;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Сводка открытых инцидентов по причинам на вкладке инцидентов (UI-25) и
 * сужение списка до одной причины (UI-18).
 *
 * <p>Правило оболочки здесь одно, и оно запретительное: <b>ни одного числа
 * сводки оболочка не вычисляет</b> — ни итога классификатора из строк причин,
 * ни раскладки причин по классификаторам, ни сверки сводки со списком. Каждое
 * такое вычисление — вторая, более тихая версия того, что считает база (N8,
 * D135), и расходится она не при правке, а на первом потоке, где пара задета
 * двумя причинами одного классификатора. Поэтому сцена нарочно отдаёт итог,
 * не равный сумме строк, и строку сводки, чьё число пар не совпадает с числом
 * строк списка.
 */
class ShellIncidentCausesTest {

    private static final String FLOW = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
    private static final String CAUSES_PATH = "/api/console/flows/" + FLOW + "/causes";
    private static final String INCIDENTS_PATH = "/api/console/flows/" + FLOW + "/incidents";

    /** Строки сводки в порядке ответа: итог, его причины, следующий итог… */
    private static final int DENIED_CAUSE_ROW = 1;
    private static final int BLOCKER_CAUSE_ROW = 3;
    private static final int MINOR_CAUSE_ROW = 5;
    private static final int PRIORITY_CAUSE_ROW = 7;

    /** Ячейка «Пар» строки причины. */
    private static final int PAIRS_COLUMN = 2;

    /** Ячейка «Что это значит» строки итога: классификатор, числа, надпись. */
    private static final int TOTAL_NOTE_COLUMN = 2;

    @Test
    @DisplayName("UI-25.1: итог классификатора — число из ответа, а не сумма строк причин")
    void theClassifierTotalIsTheNumberAnsweredRatherThanTheSumOfItsRows() {
        try (BrowserlessShell shell = openedIncidents(causes("2"))) {
            assertThat(shell.rowCount("incident-causes-tbody")).isEqualTo(8);
            assertThat(shell.rowText("incident-causes-tbody", 2))
                    .as("пара, задетая двумя причинами одного классификатора, в сумме строк"
                            + " сосчиталась бы дважды — итог посчитан базой")
                    .contains("VALUE_NOT_MAPPED")
                    .contains("812")
                    .contains("3")
                    .doesNotContain("900");
            assertThat(shell.rowText("incident-causes-tbody", BLOCKER_CAUSE_ROW)).contains("500");
            assertThat(shell.rowText("incident-causes-tbody", 0))
                    .as("порядок — порядок ответа: уровень потока первым")
                    .contains("PERMISSION_DENIED");
            assertThat(shell.text("incident-causes-completeness"))
                    .as("молчание о полноте читается как полнота (UI-18)")
                    .contains("все открытые причины потока");
        }
    }

    @Test
    @DisplayName("UI-26.1: «ждут перечитывания» и «сработали снова» — числа из ответа, ни одного своего")
    void theDecisionNumbersAreTheAnswersOwn() {
        try (BrowserlessShell shell = openedIncidents(decided("2", "13", "8", "5"))) {
            assertThat(shell.rowText("incident-causes-tbody", 1))
                    .contains("13 из 2")
                    .contains("ждут перечитывания: 8")
                    .contains("сработали снова после решения: 5");
            assertThat(shell.text("incident-causes-decision-caveat"))
                    .as("молчание вернёт ровно то чтение, которое прогон измерил ложным: «применено — значит,"
                            + " подействовало»")
                    .contains("ни одна не ждёт перечитывания")
                    .contains("жива");
        }
    }

    @Test
    @DisplayName("UI-26.1: числа не сводятся друг к другу — ответ, где их сумма не равна числу пар, показан как есть")
    void theDecisionNumbersAreNotReconciledWithThePairs() {
        try (BrowserlessShell shell = openedIncidents(decided("2", "913", "400", "100"))) {
            assertThat(shell.rowText("incident-causes-tbody", 1))
                    .contains("913 из 2")
                    .contains("ждут перечитывания: 400")
                    .contains("сработали снова после решения: 100")
                    .as("413 = 913 − 400 − 100 было бы третьим числом, выведенным оболочкой")
                    .doesNotContain("413");
        }
    }

    @Test
    @DisplayName("UI-26.2: решения не было — сказано словами, а не нулём сработавших снова")
    void noDecisionIsSaidInWords() {
        try (BrowserlessShell shell = openedIncidents(causes("2"))) {
            assertThat(shell.rowText("incident-causes-tbody", BLOCKER_CAUSE_ROW))
                    .contains("решения не было")
                    .doesNotContain("сработали снова после решения: 0");
        }
    }

    @Test
    @DisplayName("UI-25.2: переход из сводки сужает список до причины, сбрасывает уровень и выборку и не спрашивает поверхность")
    void aCauseRowNarrowsTheListWithoutAskingTheSurface() {
        try (BrowserlessShell shell = openedIncidents(causes("2"))) {
            shell.choose("incidents-filter-level", "PAIR");
            shell.choose("incidents-filter-selection", "products");
            int settled = shell.requestPaths().size();

            shell.clickInRow("incident-causes-tbody", BLOCKER_CAUSE_ROW, "К строкам");

            assertThat(shell.requestPaths())
                    .as("список уже приехал; переход — фильтр над ним (UI-18.2)")
                    .hasSize(settled);
            assertThat(shell.rowCount("incidents-tbody"))
                    .as("обе строки причины — и та, что из другой выборки: сводка считает"
                            + " причину по всему потоку")
                    .isEqualTo(2);
            assertThat(shell.value("incidents-filter-level")).isEmpty();
            assertThat(shell.value("incidents-filter-selection")).isEmpty();
            assertThat(shell.value("incidents-filter-cause")).isEqualTo("VALUE_NOT_MAPPED");
            assertThat(shell.text("incidents-shown")).contains("Показано 2 из 5");
            assertThat(shell.hidden("incidents-filter-one-cause"))
                    .as("действующее условие видно, иначе суженный список читается как весь")
                    .isFalse();
            assertThat(shell.text("incidents-filter-one-cause-label"))
                    .contains("VALUE_NOT_MAPPED")
                    .contains("Blocker");
        }
    }

    @Test
    @DisplayName("UI-25.3: расхождение названо полем и сказано, что оно ждёт человека, — и ни одной пометки в документе")
    void aDivergenceIsNamedByItsFieldAndMarksNothingInTheDocument() {
        try (BrowserlessShell shell = openedIncidents(causes("2"))) {
            assertThat(shell.rowText("incident-causes-tbody", PRIORITY_CAUSE_ROW))
                    .contains("BOTH_SIDES_DIVERGED")
                    .contains("priority")
                    .contains("не разрешается")
                    .contains("маппинг");
            assertThat(shell.markers())
                    .as("подсказка, а не вердикт о документе (UI-20, D133)")
                    .isEqualTo("[]");
        }
    }

    @Test
    @DisplayName("UI-25.4: «Обновить» перечитывает и сводку, и список, а таймер не перерисовывает ни то, ни другое")
    void refreshRereadsBothAndTheTimerRedrawsNeither() {
        try (BrowserlessShell shell = openedIncidents(causes("2"))) {
            int settled = shell.requestPaths().size();

            shell.click("refresh-incidents-button");

            List<String> refreshed = shell.requestPaths().subList(settled, shell.requestPaths().size());
            assertThat(refreshed).anySatisfy(path -> assertThat(path).endsWith(INCIDENTS_PATH));
            assertThat(refreshed).anySatisfy(path -> assertThat(path).endsWith(CAUSES_PATH));

            shell.answeringInstead("GET", CAUSES_PATH, 200, emptyCauses());
            int beforeTick = shell.requestPaths().size();
            shell.tick();

            assertThat(shell.requestPaths().subList(beforeTick, shell.requestPaths().size()))
                    .as("сводка несёт переходы, по которым нажимают (UI-8)")
                    .noneSatisfy(path -> assertThat(path).endsWith(CAUSES_PATH));
            assertThat(shell.rowCount("incident-causes-tbody")).isEqualTo(8);
        }
    }

    @Test
    @DisplayName("UI-25.5: причины в прочитанном списке нет — сказано словами, а числа сводки и списка не сверяются")
    void aCauseAbsentFromTheListIsSaidInWordsAndNothingIsReconciled() {
        try (BrowserlessShell shell = openedIncidents(causes("2"))) {
            List<String> classesBefore = shell.classesIn("incident-causes-tbody");

            shell.clickInRow("incident-causes-tbody", BLOCKER_CAUSE_ROW, "К строкам");

            assertThat(shell.hidden("incidents-cause-empty")).isTrue();
            assertThat(shell.classesIn("incident-causes-tbody"))
                    .as("500 пар в сводке против двух строк списка — два чтения, а не"
                            + " расхождение: сверка была бы вторым подсчётом")
                    .isEqualTo(classesBefore);

            shell.clickInRow("incident-causes-tbody", MINOR_CAUSE_ROW, "К строкам");

            assertThat(shell.rowCount("incidents-tbody")).isZero();
            assertThat(shell.hidden("incidents-cause-empty"))
                    .as("пустой список без слов читается как отказ перехода")
                    .isFalse();
            assertThat(shell.text("incidents-cause-empty"))
                    .contains("Строк этой причины в прочитанном списке нет")
                    .contains("Обновить");
            assertThat(shell.text("incident-causes-caveat")).contains("два чтения");
        }
    }

    @Test
    @DisplayName("UI-25.8: пусто из-за условий, выставленных оператором после перехода, — не «причина закрылась»")
    void anEmptyListTheOperatorsOwnFiltersProducedIsNotReadAsAClosedCause() {
        try (BrowserlessShell shell = openedIncidents(causes("2"))) {
            shell.clickInRow("incident-causes-tbody", BLOCKER_CAUSE_ROW, "К строкам");

            shell.choose("incidents-filter-level", "FLOW");

            assertThat(shell.rowCount("incidents-tbody")).isZero();
            assertThat(shell.hidden("incidents-cause-empty"))
                    .as("«Обновить» этот список не изменит: пусто из-за условия оператора")
                    .isTrue();
            assertThat(shell.text("incidents-shown")).contains("Показано 0 из 5");

            shell.choose("incidents-filter-level", "");

            assertThat(shell.rowCount("incidents-tbody"))
                    .as("условие «одна причина» уровнем и выборкой не снимается — они его уточняют")
                    .isEqualTo(2);
        }
    }

    @Test
    @DisplayName("UI-25.6: причина уровня потока при объявленном пороге подписана, названа останавливающей и окрашена")
    void aFlowLevelCauseUnderADeclaredThresholdIsLabelledAndColoured() {
        try (BrowserlessShell shell = openedIncidents(flowLevelOnly("2"))) {
            assertThat(shell.rowText("incident-causes-tbody", DENIED_CAUSE_ROW))
                    .contains("уровень потока")
                    .contains("останавливает поток при любом числе пар")
                    .as("не «0 пар против порога» — молчание читается как «безопасно»")
                    .doesNotContain("0 из 2");
            assertThat(shell.classesInCell("incident-causes-tbody", DENIED_CAUSE_ROW, PAIRS_COLUMN))
                    .contains("signal-attention");
        }
    }

    @Test
    @DisplayName("UI-25.7: инцидент уровня потока под строкой причины уровня пары назван и окрашен итогом классификатора")
    void aFlowLevelIncidentUnderAPairLevelCauseIsSaidAndColouredOnItsClassifierTotal() {
        try (BrowserlessShell shell = openedIncidents(oneDetailOnBothLevels("2"))) {
            assertThat(shell.rowText("incident-causes-tbody", 0))
                    .as("строка причины пришла уровнем пары и говорит «1 из 2»; что поток"
                            + " остановлен, может сказать только итог (OPS-23.9, OPS-11.3)")
                    .contains("инцидентов уровня потока: 1")
                    .contains("останавливает поток при любом числе пар");
            assertThat(shell.classesInCell("incident-causes-tbody", 0, TOTAL_NOTE_COLUMN))
                    .contains("signal-attention");
            assertThat(shell.rowText("incident-causes-tbody", 1)).contains("1 из 2");
            assertThat(shell.classesInCell("incident-causes-tbody", 1, PAIRS_COLUMN))
                    .as("число пар причины до порога не дошло — окрашивать его неверно")
                    .doesNotContain("signal-attention");
        }
    }

    @Test
    @DisplayName("UI-25.7: без порога тот же итог говорит, что поток не останавливается, и не окрашен")
    void withoutAThresholdTheSameTotalSaysTheFlowIsNotStoppedAndIsNotColoured() {
        try (BrowserlessShell shell = openedIncidents(oneDetailOnBothLevels("null"))) {
            assertThat(shell.rowText("incident-causes-tbody", 0))
                    .contains("инцидентов уровня потока: 1")
                    .contains("не объявлен")
                    .contains("не останавливает");
            assertThat(shell.classesIn("incident-causes-tbody")).doesNotContain("signal-attention");
        }
    }

    @Test
    @DisplayName("UI-25.6: без порога причина уровня потока поток не останавливает, и не окрашено ничего")
    void withoutAThresholdAFlowLevelCauseStopsNothingAndNothingIsColoured() {
        try (BrowserlessShell shell = openedIncidents(causes("null"))) {
            assertThat(shell.rowText("incident-causes-tbody", DENIED_CAUSE_ROW))
                    .contains("уровень потока")
                    .contains("порог не объявлен")
                    .contains("не останавливается");
            assertThat(shell.rowText("incident-causes-tbody", BLOCKER_CAUSE_ROW))
                    .as("и у причины уровня пары сказано словами, а не пустым местом (OPS-20.2)")
                    .contains("порог не объявлен");
            assertThat(shell.classesIn("incident-causes-tbody")).doesNotContain("signal-attention");
        }
    }

    @Test
    @DisplayName("UI-21: число пар причины уровня пары окрашено, когда дошло до порога")
    void aPairLevelCauseIsColouredWhenItReachesTheThreshold() {
        try (BrowserlessShell shell = openedIncidents(causes("2"))) {
            assertThat(shell.classesInCell("incident-causes-tbody", BLOCKER_CAUSE_ROW, PAIRS_COLUMN))
                    .as("500 пар против порога 2")
                    .contains("signal-attention");
            assertThat(shell.classesInCell("incident-causes-tbody", PRIORITY_CAUSE_ROW, PAIRS_COLUMN))
                    .as("одна пара против порога 2")
                    .doesNotContain("signal-attention");
        }
        try (BrowserlessShell shell = openedIncidents(causes("500"))) {
            assertThat(shell.classesInCell("incident-causes-tbody", BLOCKER_CAUSE_ROW, PAIRS_COLUMN))
                    .as("нестрогое сравнение, как у строки здоровья: цвет — о пороге, до которого дошли")
                    .contains("signal-attention");
        }
    }

    @Test
    @DisplayName("UI-21: число пар причины уровня пары, не дошедшее до порога, не окрашено")
    void aPairLevelCauseBelowTheThresholdIsNotColoured() {
        try (BrowserlessShell shell = openedIncidents(causes("600"))) {
            assertThat(shell.rowText("incident-causes-tbody", BLOCKER_CAUSE_ROW)).contains("500 из 600");
            assertThat(shell.classesInCell("incident-causes-tbody", BLOCKER_CAUSE_ROW, PAIRS_COLUMN))
                    .doesNotContain("signal-attention");
            assertThat(shell.classesInCell("incident-causes-tbody", DENIED_CAUSE_ROW, PAIRS_COLUMN))
                    .as("причина уровня потока при объявленном пороге окрашена при любом его значении")
                    .contains("signal-attention");
        }
    }

    @Test
    @DisplayName("UI-18.3: снятие условия «одна причина» возвращает список к остальным фильтрам без запроса")
    void clearingTheOneCauseConditionReturnsToTheOtherFilters() {
        try (BrowserlessShell shell = openedIncidents(causes("2"))) {
            shell.clickInRow("incident-causes-tbody", BLOCKER_CAUSE_ROW, "К строкам");
            int settled = shell.requestPaths().size();

            shell.click("incidents-filter-one-cause-clear");

            assertThat(shell.requestPaths()).hasSize(settled);
            assertThat(shell.hidden("incidents-filter-one-cause")).isTrue();
            assertThat(shell.rowCount("incidents-tbody"))
                    .as("фильтр классификатора, выставленный переходом, остаётся")
                    .isEqualTo(3);
            assertThat(shell.text("incidents-shown")).contains("Показано 3 из 5");
        }
    }

    @Test
    @DisplayName("UI-18: выбор другого классификатора снимает условие «одна причина», а не даёт пустой список")
    void choosingAnotherClassifierClearsTheOneCauseCondition() {
        try (BrowserlessShell shell = openedIncidents(causes("2"))) {
            shell.clickInRow("incident-causes-tbody", BLOCKER_CAUSE_ROW, "К строкам");

            shell.choose("incidents-filter-cause", "BOTH_SIDES_DIVERGED");

            assertThat(shell.hidden("incidents-filter-one-cause")).isTrue();
            assertThat(shell.rowCount("incidents-tbody")).isEqualTo(1);
        }
    }

    @Test
    @DisplayName("UI-18: «Обновить» условие «одна причина» не снимает")
    void refreshKeepsTheOneCauseCondition() {
        try (BrowserlessShell shell = openedIncidents(causes("2"))) {
            shell.clickInRow("incident-causes-tbody", BLOCKER_CAUSE_ROW, "К строкам");

            shell.click("refresh-incidents-button");

            assertThat(shell.hidden("incidents-filter-one-cause"))
                    .as("молча снятый фильтр показал бы весь список под заголовком причины")
                    .isFalse();
            assertThat(shell.rowCount("incidents-tbody")).isEqualTo(2);
        }
    }

    @Test
    @DisplayName("Отказ сводки показан на её месте, а список работает как прежде")
    void aRefusedSummaryIsShownInItsPlaceAndTheListStillWorks() {
        try (BrowserlessShell shell = openedIncidents(causes("2"))) {
            shell.answeringInstead("GET", CAUSES_PATH, 404, "{\"reason\":\"UNKNOWN_FLOW\"}");

            shell.click("refresh-incidents-button");

            assertThat(shell.hidden("incident-causes-error")).isFalse();
            assertThat(shell.text("incident-causes-error")).contains("UNKNOWN_FLOW");
            assertThat(shell.rowCount("incident-causes-tbody"))
                    .as("сводка, которую не удалось перечитать, не остаётся стоять как свежая")
                    .isZero();
            assertThat(shell.rowCount("incidents-tbody")).isEqualTo(5);
            assertThat(shell.hidden("incidents-error")).isTrue();
        }
    }

    @Test
    @DisplayName("UI-18.4: отказ списка показан на его месте, сводка работает, и её переходы и фильтры не ломаются")
    void aRefusedListIsShownInItsPlaceAndTheSummaryStillWorks() {
        try (BrowserlessShell shell = openedIncidents(causes("2"))) {
            shell.answeringInstead("GET", INCIDENTS_PATH, 500, "{\"reason\":\"INTERNAL_ERROR\"}");

            shell.click("refresh-incidents-button");

            assertThat(shell.hidden("incidents-error")).isFalse();
            assertThat(shell.text("incidents-error")).contains("INTERNAL_ERROR");
            assertThat(shell.rowCount("incidents-tbody"))
                    .as("список, который не удалось перечитать, не остаётся стоять как свежий")
                    .isZero();
            assertThat(shell.text("incidents-shown"))
                    .as("не прочитан — не «пуст»: «показано 0 из 0» читается как «открытого нет»")
                    .doesNotContain("Показано");
            assertThat(shell.rowCount("incident-causes-tbody")).isEqualTo(8);
            assertThat(shell.hidden("incident-causes-error")).isTrue();

            shell.clickInRow("incident-causes-tbody", BLOCKER_CAUSE_ROW, "К строкам");
            shell.choose("incidents-filter-level", "PAIR");

            assertThat(shell.rowCount("incidents-tbody")).isZero();
            assertThat(shell.text("incidents-shown")).doesNotContain("Показано");
            assertThat(shell.hidden("incidents-cause-empty"))
                    .as("«строк этой причины в прочитанном списке нет» — о списке, который не прочитан")
                    .isTrue();
        }
    }

    @Test
    @DisplayName("UI-18.4: отказ списка с пустым телом при открытии потока — не «открытого нет» и не строки прежнего открытия")
    void aListRefusedWithAnEmptyBodyOnOpeningIsNeitherNothingOpenNorThePreviousRows() {
        try (BrowserlessShell shell = openedIncidents(causes("2"))) {
            shell.answeringInstead("GET", INCIDENTS_PATH, 401, "");
            shell.click("nav-health");
            shell.clickInRow("health-tbody", 0, "Открыть");
            shell.click("tab-incidents");

            assertThat(shell.hidden("incidents-error")).isFalse();
            assertThat(shell.text("incidents-shown")).doesNotContain("Показано");

            shell.clickInRow("incident-causes-tbody", BLOCKER_CAUSE_ROW, "К строкам");

            assertThat(shell.rowCount("incidents-tbody"))
                    .as("строки, прочитанные при прошлом открытии, — не ответ этого открытия;"
                            + " у другого потока они были бы чужими")
                    .isZero();
        }
    }

    @Test
    @DisplayName("UI-22: в сводке машинным набраны классификатор и деталь, а числа и надписи — нет")
    void theSummaryMarksTheClassifierAndTheDetailAsMachineValues() {
        try (BrowserlessShell shell = openedIncidents(causes("2"))) {
            assertThat(shell.monoTextsIn("incident-causes-tbody"))
                    .contains("VALUE_NOT_MAPPED", "canonField=priority")
                    .noneMatch(text -> text.contains("не разрешается"))
                    .noneMatch(text -> text.contains("812"));
        }
    }

    @Test
    @DisplayName("UI-21, design Р9: окраска сводки и строки здоровья — одно выражение правила")
    void theSummaryAndTheHealthRowColourByOneExpressionOfTheRule() {
        String source = BrowserlessShell.shellSource("app.js");

        Matcher comparisons = Pattern.compile(">=\\s*[\\w.]*[tT]hreshold").matcher(source);
        int count = 0;
        while (comparisons.find()) {
            count++;
        }
        assertThat(count)
                .as("два выражения одного правила разошлись бы при первой правке одного из них")
                .isEqualTo(1);
        assertThat(source)
                .contains("reachesThreshold(row.worstCausePairs, row.thresholdPairsPerCause)")
                .contains("reachesThreshold(cause.pairs, summary.threshold)");
    }

    // ------------------------------------------------------------------ сцена

    @Test
    @DisplayName("DEC-7, OPS-8.6: the last decision on an incident stands beside its row, with its outcome")
    void theLastDecisionStandsBesideItsIncident() {
        String stale = "[{\"id\":\"ffffffff-ffff-ffff-ffff-ffffffffffff\","
                + "\"incidentId\":\"44444444-4444-4444-4444-444444444444\","
                + "\"pairId\":\"cccccccc-cccc-cccc-cccc-000000000001\",\"flowId\":\"" + FLOW + "\","
                + "\"action\":\"TAKE_SIDE\",\"detail\":{},\"actor\":\"operator\","
                + "\"acceptedAt\":\"2026-09-07T12:06:00Z\",\"appliedAt\":\"2026-09-07T12:07:00Z\","
                + "\"outcome\":\"STALE\",\"outcomeReason\":\"ShownStateChanged\"}]";
        try (BrowserlessShell shell = openedIncidents(causes("2"), stale)) {
            String divergence = null;
            for (int row = 0; row < shell.rowCount("incidents-tbody"); row++) {
                if (shell.rowText("incidents-tbody", row).contains("BOTH_SIDES_DIVERGED")) {
                    divergence = shell.rowText("incidents-tbody", row);
                }
            }
            assertThat(divergence)
                    .as("silence reads as «it did not work, press again» — and pressing again on a"
                            + " stale decision destroys an edit nobody was shown (DEC-6)")
                    .contains("TAKE_SIDE").contains("STALE").contains("ShownStateChanged");
        }
    }

    private static BrowserlessShell openedIncidents(String causes) {
        return openedIncidents(causes, "[]");
    }

    private static BrowserlessShell openedIncidents(String causes, String latestDecisions) {
        BrowserlessShell shell = BrowserlessShell.served()
                .answering("GET", "/latest-decisions", 200, latestDecisions)
                .answering("GET", "/api/console/health", 200, "[" + health() + "]")
                .answering("GET", "/api/admin/flows", 200, "[" + summary() + "]")
                .answering("GET", "/api/admin/flows/" + FLOW, 200, summary())
                .answering("GET", "/api/admin/flows/" + FLOW + "/configuration", 200, DOCUMENT,
                        "X-Flow-Config-Version", "7")
                .answering("GET", INCIDENTS_PATH, 200, INCIDENTS)
                .answering("GET", CAUSES_PATH, 200, causes)
                .loaded()
                .loggedIn();
        shell.clickInRow("health-tbody", 0, "Открыть");
        shell.click("tab-incidents");
        return shell;
    }

    private static final String DOCUMENT = """
            {"sides":{"A":{"connector":"sferaTasks","own":true},"B":{"connector":"msTfs"}},\
"selections":{"products":{},"defects":{}}}""";

    private static final String INCIDENTS = "["
            + incident("11111111-1111-1111-1111-111111111111", "VALUE_NOT_MAPPED",
                    "\"cccccccc-cccc-cccc-cccc-000000000001\"", "products", "fp-blocker",
                    "{\"value\":\"Blocker\",\"canonField\":\"priority\"}")
            + "," + incident("22222222-2222-2222-2222-222222222222", "VALUE_NOT_MAPPED",
                    "\"cccccccc-cccc-cccc-cccc-000000000002\"", "defects", "fp-blocker",
                    "{\"value\":\"Blocker\",\"canonField\":\"priority\"}")
            + "," + incident("33333333-3333-3333-3333-333333333333", "VALUE_NOT_MAPPED",
                    "\"cccccccc-cccc-cccc-cccc-000000000003\"", "products", "fp-trivial",
                    "{\"value\":\"Trivial\",\"canonField\":\"priority\"}")
            + "," + incident("44444444-4444-4444-4444-444444444444", "BOTH_SIDES_DIVERGED",
                    "\"cccccccc-cccc-cccc-cccc-000000000001\"", "products", "fp-priority",
                    "{\"canonField\":\"priority\"}")
            + "," + incident("55555555-5555-5555-5555-555555555555", "PERMISSION_DENIED",
                    "null", "products", "fp-denied", "{\"statusCode\":\"403\"}")
            + "]";

    private static String incident(
            String id, String classifier, String pairId, String selection, String fingerprint,
            String fields) {

        return "{\"id\":\"" + id + "\",\"flowId\":\"" + FLOW + "\",\"selection\":\"" + selection + "\""
                + ",\"pairId\":" + pairId
                + ",\"side\":\"A\",\"externalIdA\":\"OWN-7\",\"externalIdB\":\"WI-1\""
                + ",\"classifier\":\"" + classifier + "\""
                + ",\"detail\":{\"classifier\":\"" + classifier + "\",\"fields\":" + fields
                + ",\"fingerprint\":\"" + fingerprint + "\"}"
                + ",\"occurrences\":2,\"firstSeenAt\":\"2026-09-07T10:00:00Z\""
                + ",\"lastSeenAt\":\"2026-09-07T12:00:00Z\",\"open\":true,\"closedAt\":null"
                + ",\"configVersion\":7}";
    }

    /**
     * Итог {@code VALUE_NOT_MAPPED} — 812, а строки его причин — 500, 300 и
     * 100: сумма, 900, на экране появиться не должна.
     */
    private static String causes(String threshold) {
        return "{\"flowId\":\"" + FLOW + "\",\"threshold\":" + threshold + ",\"classifiers\":["
                + total("PERMISSION_DENIED", 0, 1, 1,
                        cause("PERMISSION_DENIED", "fp-denied", "{\"statusCode\":\"403\"}", 0, "FLOW"))
                + "," + total("VALUE_NOT_MAPPED", 812, 3, 0,
                        cause("VALUE_NOT_MAPPED", "fp-blocker",
                                "{\"value\":\"Blocker\",\"canonField\":\"priority\"}", 500, "PAIR")
                                + "," + cause("VALUE_NOT_MAPPED", "fp-trivial",
                                "{\"value\":\"Trivial\",\"canonField\":\"priority\"}", 300, "PAIR")
                                + "," + cause("VALUE_NOT_MAPPED", "fp-minor",
                                "{\"value\":\"Minor\",\"canonField\":\"priority\"}", 100, "PAIR"))
                + "," + total("BOTH_SIDES_DIVERGED", 1, 1, 0,
                        cause("BOTH_SIDES_DIVERGED", "fp-priority", "{\"canonField\":\"priority\"}", 1,
                                "PAIR"))
                + "]}";
    }

    /** Одна причина уровня пары, по которой решение применено. */
    private static String decided(String threshold, String pairs, String owed, String refired) {
        return "{\"flowId\":\"" + FLOW + "\",\"threshold\":" + threshold + ",\"classifiers\":["
                + total("VALUE_NOT_MAPPED", Long.parseLong(pairs), 1, 0,
                        cause("VALUE_NOT_MAPPED", "fp-blocker",
                                "{\"value\":\"Blocker\",\"canonField\":\"priority\"}",
                                Long.parseLong(pairs), "PAIR", owed, refired))
                + "]}";
    }

    private static String flowLevelOnly(String threshold) {
        return "{\"flowId\":\"" + FLOW + "\",\"threshold\":" + threshold + ",\"classifiers\":["
                + total("PERMISSION_DENIED", 0, 1, 1,
                        cause("PERMISSION_DENIED", "fp-denied", "{\"statusCode\":\"403\"}", 0, "FLOW"))
                + "]}";
    }

    /**
     * OPS-23.9: одна деталь открыта и на паре, и на уровне потока — одна строка
     * уровня пары, а инцидент уровня потока назван только итогом.
     */
    private static String oneDetailOnBothLevels(String threshold) {
        return "{\"flowId\":\"" + FLOW + "\",\"threshold\":" + threshold + ",\"classifiers\":["
                + total("PERMISSION_DENIED", 1, 1, 1,
                        cause("PERMISSION_DENIED", "fp-denied", "{\"statusCode\":\"403\"}", 1, "PAIR"))
                + "]}";
    }

    private static String emptyCauses() {
        return "{\"flowId\":\"" + FLOW + "\",\"threshold\":2,\"classifiers\":[]}";
    }

    private static String total(String classifier, long pairs, long causes, long flowLevel, String rows) {
        return "{\"classifier\":\"" + classifier + "\",\"pairs\":" + pairs + ",\"causes\":" + causes
                + ",\"flowLevelIncidents\":" + flowLevel + ",\"rows\":[" + rows + "]}";
    }

    private static String cause(String classifier, String fingerprint, String fields, long pairs, String level) {
        return cause(classifier, fingerprint, fields, pairs, level, "0", "null");
    }

    private static String cause(
            String classifier, String fingerprint, String fields, long pairs, String level,
            String rereadOwed, String refired) {
        return "{\"classifier\":\"" + classifier + "\""
                + ",\"pairsRereadOwed\":" + rereadOwed + ",\"pairsRefiredAfterDecision\":" + refired
                + ",\"detail\":{\"classifier\":\"" + classifier + "\",\"fields\":" + fields
                + ",\"fingerprint\":\"" + fingerprint + "\"}"
                + ",\"pairs\":" + pairs + ",\"occurrences\":" + (pairs + 1)
                + ",\"firstSeenAt\":\"2026-09-07T10:00:00Z\",\"lastSeenAt\":\"2026-09-07T12:00:00Z\""
                + ",\"level\":\"" + level + "\"}";
    }

    private static String health() {
        return "{\"flowId\":\"" + FLOW + "\",\"name\":\"Продукты\""
                + ",\"sideConnectors\":[\"sferaTasks\",\"msTfs\"],\"selectionKeys\":[\"products\",\"defects\"]"
                + ",\"desiredState\":\"STOPPED\",\"configVersion\":7"
                + ",\"incidentsOpen\":5,\"incidentsOpenFlowLevel\":1,\"causesOpen\":5"
                + ",\"worstCausePairs\":500,\"thresholdPairsPerCause\":2"
                + ",\"decisionsPending\":0,\"pairs\":900"
                + ",\"pairsByState\":{\"PENDING\":0,\"SYNCED\":0,\"SKIPPED\":0,\"DEFERRED\":0,"
                + "\"ERROR\":0,\"NEEDS_ATTENTION\":900,\"DELETED\":0}"
                + ",\"recordsRead\":900,\"recordsWritten\":900"
                + ",\"sidesDrained\":2,\"sidesWithProgress\":2"
                + ",\"oldestWatermark\":null,\"lastPolledAt\":null,\"stoppedByPlatform\":false}";
    }

    private static String summary() {
        return "{\"flowId\":\"" + FLOW + "\",\"name\":\"Продукты\",\"desiredState\":\"STOPPED\""
                + ",\"configured\":true,\"configVersion\":7,\"schedule\":[]}";
    }
}
