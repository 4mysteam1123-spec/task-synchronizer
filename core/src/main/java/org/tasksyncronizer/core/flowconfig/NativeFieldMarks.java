package org.tasksyncronizer.core.flowconfig;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Читает из схемы секции (FC-4) те её места, значение которых — нативное имя
 * поля внешней системы, и выдаёт их образцами указателей (FC-9).
 *
 * <p>Два собственных ключевых слова, и оба объявляет <b>только</b> схема самой
 * секции — форму секции знает её владелец, и место, где эта форма описана,
 * ровно одно:
 *
 * <ul>
 *   <li>{@code "x-nativeField": true} — на подсхеме <em>значения</em>, которое
 *       и есть нативное имя;</li>
 *   <li>{@code "x-flowSide": true} — на подсхеме, чьё <em>положение</em> в
 *       указателе занято меткой стороны потока (D79). В образце на её месте
 *       стоит {@code {side}}.</li>
 * </ul>
 *
 * <p>Ни то, ни другое не влияет на валидацию: незнакомые ключевые слова JSON
 * Schema игнорирует, и правила о нативном имени платформа выразить не может —
 * схему внешней системы она не читает (D9 и D10 сняты).
 *
 * <p>Пометка читается и на самом узле, и на подсхеме, куда ведёт его
 * {@code $ref}: в 2020-12 соседи {@code $ref} применяются, так что
 * {@code {"$ref": "#/$defs/nativeName", "x-nativeField": true}} — законная
 * запись, и потерять её значило бы потерять помеченное место молча — без
 * подсказок по нему, без записи в журнале и без расхождения в валидации,
 * которым это можно было бы заметить.
 *
 * <p>Образец — указатель, в котором положение с неизвестным заранее именем
 * записано звёздочкой: {@code /{side}/read/*} накрывает и {@code /A/read/title},
 * и {@code /B/read/assignee}. Он относителен корню секции; куда секция
 * крепится, знает тот, кто её монтирует, а не она сама.
 */
final class NativeFieldMarks {

    static final String NATIVE_FIELD = "x-nativeField";
    static final String FLOW_SIDE = "x-flowSide";

    /** Положение, имя которого заранее не известно: ключ объекта или элемент массива. */
    static final String ANY = "*";

    /** Положение, которое занято меткой стороны потока. */
    static final String SIDE = "{side}";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * Ветви, внутри которых значение документа действительно стоит. {@code if}
     * и {@code not} сюда не входят: там записано условие о значении, а не
     * место, где значение лежит.
     */
    private static final List<String> APPLICABLE_BRANCHES = List.of("oneOf", "anyOf", "allOf", "then", "else");

    private final JsonNode root;
    private final Set<String> found = new LinkedHashSet<>();
    /** {@code $ref}, стоящие на текущем пути, — иначе рекурсивная схема зациклила бы обход. */
    private final Deque<String> resolving = new ArrayDeque<>();

    private NativeFieldMarks(JsonNode root) {
        this.root = root;
    }

    /**
     * @param schemaJson схема секции, как её зарегистрировала способность
     * @return образцы указателей относительно корня секции, в порядке обхода
     *         схемы; пусто, если секция не пометила ни одного места
     */
    static List<String> in(String schemaJson) {
        JsonNode schema;
        try {
            schema = MAPPER.readTree(schemaJson);
        } catch (Exception e) {
            // Схему уже скомпилировал SectionDescriptor: сюда неразбираемый
            // текст не доходит, и молчать об обратном незачем.
            throw new IllegalArgumentException("Not a usable JSON Schema: " + e.getMessage(), e);
        }
        NativeFieldMarks marks = new NativeFieldMarks(schema);
        marks.walk(schema, "");
        return List.copyOf(marks.found);
    }

    private void walk(JsonNode node, String pointer) {
        if (node == null || !node.isObject()) {
            return;
        }
        if (node.path(NATIVE_FIELD).asBoolean(false)) {
            found.add(pointer);
        }
        JsonNode resolved = resolve(node);
        if (resolved == null) {
            return;
        }
        if (resolved.path(NATIVE_FIELD).asBoolean(false)) {
            found.add(pointer);
        }

        JsonNode properties = resolved.get("properties");
        if (properties != null && properties.isObject()) {
            for (Map.Entry<String, JsonNode> property : properties.properties()) {
                walk(property.getValue(), pointer + '/' + segmentOf(property.getKey(), property.getValue()));
            }
        }
        for (String keyword : List.of("additionalProperties", "items", "contains", "unevaluatedProperties")) {
            JsonNode child = resolved.get(keyword);
            if (child != null && child.isObject()) {
                walk(child, pointer + '/' + ANY);
            }
        }
        for (String keyword : List.of("patternProperties", "prefixItems")) {
            JsonNode children = resolved.get(keyword);
            if (children != null) {
                children.forEach(child -> walk(child, pointer + '/' + ANY));
            }
        }
        for (String branch : APPLICABLE_BRANCHES) {
            JsonNode child = resolved.get(branch);
            if (child == null) {
                continue;
            }
            if (child.isArray()) {
                child.forEach(alternative -> walk(alternative, pointer));
            } else if (child.isObject()) {
                walk(child, pointer);
            }
        }

        if (resolved != node) {
            resolving.pop();
        }
    }

    /**
     * Положение свойства в образце: обычно его имя, а у подсхемы, помеченной
     * {@link #FLOW_SIDE}, — {@link #SIDE}. Смотреть надо на подсхему, а не на
     * имя: сторон две ({@code A} и {@code B}), обе ссылаются на одно
     * определение, и пометка стоит в нём одном — либо, что тоже законно,
     * соседом того самого {@code $ref}.
     */
    private String segmentOf(String property, JsonNode schema) {
        if (schema != null && schema.path(FLOW_SIDE).asBoolean(false)) {
            return SIDE;
        }
        JsonNode resolved = resolveWithoutTracking(schema);
        if (resolved != null && resolved.path(FLOW_SIDE).asBoolean(false)) {
            return SIDE;
        }
        return escape(property);
    }

    /**
     * @return подсхема, на которую ссылается {@code $ref}, — или сам узел, если
     *         ссылки нет; {@code null}, если ссылка уже стоит на текущем пути
     *         (рекурсивная схема) или указывает наружу документа
     */
    private JsonNode resolve(JsonNode node) {
        JsonNode ref = node.get("$ref");
        if (ref == null || !ref.isTextual()) {
            return node;
        }
        String pointer = ref.asText();
        if (resolving.contains(pointer)) {
            return null;
        }
        JsonNode target = target(pointer);
        if (target == null) {
            return null;
        }
        resolving.push(pointer);
        return target;
    }

    /** То же разрешение, но без следа на пути: только чтобы прочитать пометку. */
    private JsonNode resolveWithoutTracking(JsonNode node) {
        if (node == null || !node.isObject()) {
            return node;
        }
        JsonNode ref = node.get("$ref");
        if (ref == null || !ref.isTextual()) {
            return node;
        }
        return target(ref.asText());
    }

    /**
     * Только ссылки внутрь этого же документа: схема секции — самостоятельный
     * ресурс, и ссылка наружу здесь означала бы описание, которого у платформы
     * нет.
     */
    private JsonNode target(String pointer) {
        if (!pointer.startsWith("#")) {
            return null;
        }
        String path = pointer.substring(1);
        if (path.isEmpty()) {
            return root;
        }
        JsonNode target = root.at(path);
        return target.isMissingNode() ? null : target;
    }

    private static String escape(String segment) {
        return segment.replace("~", "~0").replace("/", "~1");
    }
}
