package org.tasksyncronizer.ui;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Source;
import org.graalvm.polyglot.Value;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Оболочка, исполняемая без браузера: настоящие {@code index.html} и {@code
 * app.js} из {@code src/main/resources}, поверх столь малого окружения (DOM,
 * fetch, Monaco), сколько оболочка действительно трогает.
 *
 * <p><b>Почему это вообще есть.</b> Решение Р12 («JavaScript не покрывается
 * тестами») опиралось на Р3 — оболочка не несёт собственных правил, поэтому
 * сломанный JavaScript ломает страницу целиком и заметен сразу. У одного
 * места это неверно: переформатирование документа с построением карты мест
 * (`reformatPreservingOrder`) — собственное правило оболочки, и ошибка в нём
 * ничего не ломает <b>видимо</b>: она либо ставит маркеры мимо, либо молча
 * отправляет на сохранение не тот текст, который оператор написал. Р12 сам
 * оговаривает, что теряет силу, как только у оболочки появляется собственное
 * правило, — это оно.
 *
 * <p>Не браузер и не Node: движок приходит обычной зависимостью Gradle, в
 * прогоне нет ни образа, ни шага сборки, а {@code ./gradlew build} остаётся
 * самодостаточным — то есть цена, из-за которой Р12 отказался от браузерного
 * прогона, здесь не платится.
 *
 * <p>Элементы страницы заводятся по разметке, а не по требованию: их
 * идентификаторы и классы читаются из {@code index.html}. Поэтому обращение
 * из {@code app.js} к идентификатору, которого в разметке нет, здесь падает
 * так же, как упало бы в браузере.
 */
final class BrowserlessShell implements AutoCloseable {

    /** Открывающий тег, несущий {@code id}, — вместе со всеми его атрибутами. */
    private static final Pattern TAG_WITH_ID = Pattern.compile("<(\\w+)\\s([^>]*\\bid=\"[^\"]+\"[^>]*)>");
    private static final Pattern ID = Pattern.compile("\\bid=\"([^\"]+)\"");
    private static final Pattern CLASS = Pattern.compile("\\bclass=\"([^\"]*)\"");
    /** Строка в массиве, который отдаёт {@code requestPaths} — кавычек внутри путей не бывает. */
    private static final Pattern REQUEST_PATH = Pattern.compile("\"([^\"]*)\"");

    private static final Path SHELL = Path.of("src/main/resources/static/ui");

    private final Context js;
    private final Value shell;
    private final String scriptSource;

    private BrowserlessShell(String scriptSource) {
        this.scriptSource = scriptSource;
        this.js = Context.newBuilder("js")
                // Движок работает интерпретатором на обычной JDK — для файла в
                // тысячу строк этого более чем достаточно, а предупреждение об
                // этом на каждый прогон только зашумляет вывод.
                .option("engine.WarnInterpreterOnly", "false")
                .build();
        evaluate("browserless-shell.js", read(Path.of("src/test/resources/browserless-shell.js")));
        this.shell = js.getBindings("js").getMember("__shell");
        shell.invokeMember("buildDom", elementsOfMarkup(), scriptSource);
        evaluate("app.js", read(SHELL.resolve("app.js")));
    }

    /** Оболочка, отданная из корня сервера, — обычное развёртывание. */
    static BrowserlessShell served() {
        return new BrowserlessShell("http://localhost:8080/ui/app.js").withStartScreenDefaults();
    }

    /** Она же за обратным прокси, смонтировавшим развёртывание под префиксом. */
    static BrowserlessShell servedUnder(String prefix) {
        return new BrowserlessShell("https://ops.example.com" + prefix + "/ui/app.js")
                .withStartScreenDefaults();
    }

