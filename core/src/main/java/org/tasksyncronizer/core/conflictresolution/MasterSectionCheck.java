package org.tasksyncronizer.core.conflictresolution;

import com.fasterxml.jackson.databind.JsonNode;
import org.tasksyncronizer.core.flowconfig.ConfigViolation;
import org.tasksyncronizer.core.flowconfig.FlowConfigEnvelope;
import org.tasksyncronizer.core.flowconfig.SideLabel;
import org.tasksyncronizer.core.flowconfig.ValidatedFlow;
import org.tasksyncronizer.core.mapping.MappingExpressionException;
import org.tasksyncronizer.core.mapping.SelectionMapping;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * The two rules about a declared master that JSON Schema cannot state (CR-10.1,
 * CR-15).
 *
 * <p>Both are registered beside the section rather than run from the save path,
 * because validation has one entry point: a rule reachable from two places is a
 * rule an operator can save around, and the startup half of D11 has to apply
 * the same rules as the save half.
 */
final class MasterSectionCheck {

    private final DeclaredMasterFacts facts;

    MasterSectionCheck(DeclaredMasterFacts facts) {
        this.facts = Objects.requireNonNull(facts, "facts");
    }

    /**
     * @param section this section's subtree, or {@code null} where the document
     *                declares no master at all. This is the one check that is
     *                run over an absent section
     *                ({@link org.tasksyncronizer.core.flowconfig.SectionDescriptor#ofCheckedEvenWhenAbsent}),
     *                because dropping the section moves master exactly as
     *                naming the other side does (CR-10.1)
     */
    List<ConfigViolation> check(
            JsonNode section, String path, JsonNode document, ValidatedFlow flow) {

        Optional<SideLabel> declared = section == null
                ? Optional.empty()
                : MasterSettings.from(document);
        List<ConfigViolation> violations = new ArrayList<>(
                immutableOnceThereArePairs(declared, path, flow));
        declared.ifPresent(master ->
                violations.addAll(somewhereToCarryTheWinner(master, path, document)));
        if (section != null) {
            violations.addAll(aWindowThatHasALength(section, path));
        }
        return List.copyOf(violations);
    }

    /**
     * The alert's window is a positive duration both of its readers measure the
     * same way (OCC-2).
     *
     * <p>The schema holds the shape — days and time, no months — and cannot hold
     * "positive": {@code P} and {@code PT0S} match the pattern and measure
     * nothing, and a window of nothing would keep the flag false for ever while
     * the document said a threshold was declared.
     */
    private static List<ConfigViolation> aWindowThatHasALength(JsonNode section, String path) {
        JsonNode window = section.path("alert").path("window");
        if (!window.isTextual() || MasterSettings.windowOf(window.textValue()).isPresent()) {
            return List.of();
        }
        return List.of(ConfigViolation.section(MasterSections.MASTER_KEY, path + "/alert/window",
                "'" + window.textValue() + "' is not a positive ISO-8601 duration of days and time,"
                        + " such as P7D or PT12H: the alert counts each field's events over this"
                        + " window, and a window of nothing would never count one (OCC-2)."));
    }

