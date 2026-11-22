package org.tasksyncronizer.core.flowconfig;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Описание конфигурационного документа: конверт со вставленными в него схемами
 * всех зарегистрированных секций — как одна JSON Schema документа целиком
 * (FAPI-15) — и перечень мест, где ожидается нативное имя поля внешней системы
 * (FC-9).
 *
 * <p><b>Это чтение, а не второй путь проверки.</b> Собранная схема не
 * применяется ни к одному документу — ни здесь, ни у того, кто её получил:
 * валидация идёт единственной точкой входа ({@link FlowConfigValidator}) по
 * тому же реестру, и второе, более слабое описание документа зеленило бы то,
 * что сохранение отвергнет. Собирается описание из того же реестра и ниоткуда
 * больше, поэтому разойтись с валидацией ему не на чем.
 *
 * <p>Читателю описания не нужно знать, как секция крепится к уровню: секция
 * уровня потока стоит в корне, секция уровня выборки — внутри поддерева
 * выборки, и это факт о документе, у которого одно место.
 *
 * <p>Конверт закрывает {@code sides}, но не закрывает корень и поддерево
 * выборки: их состав определяет реестр, а не файл. Собранная схема закрывает
 * оба перечнем зарегистрированных ключей — иначе неизвестный ключ, который
 * сохранение отвергает по имени (FC-4), выглядел бы у читателя допустимым.
 */
public final class FlowConfigDescription {

    /** Куда вставляются схемы секций: одно определение на секцию, по её ключу. */
    private static final String SECTIONS_DEFS = "/$defs/sections/";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final ObjectNode schema;
    private final List<String> nativeFieldLocations;

    private FlowConfigDescription(ObjectNode schema, List<String> nativeFieldLocations) {
        this.schema = schema;
        this.nativeFieldLocations = nativeFieldLocations;
    }

    public static FlowConfigDescription of(SectionSchemaRegistry registry) {
        Objects.requireNonNull(registry, "registry");

        ObjectNode schema = envelope();
        schema.put("$id", "https://task-syncronizer/flowconfig/document");
        schema.put("title", "Flow configuration document");

        ObjectNode sections = schema.with("$defs").with("sections");
        ObjectNode flowLevel = schema.with("properties");
        ObjectNode selectionLevel = ((ObjectNode) schema.at("/properties/selections"))
                .with("additionalProperties").with("properties");

        List<String> locations = new ArrayList<>();
        for (SectionDescriptor descriptor : registry.descriptors()) {
            String key = descriptor.key();
            sections.set(key, embedded(descriptor, key));

            ObjectNode reference = MAPPER.createObjectNode()
                    .put("$ref", "#" + SECTIONS_DEFS + escape(key));
            boolean perSelection = descriptor.level() == SectionLevel.SELECTION;
            (perSelection ? selectionLevel : flowLevel).set(key, reference);

            String mountPoint = (perSelection ? "/selections/" + NativeFieldMarks.ANY : "") + "/" + escape(key);
            descriptor.nativeFieldPointerPatterns()
                    .forEach(pattern -> locations.add(mountPoint + pattern));
        }

        // Закрыть ровно то, что конверт оставил открытым, и ровно тем, что
        // реестр объявил: sides конверт закрывает сам.
        schema.put("additionalProperties", false);
        ((ObjectNode) schema.at("/properties/selections/additionalProperties"))
                .put("additionalProperties", false);

        return new FlowConfigDescription(schema, List.copyOf(locations));
    }

    /** Свежая разборка конверта: собранное описание правится на месте, общий узел был бы общим. */
    private static ObjectNode envelope() {
        try {
            return (ObjectNode) MAPPER.readTree(JsonSchemas.readResource(EnvelopeValidator.SCHEMA_RESOURCE));
        } catch (Exception e) {
            throw new IllegalStateException("The flow-config envelope schema is unreadable", e);
        }
    }

    /** Одна JSON Schema документа целиком. */
    public JsonNode schema() {
        return schema;
    }

    /**
     * Образцы указателей на места, где ожидается нативное имя поля внешней
     * системы, — от корня документа, с {@code {side}} на положении метки
     * стороны потока и {@code *} на положении, имя которого заранее не
     * известно (FAPI-15.5). Пусто, если ни одна секция ничего не пометила
     * (FAPI-15.6).
     */
    public List<String> nativeFieldLocations() {
        return nativeFieldLocations;
    }

    /**
     * Копия схемы секции, пригодная к вставке в чужой документ: ссылки внутрь
     * себя переписаны на новое место, а объявления собственного ресурса
     * ({@code $schema}, {@code $id}) сняты — вложенный ресурс внутри чужого
     * корня разрешался бы по-другому, чем разрешается сама секция.
     */
    private static JsonNode embedded(SectionDescriptor descriptor, String key) {
        JsonNode copy;
        try {
            copy = MAPPER.readTree(descriptor.schemaJson());
        } catch (Exception e) {
            // Схему уже скомпилировал сам дескриптор при регистрации.
            throw new IllegalStateException("Section '" + key + "' registered an unreadable schema", e);
        }
        if (copy instanceof ObjectNode root) {
            root.remove(List.of("$schema", "$id"));
        }
        rewriteLocalReferences(copy, "#" + SECTIONS_DEFS + escape(key));
        return copy;
    }

    /**
     * {@code "$ref": "#/$defs/side"} внутри секции обязан и после вставки
     * указывать на её собственное определение. Не переписанный, он разрешался
     * бы против корня собранной схемы — где такого определения нет, — и
     * читатель описания молча остался бы без половины секции.
     */
    private static void rewriteLocalReferences(JsonNode node, String prefix) {
        if (node.isArray()) {
            node.forEach(element -> rewriteLocalReferences(element, prefix));
            return;
        }
        if (!(node instanceof ObjectNode object)) {
            return;
        }
        JsonNode ref = object.get("$ref");
        if (ref != null && ref.isTextual() && ref.asText().startsWith("#")) {
            object.put("$ref", prefix + ref.asText().substring(1));
        }
        for (Map.Entry<String, JsonNode> property : List.copyOf(object.properties())) {
            if (!"$ref".equals(property.getKey())) {
                rewriteLocalReferences(property.getValue(), prefix);
            }
        }
    }

    private static String escape(String segment) {
        return segment.replace("~", "~0").replace("/", "~1");
    }
}