    /**
     * Ответы, которые оболочка спрашивает на входе, — чтобы сцена, которую они
     * не интересуют, могла о них не писать.
     *
     * <p>Здоровье развёртывания (OPS-20) читается всякой сценой, дошедшей до
     * любого экрана: стартовый экран открывается сразу после входа. Сцена про
     * документ или про подсказки редактора к нему отношения не имеет, и один и
     * тот же ответ, переписанный в каждом файле, сверялся бы руками. Своё сцена
     * объявляет как обычно — объявленные ответы ищутся первыми.
     */
    private BrowserlessShell withStartScreenDefaults() {
        shell.invokeMember("routeFallback",
                routeOf("GET", "/api/console/health", 200, "[]"));
        // Что держит документ открытого потока (UI-23.1): читается при каждом
        // открытии, потому что причина отключённой кнопки «Сохранить» обязана
        // быть названа до нажатия. Сцена, которую покрытие не интересует,
        // об этом не пишет — «ничто не идёт» и есть обычное состояние.
        shell.invokeMember("routeFallback", routeOf("GET", "/coverage", 200,
                "{\"running\":[],\"nextPageReadsAtMost\":500}"));
        // Журнал уничтоженных значений пары (OCC-1) читается при каждом
        // открытии карточки; сцене, которую он не интересует, «ничего не
        // уничтожено» — обычное состояние.
        shell.invokeMember("routeFallback", routeOf("GET", "/discarded", 200, "[]"));
        // Решения по паре и последнее решение по инцидентам потока (DEC-7)
        // читаются при открытии карточки и вкладки инцидентов; «решений не
        // было» — обычное состояние сцены, которой они не интересны.
        shell.invokeMember("routeFallback", routeOf("GET", "/decisions", 200, "[]"));
        shell.invokeMember("routeFallback", routeOf("GET", "/latest-decisions", 200, "[]"));
        return this;
    }

    /**
     * Ответ, которым поверхность отвечает на запрос: метод плюс любой кусок
     * пути, по которому запрос узнаётся.
     */
    BrowserlessShell answering(String method, String path, int status, String body, String... headerPairs) {
        shell.invokeMember("route", routeOf(method, path, status, body, headerPairs));
        return this;
    }

    private static String routeOf(
            String method, String path, int status, String body, String... headerPairs) {
        StringBuilder headers = new StringBuilder("{");
        for (int i = 0; i + 1 < headerPairs.length; i += 2) {
            headers.append(i == 0 ? "" : ",")
                    .append(quote(headerPairs[i])).append(':').append(quote(headerPairs[i + 1]));
        }
        headers.append('}');
        return "{" + quote("method") + ":" + quote(method)
                + "," + quote("path") + ":" + quote(path)
                + "," + quote("status") + ":" + status
                + "," + quote("body") + ":" + quote(body)
                + "," + quote("headers") + ":" + headers + "}";
    }

    /**
     * Ответ, заменяющий объявленный ранее для того же метода и пути.
     *
     * <p>Отдельно от {@link #answering}: маршруты ищутся первым совпадением, а
     * «поверхность стала отвечать иначе» — это сцена, в которой прежний ответ
     * обязан перестать применяться. Ею проверяется, что ярлык вычисляется при
     * показе, а не хранится (UI-22.3).
     */
    BrowserlessShell answeringInstead(
            String method, String path, int status, String body, String... headerPairs) {
        shell.invokeMember("rerouteFirst", routeOf(method, path, status, body, headerPairs));
        return this;
    }

    /**
     * Незащищённый контекст — обычный http, где {@code navigator.clipboard} не
     * существует вовсе. Не крайний случай: платформа TLS не терминирует, и
     * развёртывание за обратным прокси по http — её обычное состояние.
     */
    BrowserlessShell insecureContext() {
        shell.invokeMember("insecureContext");
        return this;
    }

    /** Ни одного работающего пути копирования — ни современного, ни запасного. */
    BrowserlessShell refusingEveryCopy() {
        shell.invokeMember("refuseEveryCopy");
        return this;
    }

    /** Что сейчас выделено — то, что оператор может скопировать клавиатурой. */
    String selectedText() {
        return shell.invokeMember("selectedText").asString();
    }

