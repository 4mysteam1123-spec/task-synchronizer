package org.tasksyncronizer.core.mapping;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.DeployedConnectors;
import org.tasksyncronizer.core.flowconfig.ConfigViolation;
import org.tasksyncronizer.core.flowconfig.FlowConfigValidator;
import org.tasksyncronizer.core.flowconfig.OneWayFlows;
import org.tasksyncronizer.core.flowconfig.SectionSchemaRegistry;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A field an administrator adds on the external side is mappable as soon as
 * discovery sees it (F5, D9).
 *
 * <p>Not a feature so much as the absence of one: nothing in the section schema
 * enumerates which native names may be mapped, so no schema or code change
 * stands between a newly discovered custom field and a mapping for it. The
 * first test states that absence, since it is the kind of property a later edit
 * could quietly remove.
 */
class DynamicFieldsTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String CUSTOM = "customfield_10001";

    @Test
    void theSectionSchemaEnumeratesNoNativeFieldNames() throws Exception {
        JsonNode schema = MAPPER.readTree(
                MappingSections.mappings(EnumDictionaryFields.none()).schemaJson());
        JsonNode readName = schema.at("/$defs/readEntry/properties/nativeField");
        JsonNode writeName = schema.at("/$defs/writeEntry/properties/nativeField");

        assertThat(readName.isMissingNode()).isFalse();
        assertThat(writeName.isMissingNode()).isFalse();
        assertThat(readName.has("enum") || writeName.has("enum"))
                .as("a schema listing the mappable names would need editing per external system,"
                        + " which is exactly what F5 rules out")
                .isFalse();
        assertThat(readName.has("pattern") || writeName.has("pattern")).isFalse();
        assertThat(schema.toString())
                .as("nor may any name of any particular system appear anywhere in it")
                .doesNotContain(CUSTOM);
    }

    @Test
    void aCustomFieldIsMappableByEditingTheDocumentAlone() {
        assertThat(validate(mapping("scalar")))
                .as("no mapping-config format change, no code change — the same kind-based mechanism"
                        + " any built-in field uses (F5, MAP-17.1)")
                .isEmpty();
    }

    @Test
    void aCustomFieldIsMappableUnderAnyKind() {
        assertThat(validate("""
                "enumMap": {"severity": {"P1": "critical"}},
                "canonFields": {"severity": {"kind": "enum",
                                 "onUnmapped": {"policy": "incident", "code": "VALUE_NOT_MAPPED"}}},
                "read": {"severity": [{"nativeField": "%s",
                                       "expression": "$mapEnum(fields.%s)"}]},
                "write": {"severity": [{"nativeField": "%s",
                                        "expression": "$mapEnum($)"}]}
                """.formatted(CUSTOM, CUSTOM, CUSTOM))).isEmpty();
    }

    @Test
    void aNativeNameNoExternalSystemHasIsAcceptedAtSave() {
        assertThat(validate(mapping("scalar").replace(CUSTOM, "no_such_field_" + CUSTOM)))
                .as("the platform reads no schema, so it has nothing to compare the name with"
                        + " (MAP-17.2); the typo is found by the first write that uses it")
                .isEmpty();
    }

    private static String mapping(String kind) {
        return """
                "canonFields": {"severity": {"kind": "%s"}},
                "read": {"severity": [{"nativeField": "%s", "expression": "fields.%s"}]},
                "write": {"severity": [{"nativeField": "%s", "expression": "$"}]}
                """.formatted(kind, CUSTOM, CUSTOM, CUSTOM);
    }

    private static List<ConfigViolation> validate(String sideBody) {
        FlowConfigValidator validator = new FlowConfigValidator(
                SectionSchemaRegistry.of(MappingSections.mappings(EnumDictionaryFields.none()), MappingSections.SKIP_RULES),
                DeployedConnectors.named(Set.of("own-system", "jira")));
        return validator.validate(OneWayFlows.carryingOneWay(document("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {"mappings": {"A": {%s}}}}
                }
                """.formatted(sideBody))));
    }

    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (Exception e) {
            throw new IllegalArgumentException(json, e);
        }
    }
}
