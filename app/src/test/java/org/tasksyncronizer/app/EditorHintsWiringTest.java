package org.tasksyncronizer.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.context.WebApplicationContext;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Подсказки редактора со стороны развёртывания: описание документа (FAPI-15) и
 * каталог полей (FLD-5) — под тем же флагом веб-слоя и той же аутентификацией,
 * что и остальная поверхность.
 *
 * <p>Проверяется на собранном приложении, а не на контроллере: и то, что
 * описание собирается из секций, которые зарегистрировали <em>развёрнутые</em>
 * способности, и то, что цепочка фильтров закрывает новые пути, — свойства
 * развёртывания, и ни одно из них не наблюдалось бы над контроллером в
 * одиночку.
 */
@Testcontainers
class EditorHintsWiringTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String OPERATOR = "operator";
    private static final String PASSWORD = "test-only-password";

    private static final String SCHEMA_PATH = "/api/admin/configuration-schema";
    private static final String CATALOG_PATH = "/api/admin/field-catalogs/";

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    @DisplayName("FAPI-15.4 / FLD-5.1: без учётных данных отклоняются и описание, и каталог")
    void bothHintPathsAreRefusedWithoutCredentials() {
        try (ConfigurableApplicationContext context = startSurface(null)) {
            for (String path : List.of(SCHEMA_PATH, CATALOG_PATH + "msTfs")) {
                assertThat(unauthenticated(context, path).statusCode())
                        .as("путь %s несёт факт о развёртывании и закрыт той же аутентификацией,"
                                + " что и всё остальное (FAPI-11.1)", path)
                        .isEqualTo(401);
            }
        }
    }

    @Test
    @DisplayName("FLD-5.2 / FAPI-10: при выключенной поверхности ни описание, ни каталог не отдаются —"
            + " порт не слушается вовсе")
    void withTheSurfaceOffNoWebLayerComesUpForTheHints(@TempDir Path catalogs) {
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(Application.class)
                .properties(concat(databaseProperties(),
                        "tasksyncronizer.field-catalog.directory=" + catalogs))
                .run()) {

            assertThat(context)
                    .as("второго флага веб-слоя эта способность не заводит: объявленный каталог сам"
                            + " по себе порта не открывает")
                    .isNotInstanceOf(WebApplicationContext.class);
        }
    }

    @Test
    @DisplayName("FAPI-15.2: секция развёрнутой способности стоит в описании на своём уровне")
    void theSectionsOfDeployedCapabilitiesAppearInTheDescription() {
        try (ConfigurableApplicationContext context = startSurface(null)) {
            JsonNode body = json(authenticated(context, SCHEMA_PATH));
            JsonNode schema = body.path("schema");

            assertThat(schema.at("/properties/sides").isMissingNode()).isFalse();
            assertThat(schema.at("/properties/selections/additionalProperties/properties/mappings")
                    .isMissingNode())
                    .as("mapping-config зарегистрировала свою секцию, и поверхность для этого не"
                            + " правилась")
                    .isFalse();
            assertThat(schema.at("/properties/selections/additionalProperties/properties/scope")
                    .isMissingNode())
                    .as("как и flow-selection")
                    .isFalse();
            assertThat(MAPPER.convertValue(body.path("nativeFieldLocations"), String[].class))
                    .contains("/selections/*/mappings/{side}/read/*");
        }
    }

    @Test
    @DisplayName("FLD-1.1: место каталогов не объявлено — каталога нет, и больше ничего не меняется")
    void withNoCatalogDirectoryDeclaredEverySystemAnswersNotDeclared() {
        try (ConfigurableApplicationContext context = startSurface(null)) {
            JsonNode body = json(authenticated(context, CATALOG_PATH + "msTfs"));

            assertThat(body.path("state").asText()).isEqualTo("NOT_DECLARED");
            assertThat(authenticated(context, "/api/admin/flows").statusCode())
                    .as("ни одна другая операция не меняет поведения")
                    .isEqualTo(200);
        }
    }

    @Test
    @DisplayName("FLD-1.2/FLD-1.3: объявленный каталог читается для своей системы и только для неё")
    void aDeclaredCatalogIsReadForItsOwnSystemOnly(@TempDir Path catalogs) throws IOException {
        Files.writeString(catalogs.resolve("msTfs.json"), """
                {
                  "connector": "msTfs",
                  "origin": "docs/tfs-workitem-field-registry.md",
                  "capturedOn": "2026-02-14",
                  "fields": [{"nativeField": "System.Title", "title": "Заголовок"}]
                }
                """);

        try (ConfigurableApplicationContext context = startSurface(catalogs)) {
            JsonNode tfs = json(authenticated(context, CATALOG_PATH + "msTfs"));
            assertThat(tfs.path("state").asText()).isEqualTo("READ");
            assertThat(tfs.path("capturedOn").asText()).isEqualTo("2026-02-14");
            assertThat(tfs.path("verifiedAgainstLiveSystem").asBoolean(true)).isFalse();
            assertThat(tfs.at("/fields/0/nativeField").asText()).isEqualTo("System.Title");

            assertThat(json(authenticated(context, CATALOG_PATH + "sferaTasks")).path("state").asText())
                    .isEqualTo("NOT_DECLARED");
        }
    }

    @Test
    @DisplayName("FLD-2.1: негодный каталог не роняет развёртывание и не влияет на потоки")
    void anUnreadableCatalogStopsNothing(@TempDir Path catalogs) throws IOException {
        Files.writeString(catalogs.resolve("msTfs.json"), "{ это не JSON ");

        try (ConfigurableApplicationContext context = startSurface(catalogs)) {
            JsonNode body = json(authenticated(context, CATALOG_PATH + "msTfs"));

            assertThat(body.path("state").asText()).isEqualTo("UNREADABLE");
            assertThat(body.path("detail").asText()).isNotBlank();
            assertThat(authenticated(context, "/api/admin/flows").statusCode())
                    .as("подсказка — вспомогательная вещь: упавшая из-за неё синхронизация была бы"
                            + " несоразмерным отказом")
                    .isEqualTo(200);
        }
    }

    // ----------------------------------------------------------------- утилиты

    private ConfigurableApplicationContext startSurface(Path catalogDirectory) {
        String[] properties = concat(databaseProperties(),
                "tasksyncronizer.admin-api.enabled=true",
                "tasksyncronizer.admin-api.username=" + OPERATOR,
                "tasksyncronizer.admin-api.password-hash={bcrypt}"
                        + new BCryptPasswordEncoder().encode(PASSWORD),
                "server.port=0");
        if (catalogDirectory != null) {
            properties = concat(properties, "tasksyncronizer.field-catalog.directory=" + catalogDirectory);
        }
        return new SpringApplicationBuilder(Application.class).properties(properties).run();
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
        return send(context, path, Base64.getEncoder().encodeToString(
                (OPERATOR + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8)));
    }

    private HttpResponse<String> send(
            ConfigurableApplicationContext context, String path, String credentials) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:"
                + context.getEnvironment().getRequiredProperty("local.server.port") + path));
        if (credentials != null) {
            request.header("Authorization", "Basic " + credentials);
        }
        try {
            return http.send(request.GET().build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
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