    /** Что оболочка положила в буфер обмена, в порядке нажатий. */
    List<String> copiedTexts() {
        String json = shell.invokeMember("copiedTexts").asString();
        List<String> copied = new ArrayList<>();
        Matcher entries = REQUEST_PATH.matcher(json);
        while (entries.find()) {
            copied.add(entries.group(1));
        }
        return copied;
    }

    /** Загрузка страницы: то, что браузер делает по DOMContentLoaded. */
    BrowserlessShell loaded() {
        shell.invokeMember("start");
        return this;
    }

    /**
     * Перезагрузка страницы в той же вкладке — уже загруженная оболочка.
     *
     * <p>Новая оболочка, а не повторный {@link #loaded()}: разметка разбирается
     * и {@code app.js} исполняется заново, так что память прежнего скрипта,
     * DOM, таймеры и журнал запросов не переживают её, как не переживают в
     * браузере. Переносится ровно то, что браузер переносит, — хранилище
     * вкладки, — и сервер за страницей: его ответы от перезагрузки не
     * меняются. Прежняя оболочка остаётся открытой и закрывается своим
     * владельцем.
     */
    BrowserlessShell reloaded() {
        BrowserlessShell next = new BrowserlessShell(scriptSource);
        // Строками: значение одного контекста GraalJS в другой не передаётся.
        next.shell.invokeMember("restoreSessionStorage", sessionStorageEntries());
        next.shell.invokeMember("restoreServerRoutes", shell.invokeMember("serverRoutes").asString());
        return next.loaded();
    }

    /** Что лежит в хранилище вкладки — как JSON-объект ключ → строка. */
    String sessionStorageEntries() {
        return shell.invokeMember("sessionStorageEntries").asString();
    }

    /** Хранилище вкладки закрыто: всякий доступ бросает, как в приватном режиме браузера. */
    BrowserlessShell storageRefused() {
        shell.invokeMember("refuseStorage");
        return this;
    }

    /** Вход под учётными данными — единственный путь ко всем остальным экранам. */
    BrowserlessShell loggedIn() {
        shell.invokeMember("type", "login-username", "operator");
        shell.invokeMember("type", "login-password", "test-only-password");
        shell.invokeMember("submit", "login-form");
        return this;
    }

    /** @return false, если кнопка выключена — браузер по такой события не порождает */
    boolean click(String elementId) {
        return shell.invokeMember("click", elementId).asBoolean();
    }

    void clickInRow(String tableBodyId, int rowIndex, String label) {
        shell.invokeMember("clickInRow", tableBodyId, rowIndex, label);
    }

    void type(String elementId, String value) {
        shell.invokeMember("type", elementId, value);
    }

    /** Правка документа в редакторе — то же, что набрать текст руками. */
    void edit(String documentText) {
        js.eval("js", "__shell.editor.setValue(" + quote(documentText) + ")");
    }

    void answerConfirmations(boolean answer) {
        js.eval("js", "__shell.confirmAnswer = " + answer);
    }

    String editorText() {
        return string(shell.invokeMember("editorValue"));
    }

    /**
     * Текст редактора, созданного в этом месте страницы, или {@code null}.
     *
     * <p>По месту, а не «последний созданный»: редакторов на странице больше
     * одного, и ответ системы при живом чтении — не документ потока.
     */
    String editorTextIn(String hostId) {
        return string(shell.invokeMember("editorTextIn", hostId));
    }

    /** Опции, с которыми создан редактор в этом месте, — объектом JSON, или {@code null}. */
    String editorOptionsIn(String hostId) {
        return string(shell.invokeMember("editorOptionsIn", hostId));
    }

    /** Нажатие по самой строке таблицы — так оператор переходит к месту документа. */
    void clickRow(String tableBodyId, int rowIndex) {
        shell.invokeMember("clickRow", tableBodyId, rowIndex);
    }

    String markers() {
        return shell.invokeMember("editorMarkers").asString();
    }

    /**
     * Строка, которую редактор вывел в центр, или {@code -1}. Наблюдается
     * отдельно от маркеров: переход по указателю панель прогона обязана уметь,
     * а пометку в документе ставить не вправе (UI-14.3, D133) — один общий
     * признак сделал бы эти два случая неотличимыми.
     */
    int revealedLine() {
        return shell.invokeMember("revealedLine").asInt();
    }

