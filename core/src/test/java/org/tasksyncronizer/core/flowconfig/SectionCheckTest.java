package org.tasksyncronizer.core.flowconfig;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A section owner's own check, for the rules a JSON Schema cannot express — a
 * value table's reversibility (D44), a reference from one part of a section to
 * another.
 *
 * <p>Registered next to the schema rather than run from a second entry point,
 * so that every rule about a document is applied at the one moment D11 names:
 * a check an operator can bypass by saving through a different path is not a
 * rule at all.
 */
class SectionCheckTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** Both sides served by a deployed connector, so nothing here is about connector names. */
    private static final DeployedConnectors DEPLOYED =
            DeployedConnectors.named(Set.of("own-system", "jira"));

    private static final String TABLES_SCHEMA = """
            {"type": "object", "additionalProperties": {"type": "object",
             "additionalProperties": {"type": "string"}}}
            """;

    /**
     * The rule the schema above cannot state: two native values must not
     * collapse into one canonical value, because the same table is read
     * backwards on write (D44).
     */
    private static final SectionCheck REVERSIBLE = (section, path, document, flow) -> section.properties().stream()
            .filter(table -> table.getValue().size()
                    != table.getValue().properties().stream().map(e -> e.getValue().asText()).distinct().count())
            .map(table -> ConfigViolation.section("enumTables", path + "/" + table.getKey(),
                    "table '" + table.getKey() + "' maps two native values to the same canonical value"))
            .toList();

    private static final SectionDescriptor ENUM_TABLES = SectionDescriptor.of(
            "enumTables", SectionLevel.SELECTION, TABLES_SCHEMA, REVERSIBLE);

    private final FlowConfigValidator validator = new FlowConfigValidator(
            SectionSchemaRegistry.of(ENUM_TABLES), DEPLOYED);

    @Test
    void aCheckedSectionReportsWhatItsSchemaCannotState() {
        JsonNode document = document("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {"enumTables": {"status": {"10": "done", "40": "done"}}}}
                }
                """);

        List<ConfigViolation> violations = validator.validate(document);

        assertThat(violations)
                .as("attributed to the section that registered the check, located in the document"
                        + " the author wrote — a check's violation is read exactly as a schema's is")
                .singleElement()
                .satisfies(violation -> {
                    assertThat(violation.source()).isEqualTo("enumTables");
                    assertThat(violation.path()).isEqualTo("/selections/task/enumTables/status");
                    assertThat(violation.message()).contains("same canonical value");
                });
    }

    @Test
    void aValidSectionPassesItsCheck() {
        JsonNode document = document("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {"enumTables": {"status": {"10": "backlog", "40": "done"}}}}
                }
                """);

        assertThat(validator.validate(document)).isEmpty();
    }

    @Test
    void aSubtreeItsSchemaRejectedIsNotHandedToTheCheck() {
        AtomicInteger checkRuns = new AtomicInteger();
        SectionDescriptor counting = SectionDescriptor.of(
                "enumTables", SectionLevel.SELECTION, TABLES_SCHEMA,
                (section, path, document, flow) -> {
                    checkRuns.incrementAndGet();
                    return List.of();
                });
        FlowConfigValidator countingValidator = new FlowConfigValidator(
                SectionSchemaRegistry.of(counting), DEPLOYED);

        JsonNode document = document("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {"enumTables": {"status": "not-a-table"}}}
                }
                """);

        List<ConfigViolation> violations = countingValidator.validate(document);

        assertThat(violations).isNotEmpty();
        assertThat(checkRuns)
                .as("a check is written against the shape its own schema guarantees, so it is never"
                        + " shown a subtree that schema rejected")
                .hasValue(0);
    }

    @Test
    void aCheckThatThrowsIsReportedAsAViolationRatherThanEscapingTheSavePath() {
        SectionDescriptor throwing = SectionDescriptor.of(
                "enumTables", SectionLevel.SELECTION, TABLES_SCHEMA,
                (section, path, document, flow) -> {
                    throw new IllegalStateException("the check itself is broken");
                });
        FlowConfigValidator throwingValidator = new FlowConfigValidator(
                SectionSchemaRegistry.of(throwing), DEPLOYED);

        List<ConfigViolation> violations = throwingValidator.validate(document("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {"enumTables": {"status": {"10": "backlog"}}}}
                }
                """));

        assertThat(violations)
                .as("save promises a rejection carrying every reason, and at startup an exception"
                        + " here would abandon validation of every remaining flow")
                .singleElement()
                .satisfies(violation -> {
                    assertThat(violation.source()).isEqualTo("enumTables");
                    assertThat(violation.message()).contains("the check itself is broken");
                });
    }

    @Test
    void aCheckAnsweringWithNullIsReportedTheSameWay() {
        SectionDescriptor nullReturning = SectionDescriptor.of(
                "enumTables", SectionLevel.SELECTION, TABLES_SCHEMA,
                (section, path, document, flow) -> null);
        FlowConfigValidator nullValidator = new FlowConfigValidator(
                SectionSchemaRegistry.of(nullReturning), DEPLOYED);

        assertThat(nullValidator.validate(document("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {"enumTables": {"status": {"10": "backlog"}}}}
                }
                """)))
                .as("no violations and 'I could not tell you' are different answers, and only one of"
                        + " them means the document is acceptable")
                .isNotEmpty();
    }

    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (Exception e) {
            throw new IllegalArgumentException(e);
        }
    }
}
