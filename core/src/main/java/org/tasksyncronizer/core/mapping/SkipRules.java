package org.tasksyncronizer.core.mapping;

import com.fasterxml.jackson.databind.JsonNode;
import org.tasksyncronizer.core.flowconfig.Direction;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The skip rules configured for one selection, and the decision they produce
 * (F4, D106).
 *
 * <p>A decision, not a suppression: this capability answers whether an
 * operation is skipped for a record in a direction, and the moment an entity
 * would be created or written — where that answer is acted on — belongs to the
 * entity-pair lifecycle. A mapping rule is configuration interpreted into a
 * value or a decision, never control flow.
 */
public final class SkipRules {

    private static final SkipRules NONE = new SkipRules(List.of());

    private final List<SkipRule> rules;

    private SkipRules(List<SkipRule> rules) {
        this.rules = rules;
    }

    /** @param section the {@code skipRules} section of one selection */
    public static SkipRules of(JsonNode section) {
        Objects.requireNonNull(section, "section");
        List<SkipRule> rules = new ArrayList<>();
        section.forEach(rule -> rules.add(SkipRule.of(rule)));
        return rules.isEmpty() ? NONE : new SkipRules(List.copyOf(rules));
    }

    /** A flow that configures no skipping — every record is synchronized. */
    public static SkipRules none() {
        return NONE;
    }

    public List<SkipRule> rules() {
        return rules;
    }

    /**
     * @return the decision every configured rule together produces for this
     * record. One match is enough to suppress, and every rule is evaluated even
     * after one has matched, so an analyst learns about all the rules that
     * could not be evaluated in one pass rather than one restart at a time.
     */
    public SkipDecision decide(JsonNode record, Direction direction, ResolutionContext context) {
        Objects.requireNonNull(record, "record");
        Objects.requireNonNull(direction, "direction");
        // A rule belongs to no canonical field and to no direction of one, so
        // there is no address for $mapEnum() to resolve against here. Cleared
        // rather than left standing: the same context has just evaluated a
        // record's fields, and a stale address would resolve a rule's value
        // through whichever field happened to come last (MAP-3).
        context.evaluatingNothingAddressable();
        SkipDecision decision = SkipDecision.proceed();
        for (int position = 0; position < rules.size(); position++) {
            SkipRule rule = rules.get(position);
            // The applicability branch is here rather than inside the rule
            // because only this list knows a rule's position, and "not asked in
            // this direction" is a verdict of its own (D106): read as "did not
            // match", an inverted appliesTo is invisible.
            decision = decision.and(rule.appliesTo().covers(direction)
                    ? rule.decide(record, direction, context).at(position)
                    : SkipDecision.notApplicable(position));
        }
        return decision;
    }
}