    /** Чем оболочка настроила языковой сервис JSON — как есть, объектом опций. */
    String languageServiceOptions() {
        return shell.invokeMember("diagnostics").asString();
    }

    int completionProviders() {
        return shell.invokeMember("completionProviderCount").asInt();
    }

    /**
     * Дополнение с курсором внутри первого вхождения {@code needle}, смещённым
     * на {@code offsetInNeedle} символов от его начала.
     *
     * <p>Место названо куском текста, а не строкой и колонкой: числа,
     * посчитанные руками, перестают что-либо значить при первой правке
     * документа-примера — а «подсказка, поехавшая на строку» (Р7) и есть тот
     * дефект, ради которого стенд существует.
     */
    String completionsInside(String needle, int offsetInNeedle) {
        return shell.invokeMember("completeInside", needle, offsetInNeedle).asString();
    }

    /**
     * Адреса ссылок внутри элемента, в порядке разметки.
     *
     * <p>Наблюдаются отдельно от текста: «адрес показан» и «по адресу можно
     * перейти» — разные утверждения, и второе есть половина смысла карточки
     * (INSP-11). Текст, похожий на ссылку, прошёл бы проверку по тексту.
     */
    List<String> hrefsIn(String elementId) {
        String json = shell.invokeMember("hrefsIn", elementId).asString();
        List<String> hrefs = new ArrayList<>();
        Matcher entries = REQUEST_PATH.matcher(json);
        while (entries.find()) {
            hrefs.add(entries.group(1));
        }
        return hrefs;
    }

    String requests() {
        return shell.invokeMember("requestLog").asString();
    }

    String unmatchedRoutes() {
        return shell.invokeMember("unmatchedRoutes").asString();
    }

    String diffTexts() {
        return shell.invokeMember("diffTexts").asString();
    }

    int liveEditorModels() {
        return shell.invokeMember("liveModelCount").asInt();
    }

    boolean hidden(String elementId) {
        return shell.invokeMember("hidden", elementId).asBoolean();
    }

    boolean disabled(String elementId) {
        return shell.invokeMember("disabled", elementId).asBoolean();
    }

    String text(String elementId) {
        return shell.invokeMember("text", elementId).asString();
    }

    /**
     * Что стоит в поле ввода.
     *
     * <p>Наблюдается отдельно от текста: поле, заполненное действием на другой
     * вкладке, — это половина замкнутого цикла авторинга (COV-8), и по
     * {@code textContent} поле ввода не видно вовсе.
     */
    String value(String elementId) {
        return shell.invokeMember("value", elementId).asString();
    }

    int rowCount(String tableBodyId) {
        return shell.invokeMember("rowCount", tableBodyId).asInt();
    }

    String rowText(String tableBodyId, int rowIndex) {
        return shell.invokeMember("rowText", tableBodyId, rowIndex).asString();
    }

    /**
     * Вкладка ушла из вида — оператор переключился на другую (UI-19.1).
     *
     * <p>Настоящие {@code document.visibilityState} и событие
     * {@code visibilitychange}, а не признак стенда: требование говорит и о
     * прекращении опроса, и о его возобновлении, и признак, который некому
     * прочитать при возврате, доказал бы только половину.
     */
    BrowserlessShell tabHidden() {
        shell.invokeMember("hideTab");
        return this;
    }

    /** Вкладка вернулась (UI-19.2). */
    BrowserlessShell tabVisible() {
        shell.invokeMember("showTab");
        return this;
    }

    /**
     * «Прошёл интервал»: срабатывают все зарегистрированные таймеры.
     *
     * <p>Время идёт по команде теста, а не само: иначе тест либо ждёт настоящие
     * секунды, либо гоняется с планировщиком.
     */
    void tick() {
        shell.invokeMember("tick");
    }

    /** Сколько таймеров сейчас живо — снятый исчезает отсюда. */
    int liveTimers() {
        return shell.invokeMember("liveTimers").asInt();
    }