    /**
     * A flow whose stored document declares a master and which already has a
     * pair keeps that master (CR-10.1, CR-10.2, D65).
     *
     * <p><b>The condition is "is there anything to rebase", and that is a
     * narrowing of D65's letter in favour of its reason.</b> D65 ties a change
     * of master to rebasing, and rebasing has no operator action at all
     * ({@code Rebaser} is called from nowhere, {@code ResolutionAction} is a
     * closed pair), so the refusal is unconditional today. Read as "was this
     * flow ever started" it would take away the correction of a typo on a flow
     * that stood active and paired nothing; read off {@code flow.state} it would
     * add nothing, since the save path already refuses an active flow. The form
     * is {@code FAPI-9.2}'s, where {@code DELETE} refuses while one pair lives.
     *
     * <p><b>Declaring a master for the first time is not a change of one.</b>
     * Every flow this capability was built for already has pairs — the four
     * configured here read msTfs and write into the own system, and an edit
     * there parks the pair — so a rule that refused the first declaration would
     * leave the capability with no flow it could ever be turned on for. What is
     * refused is moving it, and <b>dropping it is moving it</b>: accepted, a
     * flow would go from {@code A} to nothing to {@code B} in two saves, the
     * second of which would look exactly like a first declaration.
     */
    private List<ConfigViolation> immutableOnceThereArePairs(
            Optional<SideLabel> declared, String path, ValidatedFlow flow) {

        ValidatedFlow.Attached attached = flow.attached().orElse(null);
        if (attached == null) {
            // A document attached to no flow: there is no stored document to
            // have changed and no pair to rebase, so this rule has no subject.
            // Nothing is persisted on that path either (see ValidatedFlow).
            return List.of();
        }
        // Read on the caller's own unit of work — the save path's transaction,
        // never the pool: the read is about the very row that transaction is
        // replacing, and a second connection taken while the first is held
        // deadlocks a pool of concurrent saves (see StoredMasterFacts).
        DeclaredMasterFacts.Facts stored = facts.of(attached.context(), attached.id());
        if (stored.storedSide().isEmpty() || declared.equals(stored.storedSide())
                || !stored.hasPairs()) {
            return List.of();
        }
        String becomes = declared.map(side -> "side " + side)
                .orElse("no master at all — which is the same move made in two saves, the second of"
                        + " which would read as a first declaration");
        return List.of(ConfigViolation.section(MasterSections.MASTER_KEY, path,
                "This flow declares side " + stored.storedSide().get() + " master and has paired"
                        + " records; the document being saved moves master to " + becomes
                        + ". A pair's snapshot is the state the two sides last agreed on under the"
                        + " master in force when it was written, so moving master over existing"
                        + " pairs requires rebasing them (D65, D48) — and there is no operator"
                        + " action that rebases anything today, which is why this is refused"
                        + " outright rather than gated. Until the flow has no entity_pair row"
                        + " left, side " + stored.storedSide().get() + " is its master."));
    }

    /**
     * A master whose value has nowhere to be written is refused by name, per
     * selection (CR-15).
     *
     * <p>The direction S&nbsp;&rarr;&nbsp;R is open exactly when S is polled and
     * R declares a {@code write} (D139), and that predicate has one statement —
     * {@link SelectionMapping#carriesFrom}, which every reader of the question
     * goes through. Declared on a side out of which no direction is open, master
     * names a winner whose value cannot travel: the divergence stays exactly
     * where it was without the declaration, and the document said so to nobody.
     * The form and the argument are {@code MAP-22}'s, which refuses the
     * symmetric case on the same ground.
     *
     * <p>Structural, and per selection. Whether a skip rule ever suppresses the
     * direction on a given record depends on a record, and nothing here
     * evaluates one — a rule that fires on this record and not the next is
     * CR-7.2's residual case, reported where the record is in hand.
     */
    private static List<ConfigViolation> somewhereToCarryTheWinner(
            SideLabel master, String path, JsonNode document) {

        FlowConfigEnvelope envelope;
        try {
            envelope = FlowConfigEnvelope.of(document);
        } catch (IllegalArgumentException structurallyBroken) {
            // The envelope's own violations already tell the author what to fix,
            // and a second complaint derived from a document that has no two
            // sides yet would be about a side they are about to rewrite.
            return List.of();
        }
        List<ConfigViolation> violations = new ArrayList<>();
        for (String selection : envelope.selections()) {
            SelectionMapping mapping;
            try {
                mapping = SelectionMapping.of(envelope, selection);
            } catch (MappingExpressionException uncompilable) {
                // Building the mapping compiles its expressions, and a typo there
                // is `mappings`' own violation, located at the expression. Whether
                // this selection opens a direction cannot be asked of it, and
                // saying so under /master sends the author to a section the typo
                // has nothing to do with (#89). The other selections are still
                // asked.
                continue;
            }
            if (mapping.carriesFrom(master)) {
                continue;
            }
            violations.add(ConfigViolation.section(MasterSections.MASTER_KEY, path,
                    "Master is declared on side " + master + ", and selection '" + selection
                            + "' opens no direction out of it: side " + master + " is not polled, or"
                            + " side " + master.other() + " declares no 'write' (D139). A master"
                            + " that wins a tie whose value cannot be written changes nothing — the"
                            + " divergence stays exactly where it stood without the declaration, and"
                            + " nothing would report that the declaration was inert (CR-15). Declare"
                            + " master on side " + master.other() + ", or open the direction out of"
                            + " side " + master + " in selection '" + selection + "'."));
        }
        return violations;
    }
}
