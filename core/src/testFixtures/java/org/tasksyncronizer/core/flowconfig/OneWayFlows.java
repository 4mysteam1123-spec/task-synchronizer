package org.tasksyncronizer.core.flowconfig;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Map;

/**
 * Документ, который тест пишет ради одного правила, дополненный до такого,
 * который путь сохранения принимает по правилам направления (MAP-21, MAP-22).
 *
 * <p>Тест правила о секции маппинга пишет одну сторону — ту, о которой он, — и
 * до {@code polled-sides} этого хватало. Теперь опрашиваемая сторона обязана
 * читать и иметь, куда везти, и такой документ отвергается не за то, что
 * проверяет тест. Дописывать каждому тесту вторую сторону значило бы, что
 * половина каждого фикстурного документа говорит о правиле, которое этот тест
 * не проверяет.
 *
 * <p>Дополнение не трогает ни одного поля теста: своя сторона объявляется
 * {@code polled: false} (единственная, которую объявить так вправе FC-11), и в
 * каждой выборке, объявившей маппинг, появляется одно отдельное поле —
 * {@value #COUNTERPART_FIELD}, — которое читает внешняя сторона и пишет своя.
 * Так поток переносит одно направление, внешнее → своё, ровно как боевые потоки
 * этого репозитория.
 */
public final class OneWayFlows {

    /** Поле, которым дополнение открывает направление; имя не совпадает ни с одним полем тестов. */
    public static final String COUNTERPART_FIELD = "one_way_counterpart";

    private OneWayFlows() {
    }

    /**
     * Копия {@code document}, дополненная до одностороннего потока.
     *
     * @param document документ со ровно одной стороной {@code own: true}
     */
    public static JsonNode carryingOneWay(JsonNode document) {
        ObjectNode copy = document.deepCopy();
        ObjectNode sides = (ObjectNode) copy.get("sides");
        String own = sides.properties().stream()
                .filter(side -> side.getValue().path("own").asBoolean(false))
                .map(Map.Entry::getKey)
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "a one-way flow needs its own side designated: " + document));
        String external = "A".equals(own) ? "B" : "A";
        ((ObjectNode) sides.get(own)).put("polled", false);

        copy.path("selections").properties().forEach(selection -> {
            JsonNode mappings = selection.getValue().get("mappings");
            if (!(mappings instanceof ObjectNode declared)) {
                return;
            }
            ObjectNode ownSide = objectUnder(declared, own);
            ObjectNode externalSide = objectUnder(declared, external);
            declare(ownSide);
            declare(externalSide);
            entry(objectUnder(externalSide, "read"), COUNTERPART_FIELD);
            entry(objectUnder(ownSide, "write"), "$");
        });
        return copy;
    }

    private static void declare(ObjectNode side) {
        objectUnder(side, "canonFields").putObject(COUNTERPART_FIELD).put("kind", "scalar");
    }

    private static void entry(ObjectNode section, String expression) {
        ArrayNode entries = section.putArray(COUNTERPART_FIELD);
        entries.addObject().put("nativeField", COUNTERPART_FIELD).put("expression", expression);
    }

    private static ObjectNode objectUnder(ObjectNode parent, String key) {
        JsonNode existing = parent.get(key);
        if (existing instanceof ObjectNode object) {
            return object;
        }
        return parent.putObject(key);
    }
}