    /** Что оболочка получит из окна ввода — например, номер пропускаемой ревизии. */
    void answerPrompts(String answer) {
        js.eval("js", "__shell.promptAnswer = " + quote(answer));
    }

    /** Уход со страницы; {@code true} — оболочка его задержала (UI-6.2). */
    boolean leavingThePageIsHeldBack() {
        return shell.invokeMember("leavePage").asBoolean();
    }

    /** «Метод путь» каждого запроса, в порядке отправки. */
    List<String> requestPaths() {
        String json = shell.invokeMember("requestPaths").asString();
        List<String> paths = new ArrayList<>();
        Matcher entries = REQUEST_PATH.matcher(json);
        while (entries.find()) {
            paths.add(entries.group(1));
        }
        return paths;
    }

    /**
     * Выбор значения в списке — и событие, которое браузер по нему порождает.
     *
     * <p>Событие обязательно: фильтр перестраивает показанное по {@code change},
     * и стенд, менявший только значение, доказывал бы работу того, чего оператор
     * не вызывает.
     */
    void choose(String elementId, String value) {
        shell.invokeMember("choose", elementId, value);
    }

    /** Классы, которыми оболочка разметила ячейки таблицы, — как есть. */
    List<String> classesIn(String tableBodyId) {
        return quotedStrings(shell.invokeMember("classesIn", tableBodyId).asString());
    }

    /**
     * Классы одной ячейки одной строки — вместе с вложенными в неё элементами.
     *
     * <p>Отдельно от {@link #classesIn}: «где-то в таблице есть окраска» зелено
     * и на оболочке, повесившей класс не на ту ячейку или не на ту строку, —
     * правило окраски говорит, ЧТО окрашено, и проверять надо это.
     */
    List<String> classesInCell(String tableBodyId, int rowIndex, int column) {
        return quotedStrings(shell.invokeMember("classesInCell", tableBodyId, rowIndex, column).asString());
    }

    private static List<String> quotedStrings(String json) {
        List<String> classes = new ArrayList<>();
        Matcher entries = REQUEST_PATH.matcher(json);
        while (entries.find()) {
            classes.add(entries.group(1));
        }
        return classes;
    }

    /**
     * Тексты, набранные оболочкой моноширинным, — в порядке разметки.
     *
     * <p>По классу, который ставит оболочка, а не по тому, что моноширинным
     * окажется в браузере: {@code code} и {@code .flow-id} такими делает
     * таблица стилей, и решения оболочки в них нет.
     */
    List<String> monoTextsIn(String elementId) {
        String joined = shell.invokeMember("monoTextsIn", elementId).asString();
        return joined.isEmpty() ? List.of() : List.of(joined.split("\u0000", -1));
    }

    /**
     * Объявлен ли элемент РАЗМЕТКОЙ внутри названного контейнера.
     *
     * <p>Читается по {@code index.html}, а не по DOM стенда, и это не обход:
     * модель стенда плоская — элементы заводятся по идентификаторам, вложенности
     * между ними нет, — тогда как «состояние пары стоит в липкой шапке» и
     * «инциденты слева, снапшот справа» суть утверждения о РАЗМЕТКЕ. Проверять
     * их по DOM значило бы проверять то, чего стенд не воспроизводит.
     */
    static boolean declaredInside(String containerId, String elementId) {
        String markup = read(SHELL.resolve("index.html"));
        int container = markup.indexOf("id=\"" + containerId + "\"");
        int element = markup.indexOf("id=\"" + elementId + "\"");
        if (container < 0 || element < 0 || element < container) {
            return false;
        }
        return element < closingTagOf(markup, container);
    }

    /** Смещение закрывающего тега элемента, чей атрибут {@code id} стоит в позиции {@code at}. */
    private static int closingTagOf(String markup, int at) {
        int openingTag = markup.lastIndexOf('<', at);
        Matcher name = Pattern.compile("<(\\w+)").matcher(markup.substring(openingTag));
        if (!name.find()) {
            return -1;
        }
        String tagName = name.group(1);
        int depth = 0;
        Matcher tags = Pattern.compile("<(/?)" + tagName + "\\b").matcher(markup);
        int cursor = openingTag;
        while (tags.find(cursor)) {
            if (tags.group(1).isEmpty()) {
                depth++;
            } else if (--depth == 0) {
                return tags.start();
            }
            cursor = tags.end();
        }
        return markup.length();
    }

