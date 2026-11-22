package org.tasksyncronizer.ui;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Подсказки в редакторе документа: по описанию, полученному с поверхности
 * (UI-11), и по каталогу нативных полей той системы, в чьей секции стоит
 * курсор (UI-12, UI-13).
 *
 * <p>Второе собственное правило оболочки — обратный ход карты мест: положение
 * курсора → самый глубокий указатель → сторона потока (Р7). Класс дефекта тот
 * же, ради которого этот стенд существует: подсказка, поехавшая на строку,
 * ничего не ломает и не видна ни в одном журнале — она лишь предлагает поля
 * другой системы, а те отвергаются внешней системой на первой записи.
 *
 * <p>Чего эти тесты не доказывают: как ведёт себя сам Monaco под переданными
 * ему опциями. Стенд его стабит; молчание вердикта по схеме проверено в
 * браузере руками, и результат записан в ui/README.md (Р1).
 */
class ShellHintsTest {

    private static final String FLOW = "11111111-1111-1111-1111-111111111111";

    /** Документ с двумя сторонами и нативными именами в маппингах обеих. */
    private static final String DOCUMENT = """
            {"sides":{"A":{"connector":"sferaTasks","own":true},"B":{"connector":"msTfs"}},\
"selections":{"milestone":{"mappings":{\
"A":{"canonFields":{"title":{"kind":"scalar"}},"read":{"title":"name"}},\
"B":{"canonFields":{"title":{"kind":"scalar"}},"read":{"title":"System.Title"}}}}}}""";

    private static final String DESCRIPTION = """
            {"schema":{"type":"object","properties":{"sides":{"type":"object"},\
"selections":{"type":"object"}},"additionalProperties":false},\
"nativeFieldLocations":["/selections/*/mappings/{side}/read/*",\
"/selections/*/mappings/{side}/write/*"]}""";

    private static final String TFS_CATALOG = """
            {"connector":"msTfs","state":"READ","origin":"реестр полей TFS",\
"capturedOn":"2026-02-14","verifiedAgainstLiveSystem":false,"detail":null,\
"fields":[{"nativeField":"System.Title","title":"Заголовок"},\
{"nativeField":"KL.Milestone.Date","title":"Дата вехи"}]}""";

    private static final String SFERA_CATALOG = """
            {"connector":"sferaTasks","state":"READ","origin":"снято с рабочего стенда",\
"capturedOn":"2026-01-09","verifiedAgainstLiveSystem":false,"detail":null,\
"fields":[{"nativeField":"name","title":"Название"}]}""";

    // ------------------------------------------------- подсказки по описанию

    @Test
    @DisplayName("UI-11.1: оболочка передаёт языковому сервису то описание, что пришло с поверхности")
    void theShellHandsTheLanguageServiceTheDescriptionItReceived() {
        try (BrowserlessShell shell = openedFlow()) {
            String options = shell.languageServiceOptions();

            assertThat(options).contains("\"selections\"");
            assertThat(options)
                    .as("собственного перечня ключей у оболочки нет: он был бы вторым описанием"
                            + " документа, отстающим от первого молча")
                    .contains("/api/admin/configuration-schema");
        }
    }

    @Test
    @DisplayName("Р1: вердикт по схеме погашен, синтаксическая проверка текста оставлена")
    void theSchemaVerdictIsSilencedWhileSyntaxCheckingStays() {
        try (BrowserlessShell shell = openedFlow()) {
            String options = shell.languageServiceOptions();

            assertThat(options)
                    .as("подсказка предлагает; отвергает по-прежнему только поверхность (UI-5)")
                    .contains("\"schemaValidation\":\"ignore\"");
            assertThat(options)
                    .as("незакрытая скобка — про текст, а не про смысл документа, и терять её ради"
                            + " нового незачем")
                    .contains("\"validate\":true");
            assertThat(options)
                    .as("схему приносит поверхность под учётными данными; второй её источник был бы"
                            + " вторым описанием документа")
                    .contains("\"enableSchemaRequest\":false")
                    .contains("\"schemaRequest\":\"ignore\"");
        }
    }

