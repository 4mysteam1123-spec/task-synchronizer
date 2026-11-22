package org.tasksyncronizer.core.mapping;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * What the skip rules of one selection answered for one record in one
 * direction (F4, D106).
 *
 * <p>A decision plus what could not be decided, rather than a bare boolean.
 * A rule is a business statement about a record ("do not create this while it
 * is a draft"), so a rule that could not be evaluated is not the same news as a
 * rule that did not match: the record flows on either way, but in the second
 * case nobody would ever learn that the analyst's rule is not in force. The
 * incidents travel with the decision so the capability acting on it (the
 * entity-pair lifecycle) raises them where it already handles a field's
 * incidents.
 *
 * <p>And a decision plus <em>which rule made it</em>. The rules collapse into
 * one answer because one match is enough to suppress, and that collapse is
 * exactly what makes an inverted rule unfindable: nothing travels, nothing is
 * raised, and "the rule works" reads the same as "the rule is inverted" unless
 * somebody waits and does not receive. The verdicts are what a reader outside
 * the tick — a dry run — turns into "rule 1 of {@code skipRules} suppressed
 * this" (DRY-6, DRY-14). For the transfer path they are an added answer it does
 * not read: it takes {@link #suppressed()} and {@link #incidents()} exactly as
 * before (IL-19.3).
 *
 * @param suppressed whether the operation is skipped for this record
 * @param incidents  what an operator has to resolve before the rules that
 *                   produced them can decide anything — empty in the ordinary
 *                   case
 * @param verdicts   one entry per configured rule, in the order the document
 *                   declares them — empty for a decision built outside a list
 *                   of rules, where there is no position to name
 */
public record SkipDecision(
        boolean suppressed, List<MappingOutcome.Incident> incidents, List<RuleVerdict> verdicts) {

    private static final SkipDecision PROCEED = new SkipDecision(false, List.of(), List.of());
    private static final SkipDecision SKIP = new SkipDecision(true, List.of(), List.of());

    /**
     * What one rule answered for this record.
     *
     * <p>Four cases, not two. "Did not apply in this direction" is kept apart
     * from "did not match" because the first is what an inverted {@code
     * appliesTo} looks like from the outside, and that is the most expensive
     * mistake this section admits (D106).
     */
    public enum Verdict {

        /** The rule's {@code appliesTo} does not cover the direction asked about. */
        NOT_APPLICABLE,

        /** The rule applied to this direction and its condition did not hold. */
        NOT_MATCHED,

        /** The rule matched: this is what suppressed the operation. */
        MATCHED,

        /**
         * The rule could not be evaluated. The record travels — a rule nobody
         * could evaluate must not filter out everything it was pointed at — and
         * the incident says so out loud.
         */
        UNDECIDED
    }

    /**
     * One rule's verdict, named by its position in the {@code skipRules} list.
     *
     * <p>By position because a rule has no name in the document: it is declared
     * by a condition and an applicability, and giving it a name would mean
     * editing the section's schema — the work of the capability that owns the
     * section.
     *
     * @param rule     the rule's index in {@code skipRules}
     * @param incident the incident of an {@link Verdict#UNDECIDED} verdict —
     *                 the same instance {@link #incidents()} carries, never a
     *                 second copy of it — and {@code null} otherwise
     */
    public record RuleVerdict(int rule, Verdict verdict, MappingOutcome.Incident incident) {

        public RuleVerdict {
            Objects.requireNonNull(verdict, "verdict");
            if ((verdict == Verdict.UNDECIDED) != (incident != null)) {
                throw new IllegalArgumentException(
                        "an undecided rule carries its incident and a decided one carries none; rule "
                                + rule + " is " + verdict + " with incident " + incident);
            }
        }
    }

    public SkipDecision {
        incidents = List.copyOf(Objects.requireNonNull(incidents, "incidents"));
        verdicts = List.copyOf(Objects.requireNonNull(verdicts, "verdicts"));
    }

    /** No rule suppresses the operation, and nothing needs an operator. */
    public static SkipDecision proceed() {
        return PROCEED;
    }

    /** A rule matched: the operation is skipped for this record. */
    public static SkipDecision skip() {
        return SKIP;
    }

    /**
     * The rule could not be evaluated. The record is not suppressed — a rule
     * nobody could evaluate must not filter out everything it was pointed at —
     * but the incident says so out loud.
     */
    public static SkipDecision undecided(String code, String detail) {
        return new SkipDecision(false, List.of(new MappingOutcome.Incident(code, detail)), List.of());
    }

    /**
     * This decision as rule {@code position}'s — the same answer, now naming the
     * rule that gave it.
     *
     * <p>Applied by {@link SkipRules}, which is the only thing that knows a
     * rule's position: a rule on its own does not know where it stands in the
     * list, and passing the position into the rule would make every rule carry
     * a fact about the list it happens to be in.
     */
    SkipDecision at(int position) {
        if (!incidents.isEmpty()) {
            return new SkipDecision(suppressed, incidents,
                    List.of(new RuleVerdict(position, Verdict.UNDECIDED, incidents.get(0))));
        }
        return new SkipDecision(suppressed, incidents,
                List.of(new RuleVerdict(position, suppressed ? Verdict.MATCHED : Verdict.NOT_MATCHED, null)));
    }

    /** Rule {@code position} was not asked, because the direction does not cover it. */
    static SkipDecision notApplicable(int position) {
        return new SkipDecision(false, List.of(),
                List.of(new RuleVerdict(position, Verdict.NOT_APPLICABLE, null)));
    }

    /**
     * Rules are independent conditions, so one match is enough — a record
     * excluded by one business rule is not readmitted by another rule that does
     * not mention it. Incidents accumulate across all of them: an analyst
     * fixing configuration wants every broken rule at once. So do the verdicts,
     * which are one per rule by construction.
     */
    public SkipDecision and(SkipDecision other) {
        Objects.requireNonNull(other, "other");
        if (incidents.isEmpty() && other.incidents.isEmpty() && verdicts.isEmpty() && other.verdicts.isEmpty()) {
            return suppressed || other.suppressed ? SKIP : PROCEED;
        }
        List<MappingOutcome.Incident> mergedIncidents = new ArrayList<>(incidents);
        mergedIncidents.addAll(other.incidents);
        List<RuleVerdict> mergedVerdicts = new ArrayList<>(verdicts);
        mergedVerdicts.addAll(other.verdicts);
        return new SkipDecision(suppressed || other.suppressed, mergedIncidents, mergedVerdicts);
    }
}
