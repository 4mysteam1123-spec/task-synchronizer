package org.tasksyncronizer.core.mapping;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.tasksyncronizer.core.flowconfig.Direction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.tasksyncronizer.core.mapping.MappingTestSides.NO_REGISTRIES;
import static org.tasksyncronizer.core.mapping.MappingTestSides.json;

/**
 * Which skip rule did what, rather than one boolean the rules collapse into
 * (DRY-6, DRY-14, IL-19).
 *
 * <p>The collapse is what makes an inverted rule unfindable: the record does not
 * travel, nothing is raised, and "the rule works" is indistinguishable from "the
 * rule is inverted" except by waiting and not receiving. The verdicts name each
 * rule by its position in {@code skipRules} — the rules have no names in the
 * document, and inventing one would mean editing the section's schema, which
 * belongs to the capability that owns the section.
 *
 * <p>"Did not apply in this direction" is kept apart from "did not match" for
 * the same reason: the first is exactly what an inverted {@code appliesTo}
 * looks like.
 */
class SkipRuleVerdictsTest {

    private static final JsonNode DRAFT = json("""
            {"status": "draft", "kind": "task"}
            """);

    @Test
    void theMatchingRuleIsNamedByItsPositionInTheList() {
        SkipRules rules = rules("""
                [
                  {"condition": "kind = 'epic'"},
                  {"condition": "status = 'draft'", "appliesTo": "toExternal"}
                ]
                """);

        SkipDecision decision = rules.decide(DRAFT, Direction.TO_EXTERNAL, NO_REGISTRIES);

        assertThat(decision.suppressed()).isTrue();
        assertThat(decision.verdicts()).containsExactly(
                new SkipDecision.RuleVerdict(0, SkipDecision.Verdict.NOT_MATCHED, null),
                new SkipDecision.RuleVerdict(1, SkipDecision.Verdict.MATCHED, null));
    }

    @Test
    void aRuleTheDirectionDoesNotCoverIsNotTheSameNewsAsARuleThatDidNotMatch() {
        SkipRules rules = rules("""
                [{"condition": "status = 'draft'", "appliesTo": "toExternal"}]
                """);

        SkipDecision decision = rules.decide(DRAFT, Direction.TO_OWN, NO_REGISTRIES);

        assertThat(decision.suppressed()).isFalse();
        assertThat(decision.verdicts()).containsExactly(
                new SkipDecision.RuleVerdict(0, SkipDecision.Verdict.NOT_APPLICABLE, null));
    }

    @Test
    void aRuleThatCouldNotBeEvaluatedIsNamedWithItsIncident() {
        SkipRules rules = rules("""
                [
                  {"condition": "kind = 'epic'"},
                  {"condition": "$mapEnum(status, 'statuses') = 'x'"}
                ]
                """);

        SkipDecision decision = rules.decide(DRAFT, Direction.TO_EXTERNAL, NO_REGISTRIES);

        assertThat(decision.suppressed())
                .as("a rule nobody could evaluate must not filter out what it was pointed at")
                .isFalse();
        assertThat(decision.verdicts()).hasSize(2);
        assertThat(decision.verdicts().get(1).rule()).isEqualTo(1);
        assertThat(decision.verdicts().get(1).verdict()).isEqualTo(SkipDecision.Verdict.UNDECIDED);
        assertThat(decision.verdicts().get(1).incident())
                .as("the verdict names the same incident the decision carries, not a second one")
                .isSameAs(decision.incidents().get(0));
    }

    @Test
    void aFlowThatConfiguresNoSkippingReturnsNoVerdicts() {
        assertThat(SkipRules.none().decide(DRAFT, Direction.TO_EXTERNAL, NO_REGISTRIES).verdicts())
                .isEmpty();
    }

    private static SkipRules rules(String json) {
        return SkipRules.of(json(json));
    }
}
