package org.tasksyncronizer.ui;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Панель пробного прогона рядом с редактором (UI-14).
 *
 * <p>Третья собственная механика оболочки — после переформатирования с
 * сохранением порядка ключей и обратного хода карты мест, — и, как и они, она
 * обязана иметь свой тест: дефекты здесь того же класса, что нашлись в тех
 * двух. Прогон, посчитанный по <em>сохранённому</em> документу вместо текста в
 * редакторе, отвечал бы уверенно и про другой документ; строка, переводящая не
 * туда, вела бы аналитика к чужой записи маппинга; маркер, поставленный
 * панелью, был бы вторым вердиктом о документе — и ни одно из трёх не видно ни
 * в одном журнале.
 */
class ShellDryRunTest {

    private static final String FLOW = "11111111-1111-1111-1111-111111111111";

    /**
     * Хранимый документ и текст в редакторе намеренно расходятся в тестах ниже:
     * это единственный способ увидеть, по чему на самом деле считается прогон.
     */
    private static final String STORED_DOCUMENT = """
            {"sides":{"A":{"connector":"sferaTasks","own":true},"B":{"connector":"msTfs"}},\
"selections":{"milestone":{"mappings":{\
"A":{"canonFields":{"title":{"kind":"scalar"}},"read":{},"write":{"title":"name"}},\
"B":{"canonFields":{"title":{"kind":"scalar"}},\
"read":{"title":[{"when":"a = 'b'","nativeField":"EpicName"},{"nativeField":"System.Title"}]},\
"write":{}}}}}}""";

    private static final String REPORT = """
            {"selection":"milestone","side":"B","direction":"TO_OWN",
             "record":{"System.Title":"Веха 1","apiToken":"s3cr3t"},
             "canon":[{"canonField":"title","kind":"SCALAR","nativeFields":["System.Title"],
                       "value":"Веха 1","status":"VALUE","detail":null,
                       "pointer":"/selections/milestone/mappings/B/read/title/1",
                       "provenance":[],"marks":[]}],
             "create":[{"canonField":"title","kind":"SCALAR","nativeFields":["name"],
                        "value":"Веха 1","status":"VALUE","detail":null,
                        "pointer":"/selections/milestone/mappings/A/write/title",
                        "provenance":[{"kind":"ENUM_ROW","from":"open","to":"OPEN",
                                       "reversed":false,"canonField":"status"}],
                        "marks":[{"nativeField":"name","state":"NOT_IN_CATALOG",
                                  "origin":"снято с рабочего стенда","capturedOn":"2026-01-09"}]}],
             "update":[],
             "wouldBeWritten":true,"skipRules":[],"links":[],
             "revisions":"SOURCE_KEEPS_NO_HISTORY","revisionCount":0,"createdFromRevision":null,
             "attachmentsTravelSeparately":true}""";

    @Test
    @DisplayName("DRY-17.1: один раз на ответ сказано, что вложения в патчи не входят")
    void theRunSaysOnceThatAttachmentsTravelSeparately() {
        try (BrowserlessShell shell = openedFlow()) {
            shell.answering("POST", "/configuration/dry-run", 200, REPORT);

            run(shell);

            assertThat(shell.hidden("dry-run-attachments"))
                    .as("без этой строки исправный маппинг вложений читается как сломанный:"
                            + " аналитик видит в патче все поля, кроме объявленного им, и идёт"
                            + " править то, что работает")
                    .isFalse();
            assertThat(shell.text("dry-run-attachments")).contains("по построению");
        }
    }

    @Test
    @DisplayName("DRY-16.2: отметка о неопрашиваемой стороне стоит один раз на прогон, из ответа поверхности")
    void theRunSaysOnceThatTheSourceSideIsNotPolled() {
        try (BrowserlessShell shell = openedFlow()) {
            shell.answering("POST", "/configuration/dry-run", 200,
                    REPORT.replace("\"attachmentsTravelSeparately\":true",
                            "\"attachmentsTravelSeparately\":false,\"sourceUnpolled\":true"));

            run(shell);

            assertThat(shell.hidden("dry-run-unpolled"))
                    .as("поток эту сторону не опрашивает, и показанное поедет после возврата опроса;"
                            + " документ в редакторе признака не несёт — отметка пришла с ответом")
                    .isFalse();
            assertThat(shell.text("dry-run-unpolled"))
                    .contains("B")
                    .contains("не опрашивает")
                    .contains("после того, как опрос вернут");
            assertThat(shell.rowCount("dry-run-tbody"))
                    .as("результат показан полностью: одна отметка на прогон, а не на строку")
                    .isEqualTo(2);
        }
    }

