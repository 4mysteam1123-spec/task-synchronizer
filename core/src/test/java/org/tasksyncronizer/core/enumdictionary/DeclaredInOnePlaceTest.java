package org.tasksyncronizer.core.enumdictionary;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.OneWayFlows;
import org.tasksyncronizer.core.flowconfig.AbstractFlowConfigPostgresTest;
import org.tasksyncronizer.core.flowconfig.ConfigViolation;
import org.tasksyncronizer.core.flowconfig.DeployedConnectors;
import org.tasksyncronizer.core.flowconfig.FlowConfigValidator;
import org.tasksyncronizer.core.flowconfig.SectionSchemaRegistry;
import org.tasksyncronizer.core.mapping.MappingSections;

import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * MAP-3.9 from both ends, in one test, because it is one rule with two halves
 * and neither half is the rule.
 *
 * <p>The save path asks the dictionary what the pair already carries; the write
 * path asks the pair's stored documents what they already declare. Drop the
 * first and a document can be saved over a populated dictionary; drop the
 * second and the collision arises <em>after</em> that document was saved, with
 * nothing left to report it. Both name the canonical field code, because that
 * is the address an operator has to go and correct — there is no table name
 * left to name.
 */
class DeclaredInOnePlaceTest extends AbstractFlowConfigPostgresTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ConnectorPair PAIR = ConnectorPair.of("sferaTasks", "msTfs");

    private final EnumDictionaryRepository repository = new EnumDictionaryRepository();
    private DSLContext dsl;

    @BeforeEach
    void clean() {
        dsl = DSL.using(dataSource(), SQLDialect.POSTGRES);
        dsl.execute("delete from enum_dictionary");
    }

    @Test
    @DisplayName("MAP-3.9: сохранение документа отклоняется, когда справочник пары уже ведёт этот код")
    void savingADocumentIsRefusedWhenTheDictionaryAlreadyCarriesTheField() {
        repository.insert(dsl, PAIR, "status",
                EnumDictionaryEntry.of(PAIR, "msTfs", "Active", "in_progress", "in_progress"), Clock.systemUTC().instant());

        FlowConfigValidator validator = new FlowConfigValidator(
                SectionSchemaRegistry.of(
                        MappingSections.mappings(new StoredEnumDictionaryFields(dsl, repository)),
                        MappingSections.SKIP_RULES),
                DeployedConnectors.named(Set.of("sferaTasks", "msTfs")));

        List<ConfigViolation> violations = validator.validate(documentDeclaringInline("status"));

        assertThat(violations)
                .extracting(ConfigViolation::message)
                .anySatisfy(message -> assertThat(message)
                        .contains("status")
                        .contains("dictionary"));
    }

    @Test
    @DisplayName("MAP-3.9: запись в справочник отклоняется, когда документ пары объявляет код инлайн")
    void recordingAValueIsRefusedWhenAStoredDocumentDeclaresTheFieldInline() {
        UUID flowId = UUID.randomUUID();
        EnumDictionaryService service = new EnumDictionaryService(dsl, repository,
                pass -> List.of(new ConfiguredFlow(flowId, false, documentDeclaringInline("status"))),
                Clock.systemUTC());

        assertThatThrownBy(() -> service.add(PAIR, "status",
                EnumDictionaryEntry.of(PAIR, "msTfs", "Active", "in_progress", "in_progress")))
                .isInstanceOf(EnumDictionaryEditRefusedException.class)
                .hasMessageContaining("status")
                .hasMessageContaining(flowId.toString());
        assertThat(repository.entriesOf(dsl, PAIR, "status"))
                .as("a refused edit writes nothing")
                .isEmpty();
    }

    @Test
    @DisplayName("MAP-3.9: код, объявленный только в одном месте, обеими проверками пропускается")
    void aFieldDeclaredInExactlyOnePlacePassesBoth() {
        FlowConfigValidator validator = new FlowConfigValidator(
                SectionSchemaRegistry.of(
                        MappingSections.mappings(new StoredEnumDictionaryFields(dsl, repository)),
                        MappingSections.SKIP_RULES),
                DeployedConnectors.named(Set.of("sferaTasks", "msTfs")));

        assertThat(validator.validate(documentDeclaringInline("status")))
                .as("nothing is in the dictionary, so the inline section is the only declaration")
                .isEmpty();

        EnumDictionaryService service = new EnumDictionaryService(dsl, repository,
                pass -> List.of(new ConfiguredFlow(UUID.randomUUID(), false,
                        documentDeclaringNoInline("status"))),
                Clock.systemUTC());
        service.add(PAIR, "status", EnumDictionaryEntry.of(PAIR, "msTfs", "Active", "in_progress", "in_progress"));

        assertThat(repository.entriesOf(dsl, PAIR, "status")).hasSize(1);
    }

    private static JsonNode documentDeclaringInline(String canonField) {
        return document("\"enumMap\": {\"" + canonField + "\": {\"Active\": \"in_progress\"}},", canonField);
    }

    private static JsonNode documentDeclaringNoInline(String canonField) {
        return document("", canonField);
    }

    private static JsonNode document(String enumMap, String canonField) {
        try {
            return OneWayFlows.carryingOneWay(MAPPER.readTree("""
                    {
                      "sides": {"A": {"connector": "sferaTasks", "own": true},
                                "B": {"connector": "msTfs"}},
                      "selections": {"task": {"mappings": {"B": {
                        %s
                        "canonFields": {"%s": {"kind": "enum",
                          "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}}},
                        "read": {"%s": [{"nativeField": "State", "expression": "$mapEnum(State)"}]}
                      }}}}
                    }
                    """.formatted(enumMap, canonField, canonField)));
        } catch (Exception e) {
            throw new IllegalArgumentException(e);
        }
    }
}
