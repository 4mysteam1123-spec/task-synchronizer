package org.tasksyncronizer.core.flowconfig;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A violation's path is a JSON pointer into the document the author wrote.
 *
 * <p>Asserted by exact equality throughout, deliberately. A violation is read
 * next to the document it describes, so a path that merely starts with the
 * right prefix is not good enough: {@code /selections/task/scopes0/name} also
 * starts with {@code /selections/task/scopes}, and points at nothing.
 */
class ConfigViolationPathTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final SectionDescriptor SCOPES = SectionDescriptor.of(
            "scopes",
            SectionLevel.SELECTION,
            """
            {"type": "array", "items": {"type": "object", "required": ["name"],
             "properties": {"name": {"type": "string"}}}}
            """);

    @Test
    void anEnvelopeViolationLocatesTheNestedPropertyItCameFrom() {
        List<ConfigViolation> violations = EnvelopeValidator.validate(document("""
                {
                  "sides": {"A": {"connector": 42, "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {}}
                }
                """));

        assertThat(violations).extracting(ConfigViolation::path)
                .contains("/sides/A/connector");
    }

    @Test
    void aSectionViolationInsideAnArrayLocatesTheElement() {
        List<ConfigViolation> violations = SectionValidator.validate(
                SectionSchemaRegistry.of(SCOPES),
                document("""
                        {
                          "sides": {"A": {"connector": "own-system", "own": true},
                                    "B": {"connector": "jira"}},
                          "selections": {"task": {"scopes": [{"name": "ok"}, {"name": 42}]}}
                        }
                        """), ValidatedFlow.unattached());

        assertThat(violations).extracting(ConfigViolation::path)
                .as("the offending element is the second one, and the author has to be told which")
                .containsExactly("/selections/task/scopes/1/name");
    }

    @Test
    void aDotInASelectionNameIsNotAPathSeparator() {
        List<ConfigViolation> violations = SectionValidator.validate(
                SectionSchemaRegistry.of(SCOPES),
                document("""
                        {
                          "sides": {"A": {"connector": "own-system", "own": true},
                                    "B": {"connector": "jira"}},
                          "selections": {"custom.type": {"scopes": [{"name": 42}]}}
                        }
                        """), ValidatedFlow.unattached());

        assertThat(violations).extracting(ConfigViolation::path)
                .as("the envelope permits a selection like 'custom.type'; its name is one path step")
                .containsExactly("/selections/custom.type/scopes/0/name");
    }

    @Test
    void aViolationAboutTheSectionAsAWholeLocatesTheSection() {
        List<ConfigViolation> violations = SectionValidator.validate(
                SectionSchemaRegistry.of(SCOPES),
                document("""
                        {
                          "sides": {"A": {"connector": "own-system", "own": true},
                                    "B": {"connector": "jira"}},
                          "selections": {"task": {"scopes": {"not": "an array"}}}
                        }
                        """), ValidatedFlow.unattached());

        assertThat(violations).extracting(ConfigViolation::path)
                .as("the root of the validated subtree is the section itself, not a child of it")
                .containsExactly("/selections/task/scopes");
    }

    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (Exception e) {
            throw new IllegalArgumentException(json, e);
        }
    }
}