    /** Разметка экрана — для утверждений о том, чего на нём нет. */
    static String markupOf(String sectionId) {
        String markup = read(SHELL.resolve("index.html"));
        int at = markup.indexOf("id=\"" + sectionId + "\"");
        return at < 0 ? "" : markup.substring(at, closingTagOf(markup, at));
    }

    /** Исходный текст файла оболочки — для правил, читаемых по нему, а не по поведению. */
    static String shellSource(String fileName) {
        return read(SHELL.resolve(fileName));
    }

    @Override
    public void close() {
        js.close();
    }

    // ------------------------------------------------------------- внутреннее

    private void evaluate(String name, String source) {
        try {
            js.eval(Source.newBuilder("js", source, name).build());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Идентификаторы, классы и <b>собственный текст</b>, объявленные разметкой,
     * — как JSON для стенда.
     *
     * <p>Текст здесь не для полноты. Часть того, что оболочка обязана сказать,
     * стоит в разметке, а не подставляется из JavaScript, — оговорки экрана
     * прежде всего (OPS-21): они не зависят ни от одного ответа поверхности, и
     * место им в странице. Стенд, заводивший элементы пустыми, показывал бы
     * такую оговорку отсутствующей, то есть проваливал бы проверку на
     * работающей оболочке и — что хуже — прошёл бы, если её оттуда убрать.
     *
     * <p>Берётся только текст элемента <b>без вложенных тегов</b>: модель
     * стенда плоская, а элемент с вложенным тегом собирает свой текст из
     * потомков, которых разметка сюда не приносит, — приписать ему сырой
     * фрагмент HTML значило бы показать в тесте то, чего в браузере не видно.
     */
    private static String elementsOfMarkup() {
        String markup = read(SHELL.resolve("index.html"));
        Matcher tags = TAG_WITH_ID.matcher(markup);
        List<String> declared = new ArrayList<>();
        while (tags.find()) {
            String tagName = tags.group(1);
            String attributes = tags.group(2);
            Matcher id = ID.matcher(attributes);
            Matcher className = CLASS.matcher(attributes);
            if (id.find()) {
                declared.add("{" + quote("id") + ":" + quote(id.group(1))
                        + "," + quote("className") + ":" + quote(className.find() ? className.group(1) : "")
                        + "," + quote("tagName") + ":" + quote(tagName)
                        + "," + quote("text") + ":" + quote(ownTextOf(markup, tags.end(), tagName))
                        + "}");
            }
        }
        return declared.toString();
    }

    /** Текст между открывающим и закрывающим тегом, если вложенных тегов в нём нет. */
    private static String ownTextOf(String markup, int contentStart, String tagName) {
        int end = markup.indexOf("</" + tagName + ">", contentStart);
        if (end < 0) {
            return "";
        }
        String content = markup.substring(contentStart, end);
        if (content.indexOf('<') >= 0) {
            return "";
        }
        return content.trim().replaceAll("\\s+", " ");
    }

    private static String string(Value value) {
        return value == null || value.isNull() ? null : value.asString();
    }

    private static String quote(String raw) {
        StringBuilder quoted = new StringBuilder("\"");
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '"' -> quoted.append("\\\"");
                case '\\' -> quoted.append("\\\\");
                case '\n' -> quoted.append("\\n");
                case '\r' -> quoted.append("\\r");
                case '\t' -> quoted.append("\\t");
                default -> {
                    if (c < 0x20) {
                        quoted.append(String.format("\\u%04x", (int) c));
                    } else {
                        quoted.append(c);
                    }
                }
            }
        }
        return quoted.append('"').toString();
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + file.toAbsolutePath(), e);
        }
    }
}
