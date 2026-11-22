package org.tasksyncronizer.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.tasksyncronizer.core.flowadmin.FlowState;
import org.tasksyncronizer.core.pair.PairState;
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
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Что опубликованное описание публичной группы говорит о методе поиска пары
 * (PUB-2.4, PUB-3 — PUB-5, PUB-7).
 *
 * <p>Описание — то, по чему потребитель пишет или порождает клиента, поэтому
 * проверяется оно, а не аннотации: springdoc выводит схему из объявленного
 * типа метода, и метод, возвращающий {@code ResponseEntity<?>}, публиковал
 * тело {@code 200} голым {@code object} — контракт, по которому структуру
 * ответа не узнать, при зелёных тестах самого ответа.
 *
 * <p>На собранном приложении с одной включённой публичной группой: так
 * описание собирается ровно тем, что развёртывание отдаёт.
 */
@Testcontainers
class PublicApiDescriptionTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String SEARCH = "/paths/~1api~1public~1v1~1pairs/get";

    private static ConfigurableApplicationContext context;
    private static JsonNode description;

    @BeforeAll
    static void readTheDescription() {
        context = new SpringApplicationBuilder(Application.class)
                .properties(
                        "spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                        "spring.datasource.username=" + POSTGRES.getUsername(),
                        "spring.datasource.password=" + POSTGRES.getPassword(),
                        "tasksyncronizer.public-api.enabled=true",
                        "server.port=0")
                .run();
        HttpResponse<String> response = get("/v3/api-docs/public");
        assertThat(response.statusCode()).isEqualTo(200);
        description = json(response.body());
    }

    @AfterAll
    static void close() {
        if (context != null) {
            context.close();
        }
    }

    @Test
    @DisplayName("PUB-3: оба параметра поиска описаны в контракте обязательными")
    void bothSearchParametersAreRequired() {
        List<String> required = new ArrayList<>();
        description.at(SEARCH + "/parameters").forEach(parameter -> {
            if (parameter.path("required").asBoolean()) {
                required.add(parameter.path("name").asText());
            }
        });
        assertThat(required)
                .as("контроллер принимает параметры необязательными только ради собственных кодов"
                        + " причины (PUB-3.2, PUB-3.3); клиент, порождённый по описанию, где они"
                        + " необязательны, вправе их не слать и получает 400")
                .containsExactlyInAnyOrder("system", "identifier");
    }

    @Test
    @DisplayName("PUB-7: схемы названы именами контракта, а не классов реализации")
    void schemasCarryTheContractsNames() {
        assertThat(fieldNames(description.at("/components/schemas")))
                .as("имя схемы — имя класса в порождённом клиенте; переименование класса реализации"
                        + " не должно молча менять его у потребителя")
                .containsExactlyInAnyOrder("PairSearchResult", "RecordPair", "SystemRecordId",
                        "ApiError", "Violation");
        assertThat(description.at(SEARCH + "/responses/200/content/application~1json/schema/$ref").asText())
                .isEqualTo("#/components/schemas/PairSearchResult");
    }

    @Test
    @DisplayName("PUB-4: тело 200 описано структурой ответа, а не голым объектом")
    void theAnswerIsDescribedByItsStructure() {
        JsonNode content = description.at(SEARCH + "/responses/200/content");
        assertThat(fieldNames(content))
                .as("ответ — JSON, а не «что угодно»")
                .containsExactly("application/json");

        JsonNode answer = resolve(content.at("/application~1json/schema"));
        assertThat(fieldNames(answer.path("properties"))).containsExactlyInAnyOrder("pairs", "total");
        assertThat(texts(answer.path("required"))).containsExactlyInAnyOrder("pairs", "total");
        assertThat(answer.at("/properties/total/type").asText()).isEqualTo("integer");
        assertThat(answer.at("/properties/pairs/type").asText()).isEqualTo("array");

        JsonNode pair = resolve(answer.at("/properties/pairs/items"));
        assertThat(fieldNames(pair.path("properties")))
                .as("ни идентификатора пары, ни выборки, ни меток сторон, ни инцидентов (PUB-4)")
                .containsExactlyInAnyOrder("flowId", "flowState", "pairState", "stateEnteredAt", "ids");
        assertThat(texts(pair.path("required")))
                .as("каждое поле элемента присутствует всегда")
                .containsExactlyInAnyOrder("flowId", "flowState", "pairState", "stateEnteredAt", "ids");
        assertThat(pair.at("/properties/flowId/format").asText()).isEqualTo("uuid");
        assertThat(pair.at("/properties/stateEnteredAt/format").asText())
                .as("момент — строкой ISO-8601")
                .isEqualTo("date-time");
        assertThat(pair.at("/properties/ids/type").asText()).isEqualTo("array");

        JsonNode id = resolve(pair.at("/properties/ids/items"));
        assertThat(fieldNames(id.path("properties"))).containsExactlyInAnyOrder("system", "id");
        assertThat(texts(id.path("required")))
                .as("номер стороны без записи отдаётся null, а не опускается (PUB-4.2)")
                .containsExactlyInAnyOrder("system", "id");
        assertThat(types(id.at("/properties/system"))).containsExactly("string");
        assertThat(types(id.at("/properties/id"))).containsExactlyInAnyOrder("string", "null");
    }

    @Test
    @DisplayName("PUB-5/PUB-7: состояния — строки с перечнем известных значений, но не закрытый enum")
    void statesAreOpenStringsNamingEveryKnownValue() {
        JsonNode pair = resolve(resolve(description.at(SEARCH
                + "/responses/200/content/application~1json/schema")).at("/properties/pairs/items"));

        for (var state : List.of(
                new State("flowState", names(FlowState.values())),
                new State("pairState", names(PairState.values())))) {
            JsonNode schema = pair.at("/properties/" + state.field());
            assertThat(types(schema)).as(state.field()).containsExactly("string");
            assertThat(schema.has("enum"))
                    .as("%s: enum в схеме закрыт — порождённый по нему клиент отвергает новое"
                            + " значение, которое PUB-7 объявляет совместимым изменением", state.field())
                    .isFalse();
            assertThat(schema.path("description").asText())
                    .as("%s: описание называет каждое значение, которое платформа отдаёт сейчас;"
                            + " появилось новое — допишите его в описание поля", state.field())
                    .contains(state.values().stream().map(value -> "`" + value + "`").toList());
        }
    }

    @Test
    @DisplayName("PUB-3.2/PUB-3.3: отказ 400 описан телом ошибки с кодом причины")
    void theRefusalIsDescribedByTheErrorBody() {
        JsonNode refusal = description.at(SEARCH + "/responses/400");
        assertThat(refusal.path("description").asText())
                .as("коды причин называет ответ метода, а не общая схема отказа всех поверхностей")
                .contains("UNKNOWN_SYSTEM", "EMPTY_IDENTIFIER");
        assertThat(fieldNames(refusal.path("content"))).containsExactly("application/json");

        JsonNode error = resolve(refusal.at("/content/application~1json/schema"));
        assertThat(fieldNames(error.path("properties"))).contains("reason", "message");
        assertThat(texts(error.path("required"))).containsExactlyInAnyOrder("reason", "message");
    }

    // ----------------------------------------------------------------- утилиты

    private record State(String field, List<String> values) {
    }

    private static List<String> names(Enum<?>[] values) {
        return Arrays.stream(values).map(Enum::name).toList();
    }

    /** Схема по {@code $ref} — из компонентов того же описания. */
    private static JsonNode resolve(JsonNode schema) {
        String ref = schema.path("$ref").asText();
        if (ref.isEmpty()) {
            return schema;
        }
        JsonNode target = description.at(ref.substring(1));
        assertThat(target.isMissingNode()).as("ссылка %s ведёт в никуда", ref).isFalse();
        return target;
    }

    /** Тип схемы как список: OpenAPI 3.1 пишет допустимый null вторым типом. */
    private static List<String> types(JsonNode schema) {
        JsonNode type = schema.path("type");
        return type.isArray() ? texts(type) : List.of(type.asText());
    }

    private static List<String> texts(JsonNode array) {
        List<String> texts = new ArrayList<>();
        array.forEach(element -> texts.add(element.asText()));
        return texts;
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    private static HttpResponse<String> get(String path) {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:"
                + context.getEnvironment().getRequiredProperty("local.server.port") + path)).GET().build();
        try {
            return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static JsonNode json(String body) {
        try {
            return MAPPER.readTree(body);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
