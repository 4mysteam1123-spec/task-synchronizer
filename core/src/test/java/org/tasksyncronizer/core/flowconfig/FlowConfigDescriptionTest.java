package org.tasksyncronizer.core.flowconfig;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * FAPI-15/Р2: описание конфигурационного документа — одна JSON Schema целого
 * документа, собранная из того же реестра, по которому идёт валидация.
 *
 * <p>Собранная схема — <b>чтение</b>, а не второй путь проверки: она ни к
 * одному документу не применяется. Проверяется здесь её состав, потому что
 * именно им пользуется редактор, подсказывая ключи и значения.
 */
class FlowConfigDescriptionTest {

    /** conflict-resolution's `master`, как оно его зарегистрирует (F14). */
    private static final SectionDescriptor MASTER = SectionDescriptor.of("master", SectionLevel.FLOW, """
            {"type": "string", "enum": ["A", "B"], "description": "Кто главный"}
            """);

    private static final SectionDescriptor MAPPINGS = SectionDescriptor.of(
            "mappings", SectionLevel.SELECTION,
            JsonSchemas.readResource("/mapping/mappings-schema.json"));

    @Test
    void anEmptyRegistryDescribesTheEnvelopeAlone() {
        JsonNode schema = FlowConfigDescription.of(SectionSchemaRegistry.empty()).schema();

        assertThat(schema.path("properties").properties())
                .extracting(Map.Entry::getKey)
                .containsExactly("sides", "selections");
        assertThat(FlowConfigDescription.of(SectionSchemaRegistry.empty()).nativeFieldLocations()).isEmpty();
    }

    /** FAPI-15.1: каждая зарегистрированная секция стоит на своём уровне. */
    @Test
    void eachSectionSitsAtTheLevelItRegisteredFor() {
        JsonNode schema = FlowConfigDescription.of(SectionSchemaRegistry.of(MASTER, MAPPINGS)).schema();

        assertThat(schema.path("properties").has("master")).isTrue();
        assertThat(schema.path("properties").has("mappings")).isFalse();

        JsonNode selection = schema.at("/properties/selections/additionalProperties");
        assertThat(selection.path("properties").has("mappings")).isTrue();
        assertThat(selection.path("properties").has("master")).isFalse();
    }

    /**
     * Р2: конверт не закрывает ни корень, ни поддерево выборки — их состав
     * определяет реестр. Собранная схема закрывает оба перечнем
     * зарегистрированных ключей: иначе неизвестный ключ, который поверхность
     * отвергает по имени (FC-4), выглядел бы в редакторе допустимым.
     */
    @Test
    void theAssembledSchemaClosesTheRootAndTheSelectionSubtree() {
        JsonNode schema = FlowConfigDescription.of(SectionSchemaRegistry.of(MASTER, MAPPINGS)).schema();

        assertThat(schema.path("additionalProperties").asBoolean(true)).isFalse();
        assertThat(schema.at("/properties/selections/additionalProperties/additionalProperties")
                .asBoolean(true)).isFalse();
    }

    /**
     * Ссылка внутрь схемы секции обязана продолжать указывать на своё
     * определение и после вставки: иначе {@code #/$defs/side} разрешался бы
     * против корня собранной схемы, где такого определения нет, и подсказок по
     * половине секции просто не было бы.
     */
    @Test
    void aSectionsInternalReferencesStillResolveAfterEmbedding() {
        JsonNode schema = FlowConfigDescription.of(SectionSchemaRegistry.of(MAPPINGS)).schema();

        JsonNode mappings = schema.at("/properties/selections/additionalProperties/properties/mappings");
        String ref = mappings.path("$ref").asText();
        assertThat(ref).isNotEmpty();
        assertThat(schema.at(ref.substring(1)).isMissingNode()).isFalse();

        JsonNode sideRef = schema.at(ref.substring(1) + "/properties/A/$ref");
        assertThat(sideRef.isMissingNode()).isFalse();
        assertThat(schema.at(sideRef.asText().substring(1)).path("x-flowSide").asBoolean(false)).isTrue();
    }

    /** FAPI-15.5: места нативных имён названы образцами указателей от корня документа. */
    @Test
    void nativeFieldPlacesArePointerPatternsRootedAtTheDocument() {
        FlowConfigDescription description =
                FlowConfigDescription.of(SectionSchemaRegistry.of(MASTER, MAPPINGS));

        assertThat(description.nativeFieldLocations()).containsExactly(
                "/selections/*/mappings/{side}/read/*",
                "/selections/*/mappings/{side}/read/*/*/nativeField",
                "/selections/*/mappings/{side}/read/*/*/nativeFields/*",
                "/selections/*/mappings/{side}/write/*",
                "/selections/*/mappings/{side}/write/*/*/nativeField");
    }

    /** FAPI-15.6: ни одна секция не пометила ничего — перечень пуст, описание отдаётся как обычно. */
    @Test
    void anUnmarkedDeploymentNamesNoPlacesAndStillDescribesTheDocument() {
        FlowConfigDescription description = FlowConfigDescription.of(SectionSchemaRegistry.of(MASTER));

        assertThat(description.nativeFieldLocations()).isEmpty();
        assertThat(description.schema().path("properties").has("master")).isTrue();
    }

    /** Секция уровня потока помечает свои места от корня документа, без обхода выборки. */
    @Test
    void aFlowLevelSectionsPlacesAreRootedAtTheFlow() {
        SectionDescriptor credentialsFreeSection = SectionDescriptor.of("probe", SectionLevel.FLOW, """
                {"type": "object", "properties": {"field": {"type": "string", "x-nativeField": true}}}
                """);

        assertThat(FlowConfigDescription.of(SectionSchemaRegistry.of(credentialsFreeSection))
                .nativeFieldLocations()).containsExactly("/probe/field");
    }
}
