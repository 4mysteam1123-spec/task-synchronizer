package org.tasksyncronizer.ui;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Единственное собственное правило оболочки — переформатирование документа с
 * построением карты мест — и то, что из него следует для оператора: документ
 * показывается тем же, каким пришёл, отправляется тем же, каким написан, а
 * нарушения отмечаются там, где оператор смотрит.
 *
 * <p>Именно то место, из-за которого Р12 («JavaScript не покрывается тестами»)
 * теряет силу: ошибка здесь ничего не ломает видимо — она либо ставит маркер
 * мимо, либо молча отправляет на сохранение не тот текст.
 */
class ShellDocumentTest {

    private static final String FLOW = "11111111-1111-1111-1111-111111111111";

    /** Документ, в котором ключ выглядит целым числом: как раз то, что JSON.parse переставил бы вперёд. */
    private static final String INTEGER_KEYS = """
            {"selections":{"task":{"enumTables":{"status":{"7":"open","1":"done","x":"other"}}}}}""";

    @Test
    @DisplayName("UI-9.1: документ показывается ровно в том порядке ключей, в каком его вернула поверхность")
    void theDocumentKeepsTheKeyOrderTheSurfaceReturned() {
        try (BrowserlessShell shell = openedFlowWith(INTEGER_KEYS)) {
            assertThat(shell.editorText())
                    .as("перечисление свойств объекта в JavaScript вынесло бы «1» и «7» вперёд «x»,"
                            + " то есть показало бы документ не тем, что хранится")
                    .isEqualTo("""
                            {
                              "selections": {
                                "task": {
                                  "enumTables": {
                                    "status": {
                                      "7": "open",
                                      "1": "done",
                                      "x": "other"
                                    }
                                  }
                                }
                              }
                            }""");
        }
    }

    @Test
    @DisplayName("UI-5.1: маркеры нарушений стоят на местах отправленного текста, а не загруженного")
    void violationsAreMarkedWhereTheSubmittedTextPutsThem() {
        try (BrowserlessShell shell = openedFlowWith("""
                {"selections":{"task":{"mappings":{"title":"a"}}}}""")) {
            // Загруженный документ ставит /selections/task/mappings/title на 5-ю
            // строку. Оператор дописывает выше блок из четырёх строк.
            shell.edit("""
                    {
                      "sides": {
                        "A": {
                          "connector": "sferaTasks"
                        }
                      },
                      "selections": {
                        "task": {
                          "mappings": {
                            "title": "a"
                          }
                        }
                      }
                    }""");
            shell.answering("POST", "/configuration/validate", 422, """
                    {"reason":"DOCUMENT_REJECTED","violations":[
                     {"source":"envelope","path":"/selections/task/mappings/title","message":"не то"}]}""");

            shell.click("validate-button");

            assertThat(shell.markers())
                    .as("маркер обязан стоять на 10-й строке — там, куда правка увела ключ; карта,"
                            + " снятая при загрузке, поставила бы его на 5-ю")
                    .contains("\"startLineNumber\":10")
                    .contains("\"endLineNumber\":10");
            assertThat(shell.hidden("violations-panel")).isFalse();
        }
    }

    @Test
    @DisplayName("UI-5.1: нарушение на только что дописанном ключе тоже получает своё место")
    void aViolationOnAFreshlyAddedKeyIsMarkedToo() {
        try (BrowserlessShell shell = openedFlowWith("""
                {"selections":{"task":{}}}""")) {
            shell.edit("""
                    {
                      "selections": {
                        "task": {
                          "nobodysSection": {}
                        }
                      }
                    }""");
            shell.answering("POST", "/configuration/validate", 422, """
                    {"reason":"DOCUMENT_REJECTED","violations":[
                     {"source":"envelope","path":"/selections/task/nobodysSection","message":"нет такой секции"}]}""");

            shell.click("validate-button");

            assertThat(shell.markers())
                    .as("ключа, дописанного после загрузки, в карте загруженного документа нет вовсе,"
                            + " и нарушение осталось бы без маркера и без цели для клика")
                    .contains("\"startLineNumber\":4");
        }
    }

    @Test
    @DisplayName("UI-9.1: документ, который переформатировать не удалось, показывается и отправляется целиком")
    void aDocumentThatCannotBeReformattedIsShownAndSubmittedWhole() {
        // Два значения подряд: разборщик, не проверяющий хвост, вернул бы первое
        // и молча потерял второе — а потерянный текст стал бы и содержимым
        // редактора, и базой сравнения, так что расхождения было бы не видно.
        String twoValues = "{\"a\": 1} {\"b\": 2}";
        try (BrowserlessShell shell = openedFlowWith(twoValues)) {
            assertThat(shell.editorText())
                    .as("документ показан как есть, а не усечён до первого значения")
                    .isEqualTo(twoValues);

            shell.answering("PUT", "/configuration", 200, "{\"flowId\":\"" + FLOW + "\"}",
                    "X-Flow-Config-Version", "2");
            shell.click("save-button");

            assertThat(shell.requests())
                    .as("на сохранение уходит то, что стоит в редакторе, целиком")
                    .contains(twoValues.replace("\"", "\\\""));
        }
    }

    @Test
    @DisplayName("UI-9.1: незакрытая строка — тоже отказ разбора, а не документ до места обрыва")
    void anUnterminatedStringIsRefusedRatherThanTruncated() {
        String unterminated = "{\"a\": \"never closed";
        try (BrowserlessShell shell = openedFlowWith(unterminated)) {
            assertThat(shell.editorText()).isEqualTo(unterminated);
        }
    }

    // ------------------------------------------------------------------ сцена

    /** Вход, перечень из одного потока, открытие его с этим документом. */
    private static BrowserlessShell openedFlowWith(String storedDocument) {
        BrowserlessShell shell = BrowserlessShell.served()
                .answering("GET", "/api/admin/flows", 200,
                        "[{\"flowId\":\"" + FLOW + "\",\"desiredState\":\"STOPPED\",\"configured\":true,"
                                + "\"configVersion\":1,\"schedule\":[]}]")
                .answering("GET", "/api/admin/flows/" + FLOW, 200,
                        "{\"flowId\":\"" + FLOW + "\",\"desiredState\":\"STOPPED\",\"configured\":true,"
                                + "\"configVersion\":1,\"schedule\":[]}")
                .answering("GET", "/configuration", 200, storedDocument,
                        "X-Flow-Config-Version", "1")
                // Открытие редактора читает описание документа (FAPI-15): подсказки
                // здесь ни при чём, но без объявленного ответа сцена была бы описана
                // не полностью. Отказ — чтобы этот класс проверял ровно
                // переформатирование, а не то, что делает описание.
                .answering("GET", "/configuration-schema", 503, "")
                .loaded()
                .loggedIn();
        shell.clickInRow("flows-tbody", 0, "Открыть");
        assertThat(shell.unmatchedRoutes()).as("сцена описана не полностью").isEqualTo("[]");
        return shell;
    }
}
