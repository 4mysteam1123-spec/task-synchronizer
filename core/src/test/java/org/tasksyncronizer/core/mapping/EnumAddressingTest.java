package org.tasksyncronizer.core.mapping;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.ConfigViolation;
import org.tasksyncronizer.core.flowconfig.DeployedConnectors;
import org.tasksyncronizer.core.flowconfig.FlowConfigValidator;
import org.tasksyncronizer.core.flowconfig.OneWayFlows;
import org.tasksyncronizer.core.flowconfig.SectionSchemaRegistry;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * How an enum field's correspondences are addressed after named tables were
 * withdrawn (MAP-3): the address is the canonical field code, {@code $mapEnum()}
 * takes one argument, and both retired spellings are refused at save time.
 *
 * <p>The retired forms are refused rather than reinterpreted, and that is the
 * point of testing them here. {@code $mapEnum(x, 'status')} still compiles as
 * JSONata, and under the new signature its second argument would be read as
 * "resolve backwards" — a non-empty string is true — so a document nobody
 * rejected would go on validating while every read produced the wrong canonical
 * value (MAP-3.8, MAP-13).
 */
class EnumAddressingTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String TABLE_KEY_BEFORE_THIS_CHANGE = "enumTable";

    private final FlowConfigValidator validator = new FlowConfigValidator(
            SectionSchemaRegistry.of(
                    MappingSections.mappings(EnumDictionaryFields.none()), MappingSections.SKIP_RULES),
            DeployedConnectors.named(Set.of("own-system", "jira")));

    @Test
    @DisplayName("MAP-3.7: enumTable в объявлении поля отклоняется по имени ключа")
    void aDeclarationCarryingTheRetiredTableKeyIsRejectedNamingIt() {
        List<ConfigViolation> violations = validator.validate(side("""
                "enumMap": {"status": {"40": "done"}},
                "canonFields": {"status": {"kind": "enum", "%s": "status",
                                 "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}}},
                "read": {"status": [{"nativeField": "status_code",
                                     "expression": "$mapEnum(status_code)"}]}
                """.formatted(TABLE_KEY_BEFORE_THIS_CHANGE)));

        assertThat(violations)
                .extracting(ConfigViolation::message)
                .anySatisfy(message -> assertThat(message).contains(TABLE_KEY_BEFORE_THIS_CHANGE));
    }

    @Test
    @DisplayName("MAP-3.7: enumTable в записи направления отклоняется так же")
    void aDirectionalEntryCarryingTheRetiredTableKeyIsRejectedNamingIt() {
        List<ConfigViolation> violations = validator.validate(side("""
                "enumMap": {"status": {"40": "done"}},
                "canonFields": {"status": {"kind": "enum",
                                 "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}}},
                "read": {"status": [{"nativeField": "status_code", "%s": "bugState",
                                     "expression": "$mapEnum(status_code)"}]}
                """.formatted(TABLE_KEY_BEFORE_THIS_CHANGE)));

        assertThat(violations)
                .extracting(ConfigViolation::message)
                .anySatisfy(message -> assertThat(message).contains(TABLE_KEY_BEFORE_THIS_CHANGE));
    }

    @Test
    @DisplayName("MAP-3.8: $mapEnum с лишним аргументом отклоняется при сохранении")
    void aCallWithMoreThanOneArgumentIsRejectedAtSaveTime() {
        List<ConfigViolation> violations = validator.validate(side("""
                "enumMap": {"status": {"40": "done"}},
                "canonFields": {"status": {"kind": "enum",
                                 "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}}},
                "read": {"status": [{"nativeField": "status_code",
                                     "expression": "$mapEnum(status_code, 'status')"}]}
                """));

        assertThat(violations)
                .as("прежняя форма в новой сигнатуре означала бы «резолвить обратным ходом»:"
                        + " валидная конфигурация, дающая неверный канон на каждом чтении")
                .isNotEmpty()
                .extracting(ConfigViolation::message)
                .anySatisfy(message -> assertThat(message).contains("$mapEnum"));
    }

    @Test
    @DisplayName("MAP-3.8: одноаргументный вызов принимается")
    void aCallWithOneArgumentIsAccepted() {
        assertThat(validator.validate(side("""
                "enumMap": {"status": {"40": "done"}},
                "canonFields": {"status": {"kind": "enum",
                                 "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}}},
                "read": {"status": [{"nativeField": "status_code",
                                     "expression": "$mapEnum(status_code)"}]},
                "write": {"status": [{"nativeField": "status_code",
                                      "expression": "$mapEnum($)"}]}
                """)))
                .isEmpty();
    }

    @Test
    @DisplayName("MAP-3.8: подсчёт аргументов не обманывается кавычками и вложенностью")
    void theArgumentCountIsReadThroughQuotesAndNesting() {
        // Every one of these carries exactly one argument. A scanner counting
        // commas without skipping quoted text would refuse all four, and a
        // backquoted native name with a comma in it is not hypothetical: the
        // TFS side of the pilot addresses every field that way.
        for (String expression : List.of(
                "$mapEnum(`System.State`)",
                "$mapEnum($trim($split(Tags, ';')[0]))",
                "$mapEnum(`Odd, Name`)",
                "$mapEnum(a = ',' ? b : c)")) {
            assertThat(validator.validate(side("""
                    "enumMap": {"status": {"40": "done"}},
                    "canonFields": {"status": {"kind": "enum",
                                     "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}}},
                    "read": {"status": [{"nativeField": "status_code", "expression": "%s"}]}
                    """.formatted(expression.replace("\\", "\\\\").replace("\"", "\\\"")))))
                    .as(expression)
                    .isEmpty();
        }
    }

    @Test
    @DisplayName("MAP-3.8: лишний аргумент виден и внутри вложенного вызова")
    void anExtraArgumentIsFoundInsideANestedCall() {
        assertThat(validator.validate(side("""
                "enumMap": {"status": {"40": "done"}},
                "canonFields": {"status": {"kind": "enum",
                                 "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}}},
                "read": {"status": [{"nativeField": "Tags",
                                     "expression": "[$map($split(Tags, ';'), function($t) { $mapEnum($t, 'status') })]"}]}
                """)))
                .as("случай `label` пилота — вызов сидит внутри $map, и именно там прежняя форма и"
                        + " написана")
                .isNotEmpty()
                .extracting(ConfigViolation::message)
                .anySatisfy(message -> assertThat(message).contains("$mapEnum"));
    }

    @Test
    @DisplayName("MAP-3: у enum-поля без инлайновой секции адрес всё равно есть — справочник пары")
    void anEnumFieldDeclaringNoInlineSectionIsAccepted() {
        assertThat(validator.validate(side("""
                "canonFields": {"status": {"kind": "enum",
                                 "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}}},
                "read": {"status": [{"nativeField": "status_code",
                                     "expression": "$mapEnum(status_code)"}]}
                """)))
                .as("справочник пары наполняется оператором и на момент сохранения документа может"
                        + " быть пуст; «таблицы нет» больше не является дефектом документа (MAP-3.5"
                        + " снят вместе с именованием таблиц)")
                .isEmpty();
    }

    @Test
    @DisplayName("MAP-3.4: инлайновая секция по-прежнему обязана быть обратимой")
    void anInlineSectionCollapsingTwoNativeValuesIsRejected() {
        List<ConfigViolation> violations = validator.validate(side("""
                "enumMap": {"status": {"40": "done", "41": "done"}},
                "canonFields": {"status": {"kind": "enum",
                                 "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}}},
                "read": {"status": [{"nativeField": "status_code",
                                     "expression": "$mapEnum(status_code)"}]}
                """));

        assertThat(violations)
                .singleElement()
                .satisfies(violation -> {
                    assertThat(violation.path())
                            .as("нарушение указывает на секцию, ключуемую кодом канонического поля")
                            .isEqualTo("/selections/task/mappings/A/enumMap/status");
                    assertThat(violation.message()).contains("done");
                });
    }

    @Test
    @DisplayName("Инлайновая секция объявляет соответствия коду поля, которого сторона не объявляет")
    void anInlineSectionForAFieldThisSideDoesNotDeclareIsRejected() {
        List<ConfigViolation> violations = validator.validate(side("""
                "enumMap": {"priority": {"1": "high"}},
                "canonFields": {"status": {"kind": "enum",
                                 "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}}},
                "read": {"status": [{"nativeField": "status_code",
                                     "expression": "$mapEnum(status_code)"}]}
                """));

        assertThat(violations)
                .as("ключ секции — адрес; адрес, которому не соответствует ни одно поле стороны,"
                        + " это опечатка в коде поля, а не мёртвая таблица")
                .isNotEmpty()
                .extracting(ConfigViolation::message)
                .anySatisfy(message -> assertThat(message).contains("priority"));
    }

    @Test
    @DisplayName("MAP-3.8: вложенный вызов не теряется — сканер продолжает изнутри вызова")
    void anExtraArgumentIsFoundInACallNestedInsideAnotherCall() {
        assertThat(validator.validate(side("""
                "enumMap": {"status": {"40": "done"}},
                "canonFields": {"status": {"kind": "enum",
                                 "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}}},
                "read": {"status": [{"nativeField": "status_code",
                                     "expression": "$mapEnum($mapEnum(status_code, 'status'))"}]}
                """)))
                .as("внешний вызов одноаргументен, внутренний несёт снятую форму; сканер, который"
                        + " продолжал бы за концом внешнего вызова, увидел бы один корректный"
                        + " вызов, а в рантайме лишний аргумент был бы просто отброшен")
                .isNotEmpty()
                .extracting(ConfigViolation::message)
                .anySatisfy(message -> assertThat(message).contains("$mapEnum"));
    }

    @Test
    @DisplayName("MAP-3.8: запятая и скобка внутри комментария не считаются кодом")
    void commentedOutTextInsideACallIsNotCounted() {
        // Both carry exactly one argument. A scanner that skipped comments only
        // between calls would refuse the first as two-argument, and would take
        // the second's commented-out parenthesis for the call's end — losing the
        // position of every call after it.
        for (String expression : List.of(
                "$mapEnum(/* было: status_code, 'status' */ status_code)",
                "$mapEnum(/* закрывающая ) внутри */ status_code)")) {
            assertThat(validator.validate(side("""
                    "enumMap": {"status": {"40": "done"}},
                    "canonFields": {"status": {"kind": "enum",
                                     "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}}},
                    "read": {"status": [{"nativeField": "status_code", "expression": "%s"}]}
                    """.formatted(expression))))
                    .as(expression)
                    .isEmpty();
        }
    }

    @Test
    @DisplayName("MAP-3.11: $mapEnum в joinBy адресовать нечем")
    void aCrossFlowLookupJoiningByMapEnumIsRejected() {
        List<ConfigViolation> violations = validator.validate(side("""
                "canonFields": {"tier": {"kind": "crossFlowLookup",
                                 "sourceFlow": "crm_sync", "sourceSelection": "customer",
                                 "sourcePath": "fields.tier",
                                 "joinBy": "$mapEnum(customer_code)",
                                 "onSourceMissing": {"policy": "defer"}}}
                """));

        assertThat(violations)
                .as("joinBy вычисляется вне обеих секций направления: соответствия самого поля —"
                        + " не те, а назвать чужие нечем, поэтому вызов не резолвится ни на одной"
                        + " записи")
                .isNotEmpty()
                .extracting(ConfigViolation::message)
                .anySatisfy(message -> assertThat(message).contains("$mapEnum"));
    }

    @Test
    @DisplayName("MAP-4.4: третий аргумент $resolveUser отклоняется при сохранении")
    void aResolveUserCallRestatingTheDirectionIsRejected() {
        List<ConfigViolation> violations = validator.validate(side("""
                "canonFields": {"assignee": {"kind": "user",
                                 "onUnmapped": {"policy": "incident", "code": "USER_NOT_MAPPED"}}},
                "read": {"assignee": [{"nativeField": "assignee",
                                       "expression": "$resolveUser(assignee, 'login')"}]},
                "write": {"assignee": [{"nativeField": "assignee",
                                        "expression": "$resolveUser($, 'login', true)"}]}
                """));

        assertThat(violations)
                .as("направление выводится из секции ровно так же, как у $mapEnum (MAP-4);"
                        + " повторённый автором флаг может разойтись с секцией, в которой стоит")
                .isNotEmpty()
                .extracting(ConfigViolation::message)
                .anySatisfy(message -> assertThat(message).contains("$resolveUser"));
    }

    @Test
    @DisplayName("MAP-4.4: двухаргументный вызов принимается в обеих секциях")
    void aResolveUserCallWithoutADirectionIsAcceptedInBothSections() {
        assertThat(validator.validate(side("""
                "canonFields": {"assignee": {"kind": "user",
                                 "onUnmapped": {"policy": "incident", "code": "USER_NOT_MAPPED"}}},
                "read": {"assignee": [{"nativeField": "assignee",
                                       "expression": "$resolveUser(assignee, 'login')"}]},
                "write": {"assignee": [{"nativeField": "assignee",
                                        "expression": "$resolveUser($, 'login')"}]}
                """)))
                .isEmpty();
    }

    @Test
    @DisplayName("MAP-3.9: отказ справочника не глушится — документ отклоняется, а не сохраняется")
    void aDictionaryThatCannotAnswerRefusesTheDocumentInsteadOfPassingIt() {
        FlowConfigValidator overABrokenDictionary = new FlowConfigValidator(
                SectionSchemaRegistry.of(
                        MappingSections.mappings((connector, other) -> {
                            throw new IllegalStateException("connection pool exhausted");
                        }),
                        MappingSections.SKIP_RULES),
                DeployedConnectors.named(Set.of("own-system", "jira")));

        assertThat(overABrokenDictionary.validate(side("""
                "enumMap": {"status": {"40": "done"}},
                "canonFields": {"status": {"kind": "enum",
                                 "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}}},
                "read": {"status": [{"nativeField": "status_code",
                                     "expression": "$mapEnum(status_code)"}]}
                """)))
                .as("проглоченный отказ означал бы «справочник не ведёт ни одного кода», то есть"
                        + " сохранение документа поверх наполненного справочника — состояние,"
                        + " ради недопущения которого MAP-3.9 и написано, достигнутое без единого"
                        + " отказа и без следа. Отказ доходит до SectionDescriptor, который"
                        + " превращает его в нарушение своей секции, а не в исключение из пути"
                        + " сохранения")
                .isNotEmpty()
                .extracting(ConfigViolation::message)
                .anySatisfy(message -> assertThat(message).contains("connection pool exhausted"));
    }

    @Test
    @DisplayName("MAP-3.9: справочник спрашивается один раз на документ, а не на выборку")
    void theDictionaryIsAskedOncePerDocumentHoweverManySelectionsItHas() {
        java.util.concurrent.atomic.AtomicInteger asked = new java.util.concurrent.atomic.AtomicInteger();
        FlowConfigValidator counting = new FlowConfigValidator(
                SectionSchemaRegistry.of(
                        MappingSections.mappings((connector, other) -> {
                            asked.incrementAndGet();
                            return Set.of();
                        }),
                        MappingSections.SKIP_RULES),
                DeployedConnectors.named(Set.of("own-system", "jira")));

        counting.validate(document("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {
                    "task": {"mappings": {"A": {%1$s}}},
                    "bug": {"mappings": {"A": {%1$s}}},
                    "epic": {"mappings": {"A": {%1$s}}}
                  }
                }
                """.formatted("""
                \"enumMap\": {\"status\": {\"40\": \"done\"}},
                \"canonFields\": {\"status\": {\"kind\": \"enum\",
                                 \"onUnmapped\": {\"policy\": \"incident\", \"code\": \"VALUE_NOT_MAPPED\"}}},
                \"read\": {\"status\": [{\"nativeField\": \"status_code\",
                                     \"expression\": \"$mapEnum(status_code)\"}]}
                """)));

        assertThat(asked)
                .as("проверка зарегистрирована на уровне выборки, поэтому её зовут по разу на"
                        + " каждый ключ под selections; вопрос при этом один и тот же — про пару")
                .hasValue(1);
    }

    @Test
    @DisplayName("MAP-3.9: документ без инлайновых секций справочник не спрашивает вовсе")
    void aDocumentDeclaringNothingInlineAsksTheDictionaryNothing() {
        java.util.concurrent.atomic.AtomicInteger asked = new java.util.concurrent.atomic.AtomicInteger();
        FlowConfigValidator counting = new FlowConfigValidator(
                SectionSchemaRegistry.of(
                        MappingSections.mappings((connector, other) -> {
                            asked.incrementAndGet();
                            return Set.of();
                        }),
                        MappingSections.SKIP_RULES),
                DeployedConnectors.named(Set.of("own-system", "jira")));

        counting.validate(side("""
                "canonFields": {"status": {"kind": "enum",
                                 "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}}},
                "read": {"status": [{"nativeField": "status_code",
                                     "expression": "$mapEnum(status_code)"}]}
                """));

        assertThat(asked)
                .as("столкновение возможно только с инлайновой секцией; документ, у которого её"
                        + " нет, — обычный документ пары со справочником")
                .hasValue(0);
    }

    @Test
    @DisplayName("$mapEnum в правиле пропуска адресовать нечем")
    void aSkipRuleCallingMapEnumIsRejected() {
        List<ConfigViolation> violations = validator.validate(document("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {
                    "skipRules": [{"condition": "$mapEnum(status) = 'archived'"}]
                  }}
                }
                """));

        assertThat(violations)
                .as("направление и сторону движок выводит из секции, в которой вычисляется"
                        + " выражение; правило пропуска не даёт ни того, ни другого, поэтому такой"
                        + " вызов не резолвится ни на одной записи")
                .isNotEmpty()
                .extracting(ConfigViolation::message)
                .anySatisfy(message -> assertThat(message).contains("$mapEnum"));
    }

    private static JsonNode side(String sideBody) {
        return OneWayFlows.carryingOneWay(document("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {"mappings": {"A": {%s}}}}
                }
                """.formatted(sideBody)));
    }

    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (Exception e) {
            throw new IllegalArgumentException(e);
        }
    }
}
