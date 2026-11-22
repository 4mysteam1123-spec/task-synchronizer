package org.tasksyncronizer.core.mapping;

import com.fasterxml.jackson.databind.JsonNode;
import org.tasksyncronizer.core.flowconfig.Direction;

import java.util.Objects;

/**
 * One conditional record-skipping rule, possibly asymmetric between the two
 * sync directions (F4, D106).
 *
 * <p>One condition with a direction qualifier rather than two independent
 * conditions: the common case is the same business rule applied asymmetrically
 * — "do not create this externally while it is a draft", while inbound updates
 * on an existing pair keep flowing — and two conditions for one rule drift
 * apart the first time only one of them is edited.
 */
public record SkipRule(MappingExpression condition, Applicability appliesTo) {

    /** Which direction a rule suppresses (D106). */
    public enum Applicability {

        /** The symmetric default: absent {@code appliesTo} means this. */
        BOTH_DIRECTIONS("bothDirections"),

        /** Toward the organization's own system. */
        TO_OWN("toOwn"),

        /** Toward the external business system. */
        TO_EXTERNAL("toExternal");

        private final String configured;

        Applicability(String configured) {
            this.configured = configured;
        }

        static Applicability of(String configured) {
            for (Applicability applicability : values()) {
                if (applicability.configured.equals(configured)) {
                    return applicability;
                }
            }
            return BOTH_DIRECTIONS;
        }

        public boolean covers(Direction direction) {
            return switch (this) {
                case BOTH_DIRECTIONS -> true;
                case TO_OWN -> direction == Direction.TO_OWN;
                case TO_EXTERNAL -> direction == Direction.TO_EXTERNAL;
            };
        }
    }

    public SkipRule {
        Objects.requireNonNull(condition, "condition");
        Objects.requireNonNull(appliesTo, "appliesTo");
    }

    static SkipRule of(JsonNode rule) {
        return new SkipRule(
                MappingExpression.compile(rule.path("condition").asText()),
                Applicability.of(rule.path("appliesTo").asText(null)));
    }

    /**
     * @return whether this rule suppresses an operation in {@code direction}
     * for {@code record}, plus whatever an operator has to resolve before the
     * rule can decide at all
     */
    public SkipDecision decide(JsonNode record, Direction direction, ResolutionContext context) {
        if (!appliesTo.covers(direction)) {
            return SkipDecision.proceed();
        }
        try {
            return condition.evaluate(record, context).asBoolean(false)
                    ? SkipDecision.skip()
                    : SkipDecision.proceed();
        } catch (UnresolvedValueException e) {
            if (e.cause() == UnresolvedValueException.Cause.SOURCE_NOT_READY) {
                // Not an incident and not a match: the source flow is still
                // loading (D93), which is a state that resolves itself. Treating
                // it as a match would silently filter out every record for as
                // long as the load runs — the widest possible effect from the
                // least information.
                return SkipDecision.proceed();
            }
            // An unmapped value or user, on the other hand, is exactly the
            // condition this rule was written to test. Staying silent would let
            // the rule quietly not apply to the very records it was written for,
            // while the same unmapped value inside a field mapping would raise
            // an incident.
            return SkipDecision.undecided(e.cause().name(), detail(e));
        } catch (MappingExpressionException e) {
            // A condition can fail on one record's data and hold on the next —
            // $number() over a value that is not a number. This capability
            // returns a decision, never control flow, so a data-dependent
            // failure must not escape and take the flow's cycle with it.
            return SkipDecision.undecided("SKIP_RULE_FAILED", detail(e));
        }
    }

    private static String detail(RuntimeException failure) {
        return "a skip rule could not be evaluated for this record: " + failure.getMessage();
    }
}