    @Test
    @DisplayName("UI-11.3: секция, пришедшая в описании, подсказывается без правки оболочки")
    void aSectionArrivingInTheDescriptionIsOfferedWithoutEditingTheShell() {
        try (BrowserlessShell shell = openedFlow("""
                {"schema":{"type":"object","properties":{\
"somethingNobodyWroteJavaScriptFor":{"type":"string"}}},"nativeFieldLocations":[]}""",
                DOCUMENT)) {

            assertThat(shell.languageServiceOptions())
                    .as("оболочка о секциях не знает ничего: она передаёт описание как есть")
                    .contains("somethingNobodyWroteJavaScriptFor");
        }
    }

    @Test
    @DisplayName("UI-11.4: описание недоступно — редактор открывается и правки сохраняются как прежде")
    void withoutADescriptionTheEditorStillWorks() {
        try (BrowserlessShell shell = BrowserlessShell.served()
                .answering("GET", "/api/admin/flows", 200, flowsList())
                .answering("GET", "/api/admin/flows/" + FLOW, 200, flowSummary())
                .answering("GET", "/configuration-schema", 503, "")
                .answering("GET", "/configuration", 200, DOCUMENT, "X-Flow-Config-Version", "1")
                .answering("GET", "/field-catalogs/sferaTasks", 200, SFERA_CATALOG)
                .answering("GET", "/field-catalogs/msTfs", 200, TFS_CATALOG)
                .answering("PUT", "/configuration", 200, flowSummary(), "X-Flow-Config-Version", "2")
                .loaded()
                .loggedIn()) {

            shell.clickInRow("flows-tbody", 0, "Открыть");
            assertThat(shell.editorText()).contains("System.Title");
            assertThat(shell.completionsInside("\"System.Title\"", 3))
                    .as("подсказок по полям без описания нет: где ожидается нативное имя, знает"
                            + " только описание")
                    .isEqualTo("[]");

            shell.edit("{\n  \"selections\": {}\n}");
            shell.click("save-button");

            assertThat(shell.text("document-version-label")).contains("версия документа: 2");
        }
    }

    // ----------------------------------------- подсказки по каталогу и сторона

    @Test
    @DisplayName("UI-12.1/UI-12.2: курсор в секции стороны предлагает поля её системы и только её")
    void theCursorsSideDecidesWhoseFieldsAreOffered() {
        try (BrowserlessShell shell = openedFlow()) {
            String inTfs = shell.completionsInside("\"System.Title\"", 3);
            assertThat(inTfs)
                    .contains("System.Title")
                    .contains("KL.Milestone.Date");
            assertThat(inTfs)
                    .as("поле собственной системы в секции внешней — то самое, что сохранится без"
                            + " возражений и будет отвергнуто TFS на первой записи")
                    .doesNotContain("\"label\":\"name\"");

            String inSfera = shell.completionsInside("\"name\"", 2);
            assertThat(inSfera).contains("\"label\":\"name\"");
            assertThat(inSfera).doesNotContain("KL.Milestone.Date");
        }
    }

    @Test
    @DisplayName("Р7: место определяется положением курсора, а не строкой, на которой он стоит")
    void theCursorIsResolvedByItsExactPlaceRatherThanByItsLine() {
        try (BrowserlessShell shell = openedFlow()) {
            assertThat(shell.completionsInside("\"System.Title\"", 3))
                    .as("внутри значения — место, где ожидается нативное имя")
                    .contains("System.Title");
            assertThat(shell.completionsInside("\"title\": \"System.Title\"", 2))
                    .as("на ключе той же строки нативное имя не ожидается: подсказка, съехавшая на"
                            + " соседнее место, ничего не ломает и не видна ни в одном журнале")
                    .isEqualTo("[]");
        }
    }

