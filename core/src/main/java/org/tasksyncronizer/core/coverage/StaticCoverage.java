package org.tasksyncronizer.core.coverage;

import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.mapping.CanonFieldDeclaration;
import org.tasksyncronizer.core.mapping.SelectionMapping;
import org.tasksyncronizer.core.mapping.SideMapping;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * The half of coverage that follows from the document alone — no external
 * system is read, and none is asked anything (COV-10).
 *
 * <p>Presented separately from what an enumeration accumulates, and for the
 * argument that kept a selection-wide summary out of the dry run in the first
 * place (DRY-15): an action costing nothing and an action costing a whole
 * selection's worth of reads must not be offered as one thing, or an operator
 * cannot tell which of the two they are about to spend.
 *
 * <p>Neither answer is a violation and neither marks the document. A field the
 * flow carries in no direction may be exactly what its author meant — a value
 * read for a skip rule's benefit and never transferred — and a rule invented
 * here would refuse a document the save path accepts (D133, UI-5).
 */
public record StaticCoverage(List<SelectionCoverage> selections) {

    public StaticCoverage {
        selections = List.copyOf(Objects.requireNonNull(selections, "selections"));
    }

    /**
     * What one selection's mapping says about itself.
     *
     * @param carriedByNoDirection canonical fields for which no open direction
     *                             has both halves — no side reads it into the
     *                             canon that the other side then writes, or the
     *                             only side that does is declared unpolled
     *                             (APL-13.4, FC-10). The
     *                             only outcome such a field can produce is
     *                             "nothing was done", repeated every cycle for
     *                             ever, which is why the comparison leaves it
     *                             out altogether (APL-1.5)
     * @param notWritten           fields a side <b>declares</b> and has no write
     *                             channel for (MAP-18.2). Structure rather than
     *                             a flag: there is no cycle on which such a
     *                             field acquires one
     */
    public record SelectionCoverage(
            String selection, List<String> carriedByNoDirection, List<UnwrittenField> notWritten) {

        public SelectionCoverage {
            Objects.requireNonNull(selection, "selection");
            carriedByNoDirection = List.copyOf(
                    Objects.requireNonNull(carriedByNoDirection, "carriedByNoDirection"));
            notWritten = List.copyOf(Objects.requireNonNull(notWritten, "notWritten"));
        }
    }

    /** One side and one field of it that side declares and cannot write. */
    public record UnwrittenField(SideLabel side, String canonField) {

        public UnwrittenField {
            Objects.requireNonNull(side, "side");
            Objects.requireNonNull(canonField, "canonField");
        }
    }

    /**
     * @param envelope a validated stored document — the same one coverage would
     *                 be enumerated against
     */
    public static StaticCoverage of(FlowConfigEnvelope envelope) {
        Objects.requireNonNull(envelope, "envelope");
        List<SelectionCoverage> selections = new ArrayList<>();
        for (String selection : envelope.selections()) {
            selections.add(coverageOf(SelectionMapping.of(envelope, selection), selection));
        }
        return new StaticCoverage(List.copyOf(selections));
    }

    private static SelectionCoverage coverageOf(SelectionMapping mapping, String selection) {
        SideMapping a = mapping.side(SideLabel.A);
        SideMapping b = mapping.side(SideLabel.B);

        List<String> carriedByNoDirection = new ArrayList<>();
        List<UnwrittenField> notWritten = new ArrayList<>();
        for (String canonField : declaredFields(a, b)) {
            // Both halves of at least one open direction, or the field travels
            // nowhere: reading it into the canon is only half of carrying it,
            // and a direction closed by the polling flag carries nothing either
            // (APL-13.4). The platform's one predicate and not a copy of it —
            // a second statement of the rule here would disagree with the
            // comparison about exactly the flows the flag was set on.
            if (!mapping.carriesAnywhere(canonField)) {
                carriedByNoDirection.add(canonField);
            }
            if (a.declaration(canonField).isPresent() && !a.writes(canonField)) {
                notWritten.add(new UnwrittenField(SideLabel.A, canonField));
            }
            if (b.declaration(canonField).isPresent() && !b.writes(canonField)) {
                notWritten.add(new UnwrittenField(SideLabel.B, canonField));
            }
        }
        return new SelectionCoverage(selection, carriedByNoDirection, notWritten);
    }

    /**
     * Every canonical field either side declares, in the order the document
     * declares them — the two sides' declarations are legitimately different
     * (MAP-3), and a field only one of them names is exactly the case this
     * answer exists for.
     */
    private static Set<String> declaredFields(SideMapping a, SideMapping b) {
        Set<String> fields = new LinkedHashSet<>();
        for (CanonFieldDeclaration declaration : a.declarations()) {
            fields.add(declaration.canonField());
        }
        for (CanonFieldDeclaration declaration : b.declarations()) {
            fields.add(declaration.canonField());
        }
        return fields;
    }
}
