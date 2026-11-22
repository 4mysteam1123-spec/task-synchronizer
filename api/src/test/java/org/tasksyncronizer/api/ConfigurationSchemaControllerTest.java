package org.tasksyncronizer.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.tasksyncronizer.core.flowconfig.JsonSchemas;
import org.tasksyncronizer.core.flowconfig.SectionDescriptor;
import org.tasksyncronizer.core.flowconfig.SectionLevel;
import org.tasksyncronizer.core.flowconfig.SectionSchemaRegistry;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * FAPI-15: описание конфигурационного документа публикуется поверхностью.
 *
 * <p>Требование поверхности, а не оболочки: описание наблюдаемо без единой
 * строки JavaScript — этим тестом в том числе — и полезно само по себе,
 * например в конвейере сборки, где документ проверяется перед выкаткой.
 *
 * <p>Аутентификации здесь нет намеренно, как и в остальных тестах этого
 * модуля: цепочка фильтров живёт в собранном приложении, и {@code
 * standaloneSetup} её не поднимает (FAPI-15.4 проверяется в {@code app}).
 */
class ConfigurationSchemaControllerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String PATH = "/api/admin/configuration-schema";

    /** Способность, зарегистрировавшая свою секцию, — та, которой поверхность не знает. */
    private static final SectionDescriptor MASTER = SectionDescriptor.of("master", SectionLevel.FLOW, """
            {"type": "string", "enum": ["A", "B"]}
            """);

    private static final SectionDescriptor MAPPINGS = SectionDescriptor.of(
            "mappings", SectionLevel.SELECTION,
            JsonSchemas.readResource("/mapping/mappings-schema.json"));

    @Test
    @DisplayName("FAPI-15.1: ответ — одна схема документа целиком")
    void theAnswerIsOneSchemaOfTheWholeDocument() throws Exception {
        JsonNode body = read(SectionSchemaRegistry.of(MASTER, MAPPINGS));

        JsonNode schema = body.path("schema");
        assertThat(schema.at("/properties/sides").isMissingNode()).isFalse();
        assertThat(schema.at("/properties/selections").isMissingNode()).isFalse();
        assertThat(schema.at("/properties/master").isMissingNode()).isFalse();
        assertThat(schema.at("/properties/selections/additionalProperties/properties/mappings")
                .isMissingNode()).isFalse();
    }

    @Test
    @DisplayName("FAPI-15.2: состав описания следует составу развёртывания, и поверхность для этого не правится")
    void aSectionRegisteredByTheDeploymentAppearsWithoutTouchingTheSurface() throws Exception {
        SectionDescriptor unknownToTheSurface = SectionDescriptor.of(
                "somethingNobodyWroteAControllerFor", SectionLevel.FLOW, """
                        {"type": "object", "properties": {"knob": {"type": "integer"}}}
                        """);

        JsonNode schema = read(SectionSchemaRegistry.of(unknownToTheSurface)).path("schema");

        assertThat(schema.at("/properties/somethingNobodyWroteAControllerFor").isMissingNode()).isFalse();
    }

    @Test
    @DisplayName("FAPI-15.3: описание не привязано к потоку")
    void theDescriptionIsTheSameWhereNoFlowExists() throws Exception {
        // Контроллер собран без службы жизненного цикла вовсе: описание
        // относится к развёртыванию, и зависеть от сохранённого документа ему
        // не на чем.
        JsonNode body = read(SectionSchemaRegistry.of(MASTER));

        assertThat(body.path("schema").at("/properties/master").isMissingNode()).isFalse();
    }

    @Test
    @DisplayName("FAPI-15.5: места нативных имён названы образцами указателей")
    void theNativeFieldPlacesAreNamedAsPointerPatterns() throws Exception {
        JsonNode locations = read(SectionSchemaRegistry.of(MAPPINGS)).path("nativeFieldLocations");

        assertThat(locations.isArray()).isTrue();
        assertThat(MAPPER.convertValue(locations, String[].class))
                .contains("/selections/*/mappings/{side}/read/*",
                        "/selections/*/mappings/{side}/write/*/*/nativeField");
    }

    @Test
    @DisplayName("FAPI-15.6: пометок нет — перечень пуст, описание отдаётся как обычно")
    void withoutMarksTheListIsEmptyAndTheDescriptionIsStillServed() throws Exception {
        JsonNode body = read(SectionSchemaRegistry.of(MASTER));

        assertThat(body.path("nativeFieldLocations")).isEmpty();
        assertThat(body.path("schema").at("/properties/sides").isMissingNode()).isFalse();
    }

    private static JsonNode read(SectionSchemaRegistry registry) throws Exception {
        MockMvc mvc = MockMvcBuilders
                .standaloneSetup(new ConfigurationSchemaController(registry))
                .build();
        String body = mvc.perform(get(PATH)).andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        return MAPPER.readTree(body);
    }
}
