package org.tasksyncronizer.core.flowconfig;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * FC-9: секция вправе пометить в своей схеме места, значение которых —
 * нативное имя поля внешней системы, и сказать при этом, откуда берётся
 * сторона потока.
 *
 * <p>Пометка — сведение о смысле места, а не правило о нём: платформа не
 * читает схему внешней системы (D9 и D10 сняты), выразить правило о нативном
 * имени ей нечем, и валидация от пометок не меняется ни в одну сторону.
 */
class NativeFieldMarksTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * Третий аргумент {@code validate} — документ, из которого взято
     * поддерево: его читает зарегистрированная проверка секции, когда правило
     * выходит за пределы поддерева (MAP-3.9 — единственная такая). Ни одна из
     * двух секций этого теста проверки не регистрирует, поэтому сюда он не
     * доходит ни в каком виде.
     */
    private static final JsonNode NO_ENCLOSING_DOCUMENT = new ObjectMapper().createObjectNode();

    /** Секция формы `mappings`: сторона — ключ, под ним записи чтения. */
    private static final String MARKED_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "A": {"$ref": "#/$defs/side"},
                "B": {"$ref": "#/$defs/side"}
              },
              "$defs": {
                "side": {
                  "x-flowSide": true,
                  "type": "object",
                  "properties": {
                    "read": {
                      "type": "object",
                      "additionalProperties": {
                        "oneOf": [
                          {"type": "string", "x-nativeField": true},
                          {"type": "array", "items": {
                            "type": "object",
                            "properties": {
                              "nativeField": {"type": "string", "x-nativeField": true},
                              "when": {"type": "string"}
                            }
                          }}
                        ]
                      }
                    }
                  }
                }
              }
            }
            """;

    @Test
    void aMarkedSectionNamesEveryPlaceANativeFieldIsExpected() {
        SectionDescriptor marked =
                SectionDescriptor.of("mappings", SectionLevel.SELECTION, MARKED_SCHEMA);

        assertThat(marked.nativeFieldPointerPatterns()).containsExactly(
                "/{side}/read/*",
                "/{side}/read/*/*/nativeField");
    }

    /** FC-9.3: секция без пометок регистрируется и валидируется как прежде. */
    @Test
    void aSectionWithNoMarksNamesNoPlaces() {
        SectionDescriptor unmarked = SectionDescriptor.of("master", SectionLevel.FLOW, """
                {"type": "string", "enum": ["A", "B"]}
                """);

        assertThat(unmarked.nativeFieldPointerPatterns()).isEmpty();
    }

    /**
     * FC-9.1: исход валидации тот же, каким он был бы без пометок. Проверяется
     * над одной и той же схемой в двух видах — с пометками и без них, — потому
     * что интересен не набор нарушений сам по себе, а его совпадение.
     */
    @Test
    void marksChangeNoValidationOutcome() {
        SectionDescriptor marked =
                SectionDescriptor.of("mappings", SectionLevel.SELECTION, MARKED_SCHEMA);
        SectionDescriptor unmarked = SectionDescriptor.of("mappings", SectionLevel.SELECTION,
                MARKED_SCHEMA.replace("\"x-flowSide\": true,", "").replace(", \"x-nativeField\": true", ""));

        for (String section : List.of(
                """
                {"A": {"read": {"title": "System.Title"}}}
                """,
                """
                {"A": {"read": {"title": [{"nativeField": "System.Title"}]}}}
                """,
                """
                {"A": {"read": {"title": 42}}}
                """,
                """
                {"A": {"read": {"title": [{"nativeField": 42}]}}}
                """)) {

            JsonNode subtree = parse(section);
            assertThat(marked.validate(subtree, "/selections/task/mappings", NO_ENCLOSING_DOCUMENT,
                    ValidatedFlow.unattached()))
                    .describedAs("marked, on %s", section)
                    .isEqualTo(unmarked.validate(
                            subtree, "/selections/task/mappings", NO_ENCLOSING_DOCUMENT,
                            ValidatedFlow.unattached()));
        }
    }

    /**
     * FC-9: в 2020-12 соседи {@code $ref} применяются, поэтому пометка,
     * поставленная рядом со ссылкой, — законная запись.
     *
     * <p>Ровно тот молчаливый снос, ради которого FC-9 и заведено: потерянное
     * место не попадёт в перечень, подсказок по нему не будет, и отличить это
     * от «секция ничего не пометила» будет нечем — валидация не разойдётся, в
     * журнал ничего не попадёт.
     */
    @Test
    void aMarkBesideARefIsRead() {
        SectionDescriptor beside = SectionDescriptor.of("mappings", SectionLevel.SELECTION, """
                {
                  "type": "object",
                  "properties": {
                    "A": {"$ref": "#/$defs/side", "x-flowSide": true},
                    "B": {"$ref": "#/$defs/side", "x-flowSide": true}
                  },
                  "$defs": {
                    "side": {
                      "type": "object",
                      "properties": {
                        "read": {
                          "type": "object",
                          "additionalProperties": {"$ref": "#/$defs/name", "x-nativeField": true}
                        }
                      }
                    },
                    "name": {"type": "string"}
                  }
                }
                """);

        assertThat(beside.nativeFieldPointerPatterns()).containsExactly("/{side}/read/*");
    }

    /** FC-9.2: пометки читаются из схемы самой секции, и объявляет их только она. */
    @Test
    void theShippedMappingsSectionMarksItsOwnNativeFieldPlaces() {
        SectionDescriptor mappings = SectionDescriptor.of("mappings", SectionLevel.SELECTION,
                JsonSchemas.readResource("/mapping/mappings-schema.json"));

        assertThat(mappings.nativeFieldPointerPatterns()).containsExactly(
                "/{side}/read/*",
                "/{side}/read/*/*/nativeField",
                "/{side}/read/*/*/nativeFields/*",
                "/{side}/write/*",
                "/{side}/write/*/*/nativeField");
    }

    private static JsonNode parse(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
