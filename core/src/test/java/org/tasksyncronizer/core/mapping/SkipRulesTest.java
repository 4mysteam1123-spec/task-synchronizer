package org.tasksyncronizer.core.mapping;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.Direction;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Conditional record-skipping, asymmetric by direction (F4, D106).
 *
 * <p>What is asserted here is a decision, not a suppression: this capability
 * answers "is this operation skipped for this record in this direction", and
 * the moment an entity would be created or written — where that answer is acted
 * on — belongs to the entity-pair lifecycle. The asymmetry is observable in the
 * decision alone, which is the point of returning one.
 */
class SkipRulesTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final ResolutionContext NO_REGISTRIES = ResolutionContext.of(
            EnumMappings.empty(), UserIdentityResolver.empty(), CrossFlowValueSource.noSubscriptions());

    private static final JsonNode DRAFT = json("""
            {"fields": {"status": "draft"}}
            """);
    private static final JsonNode BACKLOG = json("""
            {"fields": {"status": "backlog"}}
            """);

    @Test
    void aDirectionalRuleSuppressesOneDirectionOnly() {
        SkipRules rules = rules("""
                [{"condition": "fields.status = 'draft'", "appliesTo": "toExternal"}]
                """);

        assertThat(suppresses(rules, DRAFT, Direction.TO_EXTERNAL, NO_REGISTRIES))
                .as("a draft task is not created in the external system (§9.7)")
                .isTrue();
        assertThat(suppresses(rules, DRAFT, Direction.TO_OWN, NO_REGISTRIES))
                .as("an inbound change on an already-existing pair keeps being processed — the"
                        + " asymmetry is by direction, not by operation")
                .isFalse();
    }

    @Test
    void aRuleStopsSuppressingAsSoonAsItsConditionStopsMatching() {
        SkipRules rules = rules("""
                [{"condition": "fields.status = 'draft'", "appliesTo": "toExternal"}]
                """);

        assertThat(suppresses(rules, BACKLOG, Direction.TO_EXTERNAL, NO_REGISTRIES))
                .as("creation proceeds on the next cycle, with no manual intervention (§9.7)")
                .isFalse();
    }

    @Test
    void anOmittedAppliesToMeansBothDirections() {
        SkipRules rules = rules("""
                [{"condition": "fields.status = 'draft'"}]
                """);

        assertThat(suppresses(rules, DRAFT, Direction.TO_EXTERNAL, NO_REGISTRIES)).isTrue();
        assertThat(suppresses(rules, DRAFT, Direction.TO_OWN, NO_REGISTRIES))
                .as("the default is the symmetric, safe reading; asymmetry is opt-in (D106)")
                .isTrue();
    }

    @Test
    void anyMatchingRuleSuppressesTheOperation() {
        SkipRules rules = rules("""
                [{"condition": "fields.status = 'archived'", "appliesTo": "toExternal"},
                 {"condition": "fields.status = 'draft'", "appliesTo": "toExternal"}]
                """);

        assertThat(suppresses(rules, DRAFT, Direction.TO_EXTERNAL, NO_REGISTRIES)).isTrue();
    }

    @Test
    void aFlowWithNoRulesSuppressesNothing() {
        assertThat(suppresses(SkipRules.none(), DRAFT, Direction.TO_EXTERNAL, NO_REGISTRIES)).isFalse();
    }

    @Test
    void aConditionMayUseTheBuiltInResolveFunctions() {
        SkipRules rules = rules("""
                [{"condition": "$lookup('crm_sync', 'customer', 'fields.tier', links.customer) = 'standard'",
                  "appliesTo": "toExternal"}]
                """);
        ResolutionContext withSource = ResolutionContext.of(EnumMappings.empty(), UserIdentityResolver.empty(),
                (sourceFlow, sourceSelection, sourcePath, joinValue) ->
                        java.util.Optional.of(MAPPER.getNodeFactory().textNode("standard")));

        assertThat(suppresses(rules, json("""
                {"links": {"customer": "CUST-1"}}
                """), Direction.TO_EXTERNAL, withSource))
                .as("intermediate business logic is what the mapping layer is for (F4): a cross-flow"
                        + " value decides whether a record is synchronized at all (§7)")
                .isTrue();
    }

    @Test
    void aRuleWhoseValueIsNotReadyDoesNotSuppressTheOperation() {
        SkipRules rules = rules("""
                [{"condition": "$lookup('crm_sync', 'customer', 'fields.tier', links.customer) = 'standard'",
                  "appliesTo": "toExternal"}]
                """);

        assertThat(suppresses(rules, json("""
                {"links": {"customer": "CUST-1"}}
                """), Direction.TO_EXTERNAL, NO_REGISTRIES))
                .as("a rule that cannot be evaluated yet has not matched; suppressing on it would"
                        + " silently filter every record while the source flow is still loading")
                .isFalse();
    }

    @Test
    void aRuleCallingMapEnumHasNoAddressAndSaysSoInsteadOfSilentlyNotMatching() {
        SkipRules rules = rules("""
                [{"condition": "$mapEnum(fields.status) = 'archived'", "appliesTo": "toExternal"}]
                """);
        ResolutionContext enums = ResolutionContext.of(
                EnumMappings.inline(java.util.Map.of("status", java.util.Map.of("backlog", "backlog"))),
                UserIdentityResolver.empty(), CrossFlowValueSource.noSubscriptions());
        // As a field's evaluation would have left it: a rule shares the context
        // with the record's fields, so the address of the last field evaluated
        // is exactly what must not be reused here.
        enums.evaluating("status", false);

        SkipDecision decision = rules.decide(DRAFT, Direction.TO_EXTERNAL, enums);

        assertThat(decision.suppressed())
                .as("a rule nobody could evaluate must not filter out the records it was pointed at")
                .isFalse();
        assertThat(decision.incidents())
                .as("$mapEnum() resolves through the canonical field being evaluated, and a rule is"
                        + " not one (MAP-3). The save path refuses such a rule; a document that"
                        + " predates the rule must report it rather than resolve through whichever"
                        + " field happened to come last")
                .singleElement()
                .satisfies(incident -> {
                    assertThat(incident.code()).isEqualTo("SKIP_RULE_FAILED");
                    assertThat(incident.detail()).contains("$mapEnum");
                });
    }

    @Test
    void aConditionThatFailsOnThisRecordsDataIsADecisionRatherThanAThrow() {
        SkipRules rules = rules("""
                [{"condition": "$number(fields.status) > 3", "appliesTo": "toExternal"}]
                """);

        SkipDecision decision = rules.decide(DRAFT, Direction.TO_EXTERNAL, NO_REGISTRIES);

        assertThat(decision.suppressed()).isFalse();
        assertThat(decision.incidents())
                .as("a condition can hold on one record and fail on the next; this capability returns"
                        + " a decision, never control flow, so one record must not take the cycle down")
                .singleElement()
                .satisfies(incident -> assertThat(incident.code()).isEqualTo("SKIP_RULE_FAILED"));
    }

    @Test
    void everyBrokenRuleIsReportedInOnePassEvenAfterOneHasMatched() {
        SkipRules rules = rules("""
                [{"condition": "fields.status = 'draft'"},
                 {"condition": "$number(fields.status) > 3"},
                 {"condition": "$mapEnum(fields.status) = 'archived'"}]
                """);
        ResolutionContext enums = ResolutionContext.of(
                EnumMappings.inline(java.util.Map.of("status", java.util.Map.of("backlog", "backlog"))),
                UserIdentityResolver.empty(), CrossFlowValueSource.noSubscriptions());

        SkipDecision decision = rules.decide(DRAFT, Direction.TO_EXTERNAL, enums);

        assertThat(decision.suppressed()).isTrue();
        assertThat(decision.incidents())
                .as("an analyst fixing configuration wants every rule that could not decide, not the"
                        + " first one a matching rule happened to short-circuit past")
                .extracting(MappingOutcome.Incident::code)
                .containsExactly("SKIP_RULE_FAILED", "SKIP_RULE_FAILED");
    }

    private static boolean suppresses(
            SkipRules rules, JsonNode record, Direction direction, ResolutionContext context) {
        return rules.decide(record, direction, context).suppressed();
    }

    private static SkipRules rules(String json) {
        return SkipRules.of(json(json));
    }

    private static JsonNode json(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (Exception e) {
            throw new IllegalArgumentException(json, e);
        }
    }
}