    @Test
    @DisplayName("Р7: перед открывающей кавычкой курсор ещё не в значении")
    void aCursorBeforeTheOpeningQuoteIsNotInsideTheValue() {
        try (BrowserlessShell shell = openedFlow()) {
            assertThat(shell.completionsInside("\"System.Title\"", 0))
                    .as("диапазон вставки — нутро литерала, так что принятая здесь подсказка"
                            + " переписала бы значение, внутри которого курсора нет")
                    .isEqualTo("[]");
            assertThat(shell.completionsInside("\"System.Title\"", 1))
                    .as("сразу за кавычкой — уже внутри: это место, где нативное имя и набирают")
                    .contains("System.Title");
        }
    }

    @Test
    @DisplayName("UI-12: провайдер дополнения регистрируется ровно один на весь сеанс")
    void exactlyOneCompletionProviderIsRegisteredForTheWholeSession() {
        try (BrowserlessShell shell = openedFlow()) {
            shell.click("back-to-flows-button");
            shell.clickInRow("flows-tbody", 0, "Открыть");

            assertThat(shell.completionProviders())
                    .as("провайдер на каждое открытие потока удваивал бы каждую подсказку, ничего"
                            + " при этом не ломая")
                    .isEqualTo(1);
            assertThat(shell.completionsInside("\"System.Title\"", 3))
                    .as("и подсказки после повторного открытия те же, что и в первый раз")
                    .contains("System.Title");
        }
    }

    @Test
    @DisplayName("UI-12.3: место, не относящееся ни к одной стороне, подсказок по полям не даёт")
    void aPlaceBelongingToNoSideOffersNoFieldNames() {
        try (BrowserlessShell shell = openedFlow()) {
            assertThat(shell.completionsInside("\"sferaTasks\"", 2))
                    .as("имя коннектора — не нативное имя поля")
                    .isEqualTo("[]");
            assertThat(shell.completionsInside("\"scalar\"", 2)).isEqualTo("[]");
        }
    }

    @Test
    @DisplayName("UI-12.4: каталога у стороны нет — подсказок по её полям нет, остальное не меняется")
    void aSideWithNoCatalogSimplyOffersNothing() {
        try (BrowserlessShell shell = openedFlow(DESCRIPTION, DOCUMENT, """
                {"connector":"msTfs","state":"NOT_DECLARED","origin":null,"capturedOn":null,\
"verifiedAgainstLiveSystem":false,"detail":null,"fields":[]}""", SFERA_CATALOG)) {

            assertThat(shell.completionsInside("\"System.Title\"", 3)).isEqualTo("[]");
            assertThat(shell.completionsInside("\"name\"", 2))
                    .as("отсутствие каталога у одной стороны не мешает другой")
                    .contains("\"label\":\"name\"");
            assertThat(shell.hidden("hints-note"))
                    .as("«каталога нет» — обычное состояние и молчит: сообщение о нём приучало бы"
                            + " читать его как неполадку")
                    .isTrue();
        }
    }

    @Test
    @DisplayName("UI-12.5: каталог не прочитан — оболочка говорит об этом, а не показывает пустой перечень")
    void anUnreadableCatalogIsToldToTheOperator() {
        try (BrowserlessShell shell = openedFlow(DESCRIPTION, DOCUMENT, """
                {"connector":"msTfs","state":"UNREADABLE","origin":null,"capturedOn":null,\
"verifiedAgainstLiveSystem":false,"detail":"файл не разобрать как JSON","fields":[]}""",
                SFERA_CATALOG)) {

            assertThat(shell.hidden("hints-note")).isFalse();
            assertThat(shell.text("hints-note"))
                    .as("«в этой системе нет такого поля» и «каталог не прочитан» ведут аналитика в"
                            + " разные стороны")
                    .contains("msTfs")
                    .contains("не прочитан")
                    .contains("файл не разобрать как JSON");
        }
    }

    @Test
    @DisplayName("UI-13.1: каждая подсказка несёт происхождение каталога, дату снятия и признак непроверенности")
    void everySuggestionCarriesTheCatalogsSignature() {
        try (BrowserlessShell shell = openedFlow()) {
            assertThat(shell.completionsInside("\"System.Title\"", 3))
                    .as("неотмеченная подсказка читается как утверждение платформы о целевой"
                            + " системе, которого платформа сделать не может")
                    .contains("реестр полей TFS")
                    .contains("2026-02-14")
                    .contains("против живой системы не проверен");
        }
    }