    @Test
    @DisplayName("DRY-16.2: без признака в ответе отметки нет")
    void noMarkIsShownForAPolledSide() {
        try (BrowserlessShell shell = openedFlow()) {
            shell.answering("POST", "/configuration/dry-run", 200, REPORT);

            run(shell);

            assertThat(shell.hidden("dry-run-unpolled")).isTrue();
        }
    }

    @Test
    @DisplayName("UI-14.1: прогон считается по тексту редактора, а не по сохранённому документу")
    void theRunIsComputedAgainstTheTextInTheEditor() {
        try (BrowserlessShell shell = openedFlow()) {
            String edited = STORED_DOCUMENT.replace("System.Title", "System.Description");
            shell.edit(edited);
            shell.answering("POST", "/configuration/dry-run", 200, REPORT);

            run(shell);

            assertThat(shell.requests())
                    .as("отправлен текст из редактора: считанный по сохранённому документу прогон"
                            + " отвечал бы уверенно и про другой документ")
                    .contains("System.Description");
            assertThat(shell.requests()).doesNotContain("\\\"System.Title\\\"");
        }
    }

    @Test
    @DisplayName("UI-14.2: результат показан из ответа на действие, и панель не оживает сама")
    void theResultComesFromTheActionAndThePanelNeverRefreshesItself() {
        try (BrowserlessShell shell = openedFlow()) {
            int timersBefore = shell.liveTimers();
            shell.answering("POST", "/configuration/dry-run", 200, REPORT);

            run(shell);

            assertThat(shell.rowCount("dry-run-tbody")).isEqualTo(2);
            assertThat(shell.liveTimers())
                    .as("пересчёт по таймеру означал бы обращения к внешней системе, которых никто"
                            + " не просил (UI-8)")
                    .isEqualTo(timersBefore);

            shell.tick();
            assertThat(shell.requestPaths().stream().filter(path -> path.contains("dry-run")))
                    .as("на срабатывание чужого таймера панель не пересчитывается: обращение к"
                            + " внешней системе делается только явным действием")
                    .hasSize(1);
        }
    }

    @Test
    @DisplayName("UI-14.3: строка результата переводит к месту документа и не ставит в нём пометок")
    void aResultRowNavigatesToTheDocumentWithoutMarkingIt() {
        try (BrowserlessShell shell = openedFlow()) {
            shell.answering("POST", "/configuration/dry-run", 200, REPORT);
            run(shell);

            shell.clickRow("dry-run-tbody", 0);

            assertThat(shell.revealedLine())
                    .as("указатель ведёт в присланный документ — тот, что на экране")
                    .isGreaterThan(0);
            assertThat(shell.markers())
                    .as("вердикт о документе выносит поверхность и только она (D133, UI-5):"
                            + " пометка от панели была бы вторым вердиктом, слабее первого")
                    .isEqualTo("[]");
        }
    }

    @Test
    @DisplayName("UI-14: подавленная запись показана вместе с патчем, который не был бы записан")
    void aSuppressedRecordStillShowsThePatchItWouldNotHaveWritten() {
        try (BrowserlessShell shell = openedFlow()) {
            shell.answering("POST", "/configuration/dry-run", 200, REPORT
                    .replace("\"wouldBeWritten\":true,\"skipRules\":[]",
                            "\"wouldBeWritten\":false,\"skipRules\":[{\"rule\":0,"
                                    + "\"verdict\":\"MATCHED\",\"detail\":null,"
                                    + "\"pointer\":\"/selections/milestone/skipRules/0\"}]"));
            run(shell);

            assertThat(shell.text("dry-run-summary"))
                    .as("остановка на вердикте показала бы тишину там, где тишина и есть симптом")
                    .contains("НЕ поехала бы")
                    .contains("№0");
            assertThat(shell.rowCount("dry-run-tbody"))
                    .as("патч всё равно посчитан и показан")
                    .isEqualTo(2);
        }
    }

    @Test
    @DisplayName("UI-10 / D134: код исхода не переводится, а пометка каталога говорит о каталоге")
    void outcomeCodesAreNotTranslatedAndTheCatalogNoteSpeaksOfTheCatalog() {
        try (BrowserlessShell shell = openedFlow()) {
            shell.answering("POST", "/configuration/dry-run", 200, REPORT);
            run(shell);

            assertThat(shell.rowText("dry-run-tbody", 1))
                    .as("пометка говорит о каталоге и дате его снятия, а не о системе: платформа не"
                            + " читает схем внешних систем")
                    .contains("в каталоге от 2026-01-09 такого имени нет [NOT_IN_CATALOG]");
            assertThat(shell.text("dry-run-summary"))
                    .contains("[SOURCE_KEEPS_NO_HISTORY]")
                    .contains("Существование нативных имён приёмника прогон не проверяет");
        }
    }

