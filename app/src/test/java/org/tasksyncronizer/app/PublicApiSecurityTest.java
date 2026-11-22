package org.tasksyncronizer.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Открытость публичной группы при любой комбинации поверхностей и то, что она
 * не открывает ничего чужого (PUB-1, PUB-2, FAPI-11).
 *
 * <p>На собранном приложении: какая цепочка фильтров забирает запрос, заводится
 * ли учётная запись и отказывается ли сервис стартовать — свойства
 * развёртывания, над контроллером в одиночку не наблюдаемые.
 *
 * <p><b>Неверный {@code Basic} проверяется отдельно, и это главный случай.</b>
 * {@code permitAll} в общей цепочке пропускает запрос без заголовка и отвечает
 * {@code 401} на неверный: базовый фильтр стоит раньше проверки доступа
 * (измерено на задаче 1.2). Проверка «без заголовка» зелена и на таком
 * дефекте, а заметен он только у вызывающего, чей шлюз прикладывает свои
 * учётные данные ко всем запросам.
 */
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class PublicApiSecurityTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String OPERATOR = "operator";
    private static final String PASSWORD = "test-only-password";
    private static final String PAIRS = "/api/public/v1/pairs?system=sferaTasks&identifier=42";
    private static final String PUBLIC_DESCRIPTION = "/v3/api-docs/public";

    private final HttpClient http = HttpClient.newHttpClient();
    private ConfigurableApplicationContext context;

    @AfterEach
    void close() {
        if (context != null) {
            context.close();
        }
    }

    @Test
    @DisplayName("PUB-2.1/2.2: при включённой консоли публичный путь отвечает без заголовка, с неверным Basic и с Bearer")
    void thePublicPathIgnoresWhateverAuthorizationTheCallerAttaches() {
        context = start(false, true, true);

        assertThat(get(PAIRS, null).statusCode()).isEqualTo(200);
        assertThat(get(PAIRS, basic("someone", "wrong")).statusCode())
                .as("шлюз вызывающего прикладывает свои учётные данные ко всем запросам; отказ"
                        + " «неверные учётные данные» делал бы открытость зависящей от него")
                .isEqualTo(200);
        assertThat(get(PAIRS, "Bearer some.gateway.token").statusCode()).isEqualTo(200);
        assertThat(get(PAIRS, basic(OPERATOR, PASSWORD)).statusCode()).isEqualTo(200);
    }

    @Test
    @DisplayName("PUB-2.3/FAPI-11.1: закрытые пути того же развёртывания остаются закрытыми")
    void closedPathsOfTheSameDeploymentStayClosed() {
        context = start(true, true, true);

        for (String path : List.of("/api/console/pairs?identifier=42", "/api/admin/flows", "/v3/api-docs")) {
            assertThat(get(path, null).statusCode()).as("путь %s", path).isEqualTo(401);
            assertThat(get(path, basic("someone", "wrong")).statusCode()).as("путь %s", path).isEqualTo(401);
        }
        assertThat(get("/api/console/pairs?identifier=42", basic(OPERATOR, PASSWORD)).statusCode())
                .isEqualTo(200);
    }

    @Test
    @DisplayName("PUB-2.4: описание публичной группы отдаётся анонимно и не называет чужих путей")
    void thePublicDescriptionIsAnonymousAndNamesOnlyPublicPaths() {
        context = start(true, true, true);

        HttpResponse<String> description = get(PUBLIC_DESCRIPTION, null);

        assertThat(description.statusCode()).isEqualTo(200);
        JsonNode document = json(description);
        List<String> paths = new ArrayList<>();
        document.path("paths").fieldNames().forEachRemaining(paths::add);
        assertThat(paths).contains("/api/public/v1/pairs");
        assertThat(paths).allSatisfy(path -> assertThat(path).startsWith("/api/public/"));
        assertThat(document.path("info").path("description").asText())
                .as("правила совместимости версии записаны в описании контракта (PUB-7)")
                .contains("v2");
        assertThat(get(PUBLIC_DESCRIPTION, basic("someone", "wrong")).statusCode()).isEqualTo(200);
    }

    @Test
    @DisplayName("PUB-1.2/FAPI-11.5: только публичная группа — старт без учётных данных, всё прочее закрыто")
    void onlyThePublicGroupStartsWithoutAnAccountAndRefusesEverythingElse(CapturedOutput output) {
        context = start(false, false, true, false);

        assertThat(get(PAIRS, null).statusCode()).isEqualTo(200);
        assertThat(get(PUBLIC_DESCRIPTION, null).statusCode()).isEqualTo(200);
        for (String path : List.of("/api/console/pairs?identifier=42", "/api/admin/flows",
                "/ui/index.html", "/v3/api-docs")) {
            assertThat(get(path, null).statusCode()).as("путь %s", path).isEqualTo(403);
        }
        assertThat(context.getBeanNamesForType(UserDetailsService.class))
                .as("ни настроенной, ни сгенерированной учётной записи")
                .isEmpty();
        assertThat(output.getAll())
                .as("сгенерированный пароль в журнале — тот же класс дефекта, что известный")
                .doesNotContainIgnoringCase("generated security password");
    }

    @Test
    @DisplayName("FAPI-11.2: консоль без учётных данных по-прежнему не стартует, и публичная группа этого не меняет")
    void theConsoleWithoutCredentialsStillRefusesToStart() {
        assertThatThrownBy(() -> start(false, true, true, false))
                .hasStackTraceContaining("tasksyncronizer.admin-api.username");
    }

    @Test
    @DisplayName("PUB-1.1: публичная группа не включена — её пути не отвечают, консоль отвечает")
    void withoutTheSettingThePublicPathsDoNotAnswer() {
        context = start(false, true, false);

        assertThat(get(PAIRS, basic(OPERATOR, PASSWORD)).statusCode()).isEqualTo(404);
        assertThat(get(PUBLIC_DESCRIPTION, basic(OPERATOR, PASSWORD)).statusCode()).isEqualTo(404);
        assertThat(get(PAIRS, null).statusCode())
                .as("без группы её адрес — обычный закрытый путь")
                .isEqualTo(401);
        assertThat(get("/api/console/pairs?identifier=42", basic(OPERATOR, PASSWORD)).statusCode())
                .isEqualTo(200);
    }

    // ----------------------------------------------------------------- утилиты

    private ConfigurableApplicationContext start(boolean admin, boolean console, boolean publicApi) {
        return start(admin, console, publicApi, true);
    }

    private ConfigurableApplicationContext start(
            boolean admin, boolean console, boolean publicApi, boolean credentials) {

        List<String> properties = new ArrayList<>(List.of(
                "spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "spring.datasource.username=" + POSTGRES.getUsername(),
                "spring.datasource.password=" + POSTGRES.getPassword(),
                "tasksyncronizer.admin-api.enabled=" + admin,
                "tasksyncronizer.console.enabled=" + console,
                "tasksyncronizer.public-api.enabled=" + publicApi,
                "server.port=0"));
        if (credentials) {
            properties.add("tasksyncronizer.admin-api.username=" + OPERATOR);
            properties.add("tasksyncronizer.admin-api.password-hash={bcrypt}"
                    + new BCryptPasswordEncoder().encode(PASSWORD));
        }
        return new SpringApplicationBuilder(Application.class)
                .properties(properties.toArray(String[]::new))
                .run();
    }

    private static String basic(String username, String password) {
        return "Basic " + Base64.getEncoder()
                .encodeToString((username + ":" + password).getBytes(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> get(String path, String authorization) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:"
                + context.getEnvironment().getRequiredProperty("local.server.port") + path)).GET();
        if (authorization != null) {
            request.header("Authorization", authorization);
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

    private static JsonNode json(HttpResponse<String> response) {
        try {
            return MAPPER.readTree(response.body());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
