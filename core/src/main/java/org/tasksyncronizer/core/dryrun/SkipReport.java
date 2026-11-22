package org.tasksyncronizer.core.dryrun;

import org.tasksyncronizer.core.mapping.SkipDecision;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * What the selection's skip rules answered for this record in this direction,
 * rule by rule (DRY-6, D106).
 *
 * <p>Rule by rule because the rules collapse into one boolean, and that collapse
 * is what makes the most expensive mistake here invisible: an inverted rule
 * stops the record, raises nothing, leaves nothing in the journal, and is
 * distinguishable from a working rule only by waiting and not receiving.
 *
 * <p>The patch is computed and returned regardless of the verdict, marked by
 * {@link #suppressed()} as one that would not have been written. Stopping at the
 * verdict would show silence exactly where silence is the symptom.
 */
public record SkipReport(boolean suppressed, List<RuleReport> rules) {

    public SkipReport {
        rules = List.copyOf(Objects.requireNonNull(rules, "rules"));
    }

    /**
     * One rule's verdict, named by its position in {@code skipRules} — a rule has
     * no name in the document, and giving it one would mean editing the schema of
     * a section this capability does not own.
     *
     * @param detail  what an {@link SkipDecision.Verdict#UNDECIDED} rule could not
     *                evaluate, or {@code null}
     * @param pointer where the rule stands in the submitted document, or
     *                {@code null}
     */
    public record RuleReport(
            int rule, SkipDecision.Verdict verdict, String detail, String pointer) {

        public RuleReport {
            Objects.requireNonNull(verdict, "verdict");
        }

        public Optional<String> pointerIfKnown() {
            return Optional.ofNullable(pointer);
        }
    }
}