    @Test
    @DisplayName("UI-14: документ, который сохранение отвергло бы, отвергает и прогон")
    void aDocumentTheSavePathWouldRejectIsRejectedHereToo() {
        try (BrowserlessShell shell = openedFlow()) {
            shell.answering("POST", "/configuration/dry-run", 422,
                    "{\"reason\":\"DOCUMENT_REJECTED\",\"message\":\"rejected\","
                            + "\"violations\":[{\"source\":\"envelope\",\"path\":\"/sides\","
                            + "\"message\":\"нет обязательного свойства\"}]}");

            run(shell);

            assertThat(shell.hidden("dry-run-table"))
                    .as("вычисление не выполнялось, и показывать нечего")
                    .isTrue();
            assertThat(shell.text("dry-run-error")).contains("DOCUMENT_REJECTED");
            assertThat(shell.hidden("violations-panel"))
                    .as("нарушения показаны там же, где их показывает сохранение — одним путём")
                    .isFalse();
        }
    }

    @Test
    @DisplayName("DRY-11 / UI-10.1: три отказа чтения разведены и в панели, а не только на поверхности")
    void theThreeReadRefusalsKeepTheirOwnWordingInThePanel() {
        assertThat(explanationOf(404, "RECORD_NOT_FOUND"))
                .as("к идентификатору: такой записи в системе нет")
                .contains("идентификатором").doesNotContain("Запрос отклонён");
        assertThat(explanationOf(502, "ACCESS_DENIED"))
                .as("к учётным данным: отказ в доступе — не отсутствие записи (CONN-21)")
                .contains("доступе").doesNotContain("Запрос отклонён");
        assertThat(explanationOf(422, "UNKNOWN_SELECTION"))
                .as("к самому документу: такой выборки он не объявляет")
                .contains("выборк").doesNotContain("Запрос отклонён");
    }

    /** Что панель напишет об отказе поверхности с этим кодом причины. */
    private static String explanationOf(int status, String reason) {
        try (BrowserlessShell shell = openedFlow()) {
            shell.answering("POST", "/configuration/dry-run", status,
                    "{\"reason\":\"" + reason + "\",\"message\":\"no\"}");

            run(shell);

            assertThat(shell.text("dry-run-error"))
                    .as("код причины остаётся виден рядом с пояснением (UI-10.1)")
                    .contains(reason);
            return shell.text("dry-run-error");
        }
    }

    @Test
    @DisplayName("DRY-15: прогон отвечает про одну запись, и без записи не запускается")
    void withoutARecordThereIsNothingToRun() {
        try (BrowserlessShell shell = openedFlow()) {
            shell.type("dry-run-selection", "milestone");
            shell.type("dry-run-record-id", "");

            shell.click("dry-run-button");

            assertThat(shell.text("dry-run-error")).contains("одну запись");
            assertThat(shell.requestPaths())
                    .as("ни одного обращения к внешней системе на пустой запрос")
                    .noneMatch(path -> path.contains("dry-run"));
        }
    }

    // ------------------------------------------------------------------ сцена

    private static void run(BrowserlessShell shell) {
        shell.type("dry-run-selection", "milestone");
        shell.type("dry-run-side", "B");
        shell.type("dry-run-record-id", "7");
        shell.click("dry-run-button");
    }

    private static BrowserlessShell openedFlow() {
        BrowserlessShell shell = BrowserlessShell.served()
                .answering("GET", "/api/admin/flows", 200, flowsList())
                .answering("GET", "/api/admin/flows/" + FLOW, 200, flowSummary())
                .answering("GET", "/configuration-schema", 200,
                        "{\"schema\":{\"type\":\"object\"},\"nativeFieldLocations\":[]}")
                .answering("GET", "/configuration", 200, STORED_DOCUMENT,
                        "X-Flow-Config-Version", "1")
                .answering("GET", "/field-catalogs/msTfs", 404, "{}")
                .answering("GET", "/field-catalogs/sferaTasks", 404, "{}")
                .loaded()
                .loggedIn();
        shell.clickInRow("flows-tbody", 0, "Открыть");
        assertThat(shell.unmatchedRoutes()).as("сцена описана не полностью").isEqualTo("[]");
        return shell;
    }

    private static String flowsList() {
        return "[" + flowSummary() + "]";
    }

    private static String flowSummary() {
        return "{\"flowId\":\"" + FLOW + "\",\"desiredState\":\"STOPPED\",\"configured\":true,"
                + "\"configVersion\":1,\"schedule\":[]}";
    }
}
