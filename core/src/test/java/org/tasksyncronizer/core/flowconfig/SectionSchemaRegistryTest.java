package org.tasksyncronizer.core.flowconfig;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Each capability registers its own section's schema next to the code that
 * reads it, instead of extending one shared schema document that every
 * capability edits — a shared artifact drifts from the specs of the
 * capabilities editing it, and the conflict surfaces as a merge rather than as
 * a failed test.
 */
class SectionSchemaRegistryTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * conflict-resolution's `master`, in the shape that capability really
     * registers it (CR-10) — an object, because the optional threshold of D73
     * lands in the same one. Written out here rather than imported so this test
     * stays about the registry: what it exercises is two capabilities' sections
     * validating against their own schemas, not either section's own rules.
     */
    private static final SectionDescriptor MASTER = SectionDescriptor.of("master", SectionLevel.FLOW, """
            {"type": "object", "additionalProperties": false, "required": ["side"],
             "properties": {"side": {"enum": ["A", "B"]}}}
            """);

    /** multi-scope's `scopes`, per selection (D78). */
    private static final SectionDescriptor SCOPES = SectionDescriptor.of("scopes", SectionLevel.SELECTION, """
            {"type": "array", "items": {"type": "object", "required": ["name"],
             "properties": {"name": {"type": "string"}}}}
            """);

    @Test
    void twoIndependentlyRegisteredSectionsValidateAgainstTheirOwnSchemas() {
        SectionSchemaRegistry registry = SectionSchemaRegistry.of(MASTER, SCOPES);
        JsonNode document = document("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {"scopes": [{"name": "project-x"}]}},
                  "master": {"side": "A"}
                }
                """);

        assertThat(SectionValidator.validate(registry, document, ValidatedFlow.unattached())).isEmpty();
    }

    @Test
    void aSectionViolationNamesTheSectionItCameFrom() {
        SectionSchemaRegistry registry = SectionSchemaRegistry.of(MASTER, SCOPES);
        JsonNode document = document("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {"scopes": [{"name": 42}]}},
                  "master": {"side": "C"}
                }
                """);

        List<ConfigViolation> violations = SectionValidator.validate(registry, document, ValidatedFlow.unattached());

        assertThat(violations).extracting(ConfigViolation::source)
                .containsExactlyInAnyOrder("master", "scopes");
        assertThat(violations).extracting(ConfigViolation::path)
                .anyMatch(path -> path.startsWith("/selections/task/scopes"));
    }

    @Test
    void anUnregisteredFlowLevelKeyIsRejectedByName() {
        SectionSchemaRegistry registry = SectionSchemaRegistry.of(MASTER);
        JsonNode document = document("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {}},
                  "mater": "A"
                }
                """);

        List<ConfigViolation> violations = SectionValidator.validate(registry, document, ValidatedFlow.unattached());

        assertThat(violations).hasSize(1);
        assertThat(violations.get(0).message())
                .as("a typo'd section that is ignored means a flow runs with a rule its author believes is in force")
                .contains("mater");
    }

    @Test
    void anUnregisteredSelectionLevelKeyIsRejectedByName() {
        SectionSchemaRegistry registry = SectionSchemaRegistry.of(SCOPES);
        JsonNode document = document("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {"skopes": []}}
                }
                """);

        assertThat(SectionValidator.validate(registry, document, ValidatedFlow.unattached()))
                .singleElement()
                .satisfies(violation -> {
                    assertThat(violation.message()).contains("skopes");
                    assertThat(violation.path()).isEqualTo("/selections/task/skopes");
                });
    }

    @Test
    void aSectionUsedAtTheWrongLevelIsRejected() {
        SectionSchemaRegistry registry = SectionSchemaRegistry.of(MASTER, SCOPES);
        JsonNode document = document("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {"master": {"side": "A"}}}
                }
                """);

        assertThat(SectionValidator.validate(registry, document, ValidatedFlow.unattached()))
                .singleElement()
                .satisfies(violation -> assertThat(violation.message()).contains("master"));
    }

    @Test
    void theEnvelopesOwnKeysAreNotTreatedAsSections() {
        SectionSchemaRegistry registry = SectionSchemaRegistry.of(MASTER);
        JsonNode document = document("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {}}
                }
                """);

        assertThat(SectionValidator.validate(registry, document, ValidatedFlow.unattached())).isEmpty();
    }

    @Test
    void twoCapabilitiesClaimingTheSameKeyFailFast() {
        SectionDescriptor other = SectionDescriptor.of("master", SectionLevel.SELECTION, """
                {"type": "object"}
                """);

        assertThatThrownBy(() -> SectionSchemaRegistry.of(MASTER, other))
                .as("assembled once at startup, so the clash surfaces before any document is saved")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("master");
    }

    @Test
    void aSchemaThatIsNotASchemaFailsAtRegistrationNotOnTheFirstDocument() {
        // Not every malformed schema can be caught here — `{"type": 7}` compiles
        // and then rejects every document, which is loud rather than silent, so
        // it needs no guard of its own. What must not reach a save path is text
        // that is no schema at all: it would fail on whichever document happened
        // to exercise it first, long after the capability that registered it
        // shipped.
        assertThatThrownBy(() -> SectionDescriptor.of("broken", SectionLevel.FLOW, "[1, 2, 3]"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SectionDescriptor.of("broken", SectionLevel.FLOW, "not json"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (Exception e) {
            throw new IllegalArgumentException(json, e);
        }
    }
}
