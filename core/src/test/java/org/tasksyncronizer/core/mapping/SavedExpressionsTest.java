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
 * What this capability's two sections state about their own strings, which
 * their JSON Schemas cannot: that an expression compiles, and that a duration
 * is one the platform can measure.
 *
 * <p>Both are checked while the analyst is still editing, because both are
 * otherwise first read inside a sync cycle. An expression that does not compile
 * is not one bad record — it is every cycle of the flow failing, far from the
 * edit that caused it, until someone corrects the configuration.
 */
class SavedExpressionsTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final FlowConfigValidator validator = new FlowConfigValidator(
            SectionSchemaRegistry.of(MappingSections.mappings(EnumDictionaryFields.none()), MappingSections.SKIP_RULES),
            DeployedConnectors.named(Set.of("own-system", "jira")));

    @Test
    void aReadExpressionThatDoesNotCompileIsRejectedWhileItsAuthorIsStillEditing() {
        List<ConfigViolation> violations = validator.validate(side("""
                "canonFields": {"title": {"kind": "scalar"}},
                "read": {"title": [{"nativeField": "summary", "expression": "fields.summary("}]}
                """));

        assertThat(violations)
                .as("the first compile is otherwise inside the poll cycle, which would fail every"
                        + " cycle of the flow over a missing bracket")
                .singleElement()
                .satisfies(violation -> {
                    assertThat(violation.source()).isEqualTo(MappingSections.MAPPINGS_KEY);
                    assertThat(violation.path())
                            .isEqualTo("/selections/task/mappings/A/read/title/0/expression");
                    assertThat(violation.message()).contains("does not compile");
                });
    }

    @Test
    void aWriteExpressionThatDoesNotCompileIsRejectedToo() {
        assertThat(validator.validate(side("""
                "canonFields": {"title": {"kind": "scalar"}},
                "read": {"title": "summary"},
                "write": {"title": [{"nativeField": "summary", "expression": "$ ~~> "}]}
                """)))
                .as("both sections of a field are read from the same document and both are compiled"
                        + " by the same save")
                .isNotEmpty()
                .anySatisfy(violation -> assertThat(violation.path())
                        .isEqualTo("/selections/task/mappings/A/write/title/0/expression"));
    }

    @Test
    void aJoinExpressionThatDoesNotCompileIsRejectedToo() {
        assertThat(validator.validate(side("""
                "canonFields": {"customer_tier": {"kind": "crossFlowLookup", "sourceFlow": "crm_sync",
                                 "sourceSelection": "customer", "sourcePath": "fields.tier",
                                 "joinBy": "links.customer[", "onSourceMissing": {"policy": "defer"}}},
                "write": {"customer_tier": [{"nativeField": "customer", "expression": "$"}]}
                """)))
                .isNotEmpty()
                .anySatisfy(violation -> assertThat(violation.path())
                        .isEqualTo("/selections/task/mappings/A/canonFields/customer_tier/joinBy"));
    }

    @Test
    void aSkipRuleConditionThatDoesNotCompileIsRejectedAsWell() {
        List<ConfigViolation> violations = validator.validate(document("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {"skipRules": [{"condition": "fields.status = "}]}}
                }
                """));

        assertThat(violations)
                .as("a rule's only reader is a sync cycle, so without this check the first record"
                        + " the flow ever considered would be the one to discover the typo")
                .singleElement()
                .satisfies(violation -> {
                    assertThat(violation.source()).isEqualTo(MappingSections.SKIP_RULES_KEY);
                    assertThat(violation.path()).isEqualTo("/selections/task/skipRules/0/condition");
                });
    }

    @Test
    void everyBrokenExpressionOfADocumentIsReportedInOnePass() {
        assertThat(validator.validate(side("""
                "canonFields": {"title": {"kind": "scalar"}},
                "read": {"title": [{"nativeField": "summary", "expression": "fields.summary("}]},
                "write": {"title": [{"nativeField": "summary", "expression": "$ ~~> "}]}
                """)))
                .as("a document is corrected in one pass, or its author learns its problems one"
                        + " save at a time (D11)")
                .hasSize(2);
    }

    @Test
    void aCalendarDurationTheEngineCannotMeasureIsRejected() {
        List<ConfigViolation> violations = validator.validate(side("""
                "canonFields": {"customer_tier": {"kind": "crossFlowLookup", "sourceFlow": "crm_sync",
                                 "sourceSelection": "customer", "sourcePath": "fields.tier",
                                 "joinBy": "links.customer", "recalcInterval": "P15M",
                                 "onSourceMissing": {"policy": "defer"}}},
                "write": {"customer_tier": [{"nativeField": "customer", "expression": "$"}]}
                """));

        assertThat(violations)
                .as("'P15M' reads as fifteen minutes and means fifteen months; the platform refuses"
                        + " it outright, and the moment to learn that is the save, not the first"
                        + " mapping built for a poll cycle")
                .singleElement()
                .satisfies(violation -> {
                    assertThat(violation.path())
                            .isEqualTo("/selections/task/mappings/A/canonFields/customer_tier"
                                    + "/recalcInterval");
                    assertThat(violation.message()).contains("PT15M");
                });
    }

    @Test
    void aTimeBasedDurationIsAccepted() {
        assertThat(validator.validate(side("""
                "canonFields": {"customer_tier": {"kind": "crossFlowLookup", "sourceFlow": "crm_sync",
                                 "sourceSelection": "customer", "sourcePath": "fields.tier",
                                 "joinBy": "links.customer", "recalcInterval": "PT15M",
                                 "onSourceMissing": {"policy": "defer"}}},
                "write": {"customer_tier": [{"nativeField": "customer", "expression": "$"}]}
                """)))
                .isEmpty();
    }

    @Test
    void aBrokenExpressionDoesNotHideAMisspelledNativeField() {
        List<ConfigViolation> violations = validator.validate(side("""
                "canonFields": {"title": {"kind": "scalar"}},
                "read": {"title": [{"nativeField": "sumary", "expression": "fields.sumary("}]}
                """));

        assertThat(violations)
                .as("a check violation leaves the shape the mapped-field extractor was written"
                        + " against intact, so both faults are reported by the same save (D11)")
                .extracting(ConfigViolation::message)
                .anySatisfy(message -> assertThat(message).contains("does not compile"))
                .anySatisfy(message -> assertThat(message).contains("sumary"));
    }

    private static JsonNode side(String body) {
        return OneWayFlows.carryingOneWay(document("""
                {
                  "sides": {"A": {"connector": "own-system", "own": true}, "B": {"connector": "jira"}},
                  "selections": {"task": {"mappings": {"A": {%s}}}}
                }
                """.formatted(body)));
    }

    private static JsonNode document(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (Exception e) {
            throw new IllegalArgumentException(e);
        }
    }
}
