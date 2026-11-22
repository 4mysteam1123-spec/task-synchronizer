package org.tasksyncronizer.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.tasksyncronizer.core.guardrail.ProductionSources;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Условия, на которых поверхность управления вообще поднимается, и замок,
 * который её закрывает (FAPI-10, FAPI-11, FAPI-12), — плюс то, чего в
 * развёртывании нет и никогда не было: загрузки документов потоков с диска
 * (FAPI-1.2).
 *
 * <p>Проверяется на собранном приложении, а не на контроллере: и подъём порта,
 * и цепочка фильтров, и отказ старта — свойства развёртывания, и ни одно из них
 * не наблюдалось бы над контроллером в одиночку.
 */
@Testcontainers
class FlowAdminApiWiringTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String OPERATOR = "operator";
    private static final String PASSWORD = "test-only-password";

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    @DisplayName("FAPI-10.1: без явной настройки порт не слушается")
    void withoutTheSettingNoPortIsOpened() {
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(Application.class)
                .properties(databaseProperties())
                .run()) {

            assertThat(context)
                    .as("обновление версии сервиса не должно само по себе открывать сетевой порт:"
                            + " веб-слой приносит модуль поверхности, и он же держит его выключенным")
                    .isNotInstanceOf(WebApplicationContext.class);
            assertThat(context.getEnvironment().getProperty("local.server.port")).isNull();
        }
    }

    @Test
    @DisplayName("FAPI-10.2: артефакт без источника данных поверхность не поднимает")
    void withoutADatabaseTheSurfaceDoesNotComeUp() {
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(Application.class)
                .properties("tasksyncronizer.admin-api.enabled=true")
                .run()) {

            assertThat(context)
                    .as("поверхности без таблицы потоков управлять нечем, и подняться, чтобы"
                            + " отвечать отказом на каждый запрос, хуже, чем не подниматься:"
                            + " java -jar app.jar остаётся смоук-проверкой (N6)")
                    .isNotInstanceOf(WebApplicationContext.class);
        }
        // Тишиной это больше не сопровождается: включённая поверхность, которой
        // не хватило источника данных, пишет об этом WARN — иначе просьба
        // оператора не оставляла бы следа нигде. Проверяется там, где живёт
        // сама запись, — AdminApiWebLayerToggleTest в модуле api: appender,
        // повешенный отсюда, не пережил бы сброса logback при инициализации
        // логирования Spring Boot, и «проверка» вышла бы проверкой ничего.
    }

    @Test
    @DisplayName("FAPI-11.2: включённая поверхность без учётных данных не даёт сервису стартовать")
    void anEnabledSurfaceWithNoCredentialsRefusesToStart() {
        SpringApplicationBuilder withoutCredentials = new SpringApplicationBuilder(Application.class)
                .properties(concat(databaseProperties(),
                        "tasksyncronizer.admin-api.enabled=true",
                        "server.port=0"));

        assertThatThrownBy(withoutCredentials::run)
                .as("подняться с известным паролем — тот же класс дефекта, ради которого"
                        + " поверхность выключена по умолчанию")
                .hasStackTraceContaining("tasksyncronizer.admin-api.username");
    }

    @Test
    @DisplayName("FAPI-11.2: пароль открытым текстом принят не будет")
    void aPasswordThatIsNotAHashRefusesToStart() {
        SpringApplicationBuilder plainText = new SpringApplicationBuilder(Application.class)
                .properties(concat(databaseProperties(),
                        "tasksyncronizer.admin-api.enabled=true",
                        "tasksyncronizer.admin-api.username=" + OPERATOR,
                        "tasksyncronizer.admin-api.password-hash=" + PASSWORD,
                        "server.port=0"));

        assertThatThrownBy(plainText::run)
                .hasStackTraceContaining("password-hash must be a hash carrying its algorithm prefix");
    }

    @Test
    @DisplayName("FAPI-11.2: пароль под видом хеша принят не будет — {noop} и есть открытый текст")
    void aPlainTextPasswordWearingAnEncoderPrefixRefusesToStart() {
        SpringApplicationBuilder noop = new SpringApplicationBuilder(Application.class)
                .properties(concat(databaseProperties(),
                        "tasksyncronizer.admin-api.enabled=true",
                        "tasksyncronizer.admin-api.username=" + OPERATOR,
                        "tasksyncronizer.admin-api.password-hash={noop}" + PASSWORD,
                        "server.port=0"));

        assertThatThrownBy(noop::run)
                .as("проверка «это хеш» по одному лишь префиксу пропускает ровно то, что"
                        + " отказывается принимать: {noop} разрешается в NoOpPasswordEncoder, и"
                        + " сервис поднялся бы, сверяя пароль открытым текстом прямо из"
                        + " конфигурации развёртывания")
                .hasStackTraceContaining("does not hash anything");
    }

    @Test
    @DisplayName("FAPI-11.1: без действительных учётных данных отклоняется каждый путь, включая чтение")
    void everyPathIncludingReadsIsRefusedWithoutCredentials() {
        try (ConfigurableApplicationContext context = startSurface()) {
            List<String> paths = List.of(
                    "/api/admin/flows",
                    "/api/admin/flows/" + UUID.randomUUID(),
                    "/api/admin/flows/" + UUID.randomUUID() + "/configuration",
                    "/api/admin/flows/" + UUID.randomUUID() + "/state",
                    "/v3/api-docs");

            for (String path : paths) {
                assertThat(unauthenticated(context, path).statusCode())
                        .as("путь %s", path)
                        .isEqualTo(401);
            }
            assertThat(flowRows(context))
                    .as("ни одно состояние потока не изменилось и не прочиталось")
                    .isZero();
        }
    }

    @Test
    @DisplayName("UI-1.2: при выключенной поверхности оболочка не отдаётся — порт не слушается вовсе")
    void withoutTheSurfaceTheShellIsNotServedEither() {
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(Application.class)
                .properties(databaseProperties())
                .run()) {

            assertThat(context)
                    .as("оболочка поднимается вместе с поверхностью и ни по чему иному (Р7)")
                    .isNotInstanceOf(WebApplicationContext.class);
        }
    }

    @Test
    @DisplayName("UI-1.1: при включённой поверхности оболочка отдаётся тем же процессом")
    void withTheSurfaceEnabledTheShellIsServedByTheSameProcess() {
        try (ConfigurableApplicationContext context = startSurface()) {
            HttpResponse<String> shell = unauthenticated(context, "/ui/index.html");

            assertThat(shell.statusCode())
                    .as("статический ресурс оболочки отдаётся тем же процессом, без отдельного сервиса")
                    .isEqualTo(200);
            assertThat(shell.body()).contains("Оболочка управления потоками");
        }
    }

    @Test
    @DisplayName("FAPI-11.4: ресурс оболочки отдаётся без учётных данных")
    void aShellResourceIsServedWithoutCredentials() {
        try (ConfigurableApplicationContext context = startSurface()) {
            assertThat(unauthenticated(context, "/ui/index.html").statusCode()).isEqualTo(200);
            assertThat(unauthenticated(context, "/ui/app.js").statusCode()).isEqualTo(200);
            assertThat(unauthenticated(context, "/ui/favicon.svg").statusCode())
                    .as("значок вкладки браузер запрашивает ещё до входа")
                    .isEqualTo(200);
            assertThat(unauthenticated(context, "/webjars/monaco-editor/0.52.2/min/vs/loader.js").statusCode())
                    .as("редактор — тоже статический ресурс оболочки")
                    .isEqualTo(200);
        }
    }

    @Test
    @DisplayName("FAPI-11.3: отказ в аутентификации не несёт вызов встроенного диалога браузера")
    void anAuthenticationRefusalCarriesNoBrowserChallenge() {
        try (ConfigurableApplicationContext context = startSurface()) {
            HttpResponse<String> refused = unauthenticated(context, "/api/admin/flows");

            assertThat(refused.statusCode()).isEqualTo(401);
            assertThat(refused.headers().firstValue("WWW-Authenticate"))
                    .as("браузер, ответивший на такой вызов, запомнил бы учётные данные и прикладывал"
                            + " бы их к любому запросу сам — того же класса, что cookie")
                    .isEmpty();
            assertThat(authenticated(context, "/api/admin/flows").statusCode())
                    .as("клиент, предъявляющий учётные данные упреждающе, продолжает работать без"
                            + " изменений")
                    .isEqualTo(200);
        }
    }

    /**
     * Способы объявить, что путь доступен без учётных данных, — все, а не один.
     *
     * <p>Не по имени типа {@code SecurityFilterChain}: {@code app} по
     * необходимости объявляет бин этого типа, делегируя решение {@code
     * FlowAdminSecurity.chain(...)} — это проводка, а не авторство правил.
     *
     * <p>Но и одного {@code authorizeHttpRequests} мало: {@code
     * WebSecurityCustomizer} с {@code ignoring()} открывает пути <b>вообще вне
     * цепочки фильтров</b> — строго сильнее, чем правило внутри неё, — а вторая
     * цепочка, отобравшая себе пути через {@code securityMatcher}, решает за
     * первую, каких запросов та не увидит. Охранник, ищущий один способ из
     * трёх, зелен на двух оставшихся.
     */
    private static final Pattern[] AUTHORS_ACCESS_RULES = {
            Pattern.compile("\\.authorizeHttpRequests\\s*\\("),
            Pattern.compile("\\bWebSecurityCustomizer\\b"),
            Pattern.compile("\\.securityMatcher(s)?\\s*\\("),
            Pattern.compile("\\.ignoring\\s*\\(")
    };

    @Test
    @DisplayName("Р6: правила доступа объявляет только модуль api, остальные их не изобретают")
    void accessRulesAreAuthoredOnlyByTheApiModule() {
        List<Path> offenders = ProductionSources.matching(
                ProductionSources.outsideModule("api"), AUTHORS_ACCESS_RULES);

        assertThat(offenders)
                .as("правила доступа объявляет ровно один модуль, владеющий цепочкой фильтров (`api`);"
                        + " модуль со статикой (`ui`) или проводкой (`app`) своих правил не пишет (Р6)")
                .isEmpty();
    }

    @Test
    @DisplayName("FAPI-12.1: контракт описан машиночитаемо; страницы разбора инцидентов нет")
    void theContractIsDescribedWithoutShippingAnIncidentTriagePage() {
        try (ConfigurableApplicationContext context = startSurface()) {
            HttpResponse<String> description = authenticated(context, "/v3/api-docs");

            assertThat(description.statusCode()).isEqualTo(200);
            JsonNode paths = json(description).get("paths");
            assertThat(paths.fieldNames()).toIterable()
                    .as("описание порождается из самой реализации, поэтому разойтись с поведением"
                            + " ему не на чем")
                    .contains("/api/admin/flows", "/api/admin/flows/{flowId}/state");

            // Оба пути, принимающих документ, — вместе с методом: у одного и того
            // же пути есть и чтение, и запись, и схему тела несёт вторая.
            for (String documentOperation : List.of(
                    "/api/admin/flows/{flowId}/configuration put",
                    "/api/admin/flows/{flowId}/configuration/validate post")) {
                String[] pathAndMethod = documentOperation.split(" ");
                JsonNode operation = paths.get(pathAndMethod[0]).get(pathAndMethod[1]);
                assertThat(operation.at("/requestBody/content/application~1json/schema/type").asText())
                        .as("тело этих путей читается как String — строгому разбору нужен исходный"
                                + " текст (FAPI-14), — но контракт обязан описывать документ потока"
                                + " объектом: по схеме `type: string` порождённый клиент отправил бы"
                                + " документ строкой JSON и получил бы отказ (%s)", documentOperation)
                        .isEqualTo("object");
            }

            assertThat(authenticated(context, "/swagger-ui/index.html").statusCode())
                    .as("FAPI-12 больше не запрещает страницу интерфейса вообще — она запрещала её"
                            + " ради N8, а N8 сужен до разбора инцидентов (operator-console) и"
                            + " управления жизненным циклом потока не касается. Swagger UI при этом"
                            + " по-прежнему не поставляется: в каталоге версий выбран артефакт -api,"
                            + " а не -ui, и это решение этот change не отменяет")
                    .isEqualTo(404);
        }
    }

    @Test
    @DisplayName("FAPI-1.2: документ, лежащий в файловой системе, конфигурацией потока не становится")
    void aDocumentOnDiskConfiguresNothing() {
        // Предпосылка: в репозитории действительно лежит валидный документ
        // потока — тот самый, который оператор понесёт руками.
        assertThat(Files.exists(ShippedFlow.root().resolve("config/flows/sfera-tfs-products/flow.json")))
                .as("иначе этот тест ничего не утверждает")
                .isTrue();

        try (ConfigurableApplicationContext context = startSurface()) {
            assertThat(flowRows(context))
                    .as("«положить файл и перезапустить» не работает и никогда не работало:"
                            + " конфигурация потока изменяется только через поверхность")
                    .isZero();
            assertThat(json(authenticated(context, "/api/admin/flows"))).isEmpty();
        }
    }

    @Test
    @DisplayName("UI-9 / задача 7.4: пилотный документ (447 строк, одна выборка) проверяется и"
            + " сохраняется целиком через тот же путь, что использует оболочка")
    void thePilotFlowDocumentIsValidatedAndSavedThroughTheSurfaceWholesale() {
        try (ConfigurableApplicationContext context = startSurface()) {
            JsonNode pilotDocumentJson = ShippedFlow.productsDocument();
            String pilotDocument = pilotDocumentJson.toString();
            UUID flowId = UUID.fromString(
                    json(authenticated(context, "POST", "/api/admin/flows", null)).get("flowId").asText());
            try {
                HttpResponse<String> validated = authenticated(context, "POST",
                        "/api/admin/flows/" + flowId + "/configuration/validate", pilotDocument);
                assertThat(validated.statusCode())
                        .as("документ, ради которого вся оболочка и делается (447 строк, одна"
                                + " выборка), должен пройти ровно тот путь проверки, который"
                                + " использует её кнопка «Проверить»: " + validated.body())
                        .isEqualTo(200);

                HttpResponse<String> saved = authenticated(
                        context, "PUT", "/api/admin/flows/" + flowId + "/configuration", pilotDocument);
                assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);

                HttpResponse<String> readBack = authenticated(
                        context, "GET", "/api/admin/flows/" + flowId + "/configuration", null);
                assertThat(json(readBack))
                        .as("документ, отправленный оболочкой, читается обратно семантически тем же —"
                                + " ровно тем, что показывает редактор после сохранения")
                        .isEqualTo(pilotDocumentJson);
            } finally {
                // Настроенный поток нельзя удалить путём поверхности (FAPI-9.2) —
                // и этого теста ради удалять его не следует. Убрано напрямую,
                // чтобы не оставить строку, на отсутствие которой полагаются
                // соседние тесты этого класса, делящие один контейнер Postgres, —
                // и в finally, чтобы отказ любого утверждения выше не утянул за
                // собой каскад падений, по которым причину уже не восстановить.
                context.getBean(DSLContext.class).execute("delete from flow where id = ?", flowId);
            }
        }
    }

    // ----------------------------------------------------------------- утилиты

    private ConfigurableApplicationContext startSurface() {
        return new SpringApplicationBuilder(Application.class)
                .properties(concat(databaseProperties(),
                        "tasksyncronizer.admin-api.enabled=true",
                        "tasksyncronizer.admin-api.username=" + OPERATOR,
                        "tasksyncronizer.admin-api.password-hash={bcrypt}"
                                + new BCryptPasswordEncoder().encode(PASSWORD),
                        "server.port=0"))
                .run();
    }

    private static String[] databaseProperties() {
        return new String[] {
                "spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "spring.datasource.username=" + POSTGRES.getUsername(),
                "spring.datasource.password=" + POSTGRES.getPassword()
        };
    }

    private static String[] concat(String[] first, String... rest) {
        String[] all = new String[first.length + rest.length];
        System.arraycopy(first, 0, all, 0, first.length);
        System.arraycopy(rest, 0, all, first.length, rest.length);
        return all;
    }

    private HttpResponse<String> unauthenticated(ConfigurableApplicationContext context, String path) {
        return send(context, path, null);
    }

    private HttpResponse<String> authenticated(ConfigurableApplicationContext context, String path) {
        return send(context, "GET", path, null, Base64.getEncoder().encodeToString(
                (OPERATOR + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8)));
    }

    /** Тот же путь, что и оболочка использует для проверки и сохранения документа — методом и телом. */
    private HttpResponse<String> authenticated(
            ConfigurableApplicationContext context, String method, String path, String body) {
        return send(context, method, path, body, Base64.getEncoder().encodeToString(
                (OPERATOR + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8)));
    }

    private HttpResponse<String> send(
            ConfigurableApplicationContext context, String path, String credentials) {
        return send(context, "GET", path, null, credentials);
    }

    private HttpResponse<String> send(
            ConfigurableApplicationContext context, String method, String path, String body, String credentials) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:"
                + context.getEnvironment().getRequiredProperty("local.server.port") + path));
        if (credentials != null) {
            request.header("Authorization", "Basic " + credentials);
        }
        HttpRequest.BodyPublisher publisher = body != null
                ? HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)
                : HttpRequest.BodyPublishers.noBody();
        request.method(method, publisher);
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        try {
            return http.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static int flowRows(ConfigurableApplicationContext context) {
        return context.getBean(DSLContext.class)
                .fetchSingle("select count(*) from flow").get(0, Integer.class);
    }

    private static JsonNode json(HttpResponse<String> response) {
        try {
            return MAPPER.readTree(response.body());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
