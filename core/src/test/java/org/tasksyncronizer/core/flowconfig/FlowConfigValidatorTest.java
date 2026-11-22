package org.tasksyncronizer.core.flowconfig;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * What validation says about a side whose connector name matches nothing, and
 * what it deliberately says nothing about.
 *
 * <p>A misspelled connector is rejected by name (FC-5.4): a side no connector
 * answers for can be neither read nor written, so the flow would never begin
 * working. A native field name is the opposite case (FC-5.2): the platform
 * reads no external system's schema, so it has nothing to compare the name
 * with, and the name is checked by the first write that uses it.
 */
class FlowConfigValidatorTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final SectionDescriptor MAPPINGS = SectionDescriptor.of(
            "mappings",
            SectionLevel.SELECTION,
            """
            {"type": "object", "additionalProperties": {"type": "object",
             "required": ["native"], "properties": {"native": {"type": "string"},
             "written": {"type": "boolean"}}}}
            """);

    private final FlowConfigValidator validator = new FlowConfigValidator(
            SectionSchemaRegistry.of(MAPPINGS),
            DeployedConnectors.named(Set.of("own-system", "jira")));

    @Test
    void aMalformedSectionIsReportedRatherThanEscapingAsAnException() {
        JsonNode document = document("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {"mappings": {"title": 42}}}
                }
                """);

        assertThatCode(() -> validator.validate(document))
                .as("validate() reports violations; a caller cannot interpret an exception as a rejection")
                .doesNotThrowAnyException();
        assertThat(validator.validate(document))
                .as("the author is told which mapping is malformed, and nothing else")
                .extracting(ConfigViolation::path)
                .containsOnly("/selections/task/mappings/title");
    }

    @Test
    void aSideNamingNoDeployedConnectorIsRejectedByName() {
        List<ConfigViolation> violations = validator.validate(document("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jra"}},
                  "selections": {"task": {"mappings": {"title": {"native": "summary", "written": true}}}}
                }
                """));

        assertThat(violations)
                .as("a side no connector answers for can be neither read nor written, so the flow"
                        + " would never begin working (FC-5.4)")
                .singleElement()
                .satisfies(violation -> {
                    assertThat(violation.path()).isEqualTo("/sides/B/connector");
                    assertThat(violation.message()).contains("jra");
                });
    }

    @Test
    void aMisspelledConnectorIsReportedOncePerSideNotOncePerSelection() {
        List<ConfigViolation> violations = validator.validate(document("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jra"}},
                  "selections": {
                    "task": {"mappings": {"title": {"native": "summary", "written": true}}},
                    "comment": {"mappings": {"body": {"native": "summary"}}},
                    "worklog": {"mappings": {"note": {"native": "summary"}}}
                  }
                }
                """));

        assertThat(violations)
                .as("one misspelled side declaration is one fault; repeating it per selection buries it")
                .singleElement()
                .satisfies(violation -> assertThat(violation.path()).isEqualTo("/sides/B/connector"));
    }

    @Test
    void aDeploymentThatKnowsOfNoConnectorReportsNoSideAsMisnamed() {
        FlowConfigValidator knowingNothing = new FlowConfigValidator(
                SectionSchemaRegistry.of(MAPPINGS), DeployedConnectors.unknown());

        assertThat(knowingNothing.validate(document("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jra"}},
                  "selections": {"task": {"mappings": {"title": {"native": "summary"}}}}
                }
                """)))
                .as("a deployment told of no connector cannot tell a typo from a name it has not been"
                        + " told about, and reporting every side of every document would be noise")
                .isEmpty();
    }

    @Test
    void aNativeFieldNameIsNotCheckedAgainstAnything() {
        List<ConfigViolation> violations = validator.validate(document("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {"mappings": {
                    "title": {"native": "no_such_field_anywhere", "written": true}}}}
                }
                """));

        assertThat(violations)
                .as("the platform reads no external system's schema, so validation neither has a name"
                        + " to compare this with nor may go and ask for one (FC-5.2); the typo is"
                        + " found by the first write that uses it")
                .isEmpty();
    }

    @Test
    void aSelectionKeyIsNeverRequiredToNameAnythingTheExternalSystemsRecognize() {
        List<ConfigViolation> violations = validator.validate(document("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"escalations-this-quarter": {"mappings": {"title": {"native": "summary"}}}}
                }
                """));

        assertThat(violations)
                .as("a key under selections names a selection this flow addresses, not a type code an"
                        + " external system recognizes; requiring it to resolve against one would make"
                        + " a field mapping per external type the only way to configure a flow")
                .isEmpty();
    }

    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (Exception e) {
            throw new IllegalArgumentException(json, e);
        }
    }
}