    @Test
    @DisplayName("UI-12.5: примечание говорит о том, что стоит в редакторе, а не о том, что было загружено")
    void theCatalogNoteFollowsTheDocumentBeingEdited() {
        try (BrowserlessShell shell = openedFlow(DESCRIPTION, DOCUMENT, """
                {"connector":"msTfs","state":"UNREADABLE","origin":null,"capturedOn":null,\
"verifiedAgainstLiveSystem":false,"detail":"файл не разобрать как JSON","fields":[]}""",
                SFERA_CATALOG)) {

            assertThat(shell.text("hints-note")).contains("msTfs");

            shell.edit(DOCUMENT.replace("msTfs", "sferaTasks"));

            assertThat(shell.hidden("hints-note"))
                    .as("примечание, оставленное как есть, называло бы систему, которой в документе"
                            + " уже нет, — и молчало бы об этом до случайного запроса дополнения")
                    .isTrue();
        }
    }

    // --------------------------------------------- подсказка ничего не размечает

    @Test
    @DisplayName("UI-5.3/UI-13.2: ни описание, ни каталог не ставят в документе ни одной отметки")
    void neitherTheDescriptionNorTheCatalogMarksTheDocument() {
        try (BrowserlessShell shell = openedFlow()) {
            // Документ расходится с описанием (лишний ключ верхнего уровня при
            // additionalProperties: false) и несёт имя, которого нет в каталоге.
            shell.edit("""
                    {
                      "sides": {
                        "A": {
                          "connector": "sferaTasks"
                        },
                        "B": {
                          "connector": "msTfs"
                        }
                      },
                      "selections": {
                        "milestone": {
                          "mappings": {
                            "B": {
                              "read": {
                                "title": "There.Is.No.Such.Field"
                              }
                            }
                          }
                        }
                      },
                      "somethingTheDescriptionDoesNotAllow": 1
                    }""");
            shell.completionsInside("\"There.Is.No.Such.Field\"", 3);

            assertThat(shell.markers())
                    .as("единственные отметки в документе — те, что назвала поверхность")
                    .isEqualTo("[]");
        }
    }

    @Test
    @DisplayName("UI-13.2: имя вне каталога подсказывается наравне с прочими и сохраняется обычным путём")
    void aNameOutsideTheCatalogIsSavedLikeAnyOther() {
        try (BrowserlessShell shell = openedFlow()) {
            shell.answering("PUT", "/configuration", 200, flowSummary(), "X-Flow-Config-Version", "2");
            shell.edit(DOCUMENT.replace("System.Title", "There.Is.No.Such.Field"));

            shell.click("save-button");

            assertThat(shell.text("document-version-label")).contains("версия документа: 2");
            assertThat(shell.markers()).isEqualTo("[]");
        }
    }

    // ------------------------------------------------------------------ сцена

    private static BrowserlessShell openedFlow() {
        return openedFlow(DESCRIPTION, DOCUMENT);
    }

    private static BrowserlessShell openedFlow(String description, String storedDocument) {
        return openedFlow(description, storedDocument, TFS_CATALOG, SFERA_CATALOG);
    }

    private static BrowserlessShell openedFlow(
            String description, String storedDocument, String tfsCatalog, String sferaCatalog) {

        BrowserlessShell shell = BrowserlessShell.served()
                .answering("GET", "/api/admin/flows", 200, flowsList())
                .answering("GET", "/api/admin/flows/" + FLOW, 200, flowSummary())
                .answering("GET", "/configuration-schema", 200, description)
                .answering("GET", "/configuration", 200, storedDocument, "X-Flow-Config-Version", "1")
                .answering("GET", "/field-catalogs/msTfs", 200, tfsCatalog)
                .answering("GET", "/field-catalogs/sferaTasks", 200, sferaCatalog)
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
